package app.aichatmcp.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/*
 * Eingebaute MCP-Server (Ports von servers/weather_server.py und servers/websearch_server.py): Auf Android gibt es
 * keine Unterprozesse, die Werkzeuge laufen deshalb im Prozess. Namen, Parameter und Ausgaben sind identisch.
 */

/** Fehler, der als Werkzeugergebnis (isError) an das Modell geht. */
class ToolError(message: String) : Exception(message)

/** HTTP-Abruf (GET, oder POST mit Formularfeldern); Netzfehler werden zu ToolError. */
fun interface Fetcher {
    fun fetch(url: String, form: Map<String, String>?): String
}

class OkHttpFetcher(http: OkHttpClient = OkHttpClient()) : Fetcher {
    private val client = http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()

    override fun fetch(url: String, form: Map<String, String>?): String {
        val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (compatible; ai-chat-mcp)").apply {
            if (form != null) post(FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build())
        }.build()
        try {
            client.newCall(request).execute().use { return it.body?.string().orEmpty() }
        } catch (e: IOException) {
            throw ToolError("Keine Verbindung zum Dienst (${e.message}).")
        }
    }
}

private fun fetchJson(fetcher: Fetcher, url: String): JsonObject = try {
    AppJson.parseToJsonElement(fetcher.fetch(url, null)) as JsonObject
} catch (e: ToolError) {
    throw e
} catch (_: Exception) {
    throw ToolError("Der Dienst hat keine gültige Antwort geliefert.")
}

/** Gemeinsamer Unterbau: feste Werkzeugliste, Aufrufe laufen als Funktionen im Prozess. */
abstract class LocalServer(override val name: String) : McpClient {
    protected abstract val tools: List<McpTool>
    protected abstract val handlers: Map<String, (Map<String, Any?>) -> String>

    override fun start(timeoutSec: Double) {}
    override fun close() {}
    override fun listTools(timeoutSec: Double): List<McpTool> = tools

    override fun callTool(name: String, arguments: Map<String, Any?>, timeoutSec: Double): Pair<String, Boolean> {
        val handler = handlers[name] ?: return "Unbekanntes Werkzeug: $name" to true
        return try {
            handler(arguments) to false
        } catch (e: ToolError) {
            e.message.orEmpty() to true
        }
    }

    protected fun tool(
        name: String, description: String, properties: List<Triple<String, String, String>>, required: List<String>,
        readOnly: Boolean = true,
    ) =
        McpTool(
            name, description,
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    for ((n, type, desc) in properties) putJsonObject(n) { put("type", type); put("description", desc) }
                }
                if (required.isNotEmpty()) putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
            },
            readOnly = readOnly,
        )
}

// --- Wetter -------------------------------------------------------------------------------------------

/**
 * Wetter wie servers/weather_server.py: Ort und Tag in beliebiger Reihenfolge, deutsch und englisch ('morgen', 'tomorrow',
 * 'Montag', '2026-12-14', '14.12.'), auch zusammen in einem Argument ('Langen morgen'). Ein Tageswort wird nie als Ort gesucht.
 * Orte nur über das Open-Meteo-Geocoding (kein unscharfes Raten wie bei wttr.in, das aus 'tomorrow' Squamish machte);
 * ohne Ort gilt der zuletzt benutzte, sonst 'home' (Heimatort, vom Alias fest vorgegeben).
 */
class WeatherServer(name: String, private val fetcher: Fetcher, private val today: () -> LocalDate = { LocalDate.now() }) :
    LocalServer(name) {

    /** Zuletzt benutzter Ort (Anfragetext gefaltet, aufgelöster Ort), für beide Werkzeuge. */
    private var lastPlace: Pair<String, Place>? = null

    /** Aufgelöster Ort: Koordinaten als Text (wie geliefert) und Anzeigename. */
    data class Place(val latitude: String, val longitude: String, val name: String)

    override val tools = listOf(
        tool(
            "forecast",
            "Weather forecast hour by hour for today, tomorrow or the day after tomorrow. Place and day may come in any order; never put a day into the place.",
            listOf(
                Triple("place", "string", PLACE_HELP),
                Triple("day", "string", "$DAY_HELP; only the next three days, default today"),
                Triple("from_hour", "integer", "First hour (0-23), default 6"),
                Triple("to_hour", "integer", "Last hour, default 21"),
                Triple("step", "integer", "Hours between lines, default 3"),
                Triple("home", "string", HOME_HELP),
            ),
            emptyList(),
        ),
        tool(
            "historical", "Weather on a past day (temperature, precipitation, wind).",
            listOf(
                Triple("place", "string", PLACE_HELP),
                Triple("date", "string", "yesterday, day before yesterday, a weekday (the last one), 2020-11-25 or 25.11.2020"),
                Triple("home", "string", HOME_HELP),
            ),
            emptyList(),
        ),
    )
    override val handlers = mapOf<String, (Map<String, Any?>) -> String>("forecast" to ::forecast, "historical" to ::historical)

    private fun forecast(arguments: Map<String, Any?>): String {
        val now = today()
        val (place, given) = placeAndDay(arguments, "day", now, past = false)
        val day = given ?: now
        val offset = java.time.temporal.ChronoUnit.DAYS.between(now, day)
        if (offset < 0) {
            throw ToolError("${longDate(day)} is in the past. The forecast covers ${rangeText(now)}; use weather-past for past days.")
        }
        if (offset >= FORECAST_DAYS) {
            throw ToolError("The forecast covers only ${rangeText(now)}; ${longDate(day)} is too far ahead. Tell the user so.")
        }
        val found = resolvePlace(place, arguments["home"]?.toString())
        val start = intArg(arguments, "from_hour", 6, 0, 23)
        val end = intArg(arguments, "to_hour", 21, 1, 24)
        val raw = fetcher.fetch("https://wttr.in/${found.latitude},${found.longitude}?format=j1", null)
        val data = try {
            AppJson.parseToJsonElement(raw) as JsonObject
        } catch (_: Exception) {
            throw ToolError("The weather service returned no valid answer.")
        }
        val dates = (data["weather"] as? JsonArray).orEmpty().map { (it as? JsonObject)?.string("date") }
        val index = dates.indexOf(day.toString()).takeIf { it >= 0 } ?: offset.toInt() // Zeitzone des Ortes
        return forecastText(data, index, start, maxOf(end, start + 1), intArg(arguments, "step", 3, 1, 12), found.name)
    }

    private fun historical(arguments: Map<String, Any?>): String {
        val now = today()
        val (place, given) = placeAndDay(arguments, "date", now, past = true)
        val day = given ?: now.minusDays(1)
        if (day.isAfter(now)) throw ToolError("${longDate(day)} is in the future; use the forecast (weather) for today and later days.")
        val found = resolvePlace(place, arguments["home"]?.toString())
        val keys = "temperature_2m_max,temperature_2m_min,precipitation_sum,weathercode,windspeed_10m_max,winddirection_10m_dominant"
        val data = fetchJson(
            fetcher,
            "https://archive-api.open-meteo.com/v1/archive?latitude=${found.latitude}&longitude=${found.longitude}" +
                "&start_date=$day&end_date=$day&daily=$keys&timezone=auto",
        )
        return historicalText(found.name, day, data.obj("daily") ?: JsonObject(emptyMap()))
    }

    /** Ort auflösen; ohne Ort der zuletzt benutzte, sonst der Heimatort. Merkt sich den Ort für spätere Aufrufe. */
    private fun resolvePlace(place: String, home: String?): Place {
        var text = place
        if (text.isEmpty()) {
            lastPlace?.let { return it.second }
            text = home?.trim().orEmpty()
            if (text.isEmpty()) throw ToolError(NO_PLACE)
        }
        lastPlace?.let { if (it.first == fold(text)) return it.second }
        val found = locate(text)
        lastPlace = fold(text) to found
        return found
    }

    private fun geocode(name: String, language: String): List<JsonObject> {
        val data = fetchJson(fetcher, "https://geocoding-api.open-meteo.com/v1/search?name=${urlEncode(name)}&count=10&language=$language&format=json")
        return (data["results"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
    }

    /** Ortstext -> Ort. Versteht 'Langen, Hesse', 'Langen (Hessen)', 'Langen Hesse', Postleitzahlen und 'Breite, Länge'. */
    fun locate(place: String): Place {
        COORDS.matchEntire(place)?.let { return Place(it.groupValues[1], it.groupValues[2], place) }
        val text = place.replace("(", ",").replace(")", " ").replace(Regex("\\s+"), " ").trim(' ', ',')
        val first = text.substringBefore(",").trim()
        val suffix = if ("," in text) text.substringAfter(",").replace(",", " ").trim() else ""
        val candidates = mutableListOf(first to suffix)
        val words = first.split(" ").filter { it.isNotEmpty() }
        if (suffix.isEmpty()) { // 'Langen Hesse': hinten stehende Wörter als Zusatz probieren
            for (k in words.size - 1 downTo 1) candidates += words.take(k).joinToString(" ") to words.drop(k).joinToString(" ")
        }
        var fallback: JsonObject? = null
        for ((name, hint) in candidates) {
            for (language in if (hint.isNotEmpty()) listOf("en", "de") else listOf("en")) {
                val results = geocode(name, language)
                if (results.isEmpty()) break
                if (fallback == null) fallback = results.first()
                if (hint.isEmpty()) return found(results.first())
                results.firstOrNull { hintMatches(it, hint) }?.let { return found(it) }
            }
        }
        fallback?.let { return found(it) }
        throw ToolError(NOT_FOUND.format(place))
    }

    companion object {
        /** Klare Anweisung an das Modell, sonst deutet es den Fehler als "kein Zugriff auf Wetterdaten". */
        private const val NOT_FOUND =
            "Place '%s' not found. Tell the user that this place was not found and ask them to check the spelling. Do not call the tool again."
        private const val NO_PLACE =
            "No place was given and no place was used before. Ask the user which place they mean, then call the tool again with the place (e.g. 'Berlin' or 'Langen, Hesse')."
        private const val DAY_HELP = "today, tomorrow, day after tomorrow, a weekday (e.g. Monday) or a date (YYYY-MM-DD)"
        private const val PLACE_HELP =
            "City, optionally with region ('Langen, Hesse'), postal code or 'latitude, longitude'. May be left out: then the last used place (or the home place) is taken."
        private const val HOME_HELP = "Home place, used when no place is given and none was used before (set by the app)"
        private const val DATE_HELP = "yesterday, day before yesterday, a weekday (e.g. Monday), 2020-11-25 or 25.11.2020"
        private const val FORECAST_DAYS = 3 // wttr.in liefert heute, morgen, übermorgen
        private val COORDS = Regex("([-+]?\\d{1,2}(?:\\.\\d+)?),\\s*([-+]?\\d{1,3}(?:\\.\\d+)?)")
        private val DIRECTIONS = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")

        /** Relative Tage (Abstand zu heute), Schlüssel gefaltet (klein, ohne Akzente). */
        private val RELATIVE_DAYS = mapOf(
            "today" to 0, "heute" to 0, "tonight" to 0, "this morning" to 0, "this afternoon" to 0, "this evening" to 0, "now" to 0,
            "jetzt" to 0, "heute morgen" to 0, "heute fruh" to 0, "heute vormittag" to 0, "heute mittag" to 0, "heute nachmittag" to 0,
            "heute abend" to 0, "heute nacht" to 0,
            "tomorrow" to 1, "morgen" to 1, "tomorrow morning" to 1, "tomorrow afternoon" to 1, "tomorrow evening" to 1,
            "tomorrow night" to 1, "morgen fruh" to 1, "morgen vormittag" to 1, "morgen mittag" to 1, "morgen nachmittag" to 1,
            "morgen abend" to 1, "morgen nacht" to 1,
            "day after tomorrow" to 2, "the day after tomorrow" to 2, "uebermorgen" to 2, "ubermorgen" to 2,
            "yesterday" to -1, "gestern" to -1, "day before yesterday" to -2, "the day before yesterday" to -2, "vorgestern" to -2,
        )
        private val WEEKDAY_WORDS = mapOf(
            "monday" to 0, "montag" to 0, "tuesday" to 1, "dienstag" to 1, "wednesday" to 2, "mittwoch" to 2, "thursday" to 3,
            "donnerstag" to 3, "friday" to 4, "freitag" to 4, "saturday" to 5, "samstag" to 5, "sonnabend" to 5, "sunday" to 6, "sonntag" to 6,
        )

        /** Füllwörter vor einem Tag ("on Monday", "am Montag") und zwischen Tag und Ort ("morgen in Langen"). */
        private val DAY_PREFIXES = setOf(
            "on", "am", "next", "this", "coming", "kommenden", "kommender", "nachsten", "nachster", "diesen", "dieser", "for", "fur", "the",
        )
        private val CONNECTORS = setOf("in", "at", "for", "fur", "bei", "im", "on", "am", "um", "weather", "wetter", "forecast", "vorhersage", "-")
        private val WEEKDAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        private val WMO = mapOf(
            0 to "clear", 1 to "mostly clear", 2 to "partly cloudy", 3 to "overcast", 45 to "fog", 48 to "rime fog",
            51 to "light drizzle", 53 to "drizzle", 55 to "heavy drizzle", 56 to "freezing drizzle", 57 to "freezing drizzle",
            61 to "light rain", 63 to "rain", 65 to "heavy rain", 66 to "freezing rain", 67 to "freezing rain",
            71 to "light snow", 73 to "snow", 75 to "heavy snow", 77 to "snow grains", 80 to "light rain showers",
            81 to "rain showers", 82 to "violent rain showers", 85 to "light snow showers", 86 to "snow showers",
            95 to "thunderstorm", 96 to "thunderstorm with hail", 99 to "thunderstorm with hail",
        )
        private val SPACES = Regex("[\\s\\p{Z}]+")

        private fun urlEncode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        private fun intArg(arguments: Map<String, Any?>, key: String, default: Int, low: Int, high: Int): Int {
            val raw = arguments[key] ?: return default
            return raw.toString().replace(",", ".").toDoubleOrNull()?.toInt()?.coerceIn(low, high) ?: default
        }

        fun compass(degrees: Double): String = DIRECTIONS[Math.rint(degrees / 22.5).toInt().mod(16)]

        /** Klein, ohne Akzente (ü -> u, é -> e), Leerraum zusammengefasst: Grundlage aller Wortvergleiche (wie fold in Python). */
        fun fold(text: String?): String {
            val plain = java.text.Normalizer.normalize(text.orEmpty(), java.text.Normalizer.Form.NFKD).replace(Regex("[^\\u0000-\\u007F]"), "")
            return plain.lowercase().replace("-", " ").split(SPACES).filter { it.isNotEmpty() }.joinToString(" ")
        }

        /** '2026-12-14', '14.12.2026', '14.12.26', '14.12.' -> Datum, sonst null. Ohne Jahr: bei past das letzte Mal, sonst das nächste. */
        private fun calendarDate(text: String, today: LocalDate, past: Boolean): LocalDate? {
            val raw = text.trim().lowercase()
            val year: Int
            val month: Int
            val day: Int
            val givenYear: Boolean
            val iso = Regex("(\\d{4})-(\\d{1,2})-(\\d{1,2})").matchEntire(raw)
            if (iso != null) {
                year = iso.groupValues[1].toInt(); month = iso.groupValues[2].toInt(); day = iso.groupValues[3].toInt()
                givenYear = true
            } else {
                val m = Regex("(\\d{1,2})\\.\\s*(\\d{1,2})\\.?\\s*(\\d{2,4})?").matchEntire(raw) ?: return null
                day = m.groupValues[1].toInt(); month = m.groupValues[2].toInt()
                givenYear = m.groupValues[3].isNotEmpty()
                var y = if (givenYear) m.groupValues[3].toInt() else today.year
                if (y < 100) y += 2000
                year = y
            }
            var result = try {
                LocalDate.of(year, month, day)
            } catch (_: Exception) {
                throw ToolError("Date '$text' does not exist.")
            }
            try {
                if (!givenYear && past && result.isAfter(today)) {
                    result = LocalDate.of(year - 1, month, day) // '25.11.' ohne Jahr meint beim Rückblick das letzte Mal
                } else if (!givenYear && !past && result.isBefore(today.minusDays(7))) {
                    result = LocalDate.of(year + 1, month, day) // Vorhersage: '02.01.' im Dezember meint das nächste Jahr
                }
            } catch (_: Exception) {
                // 29.02. ohne Schaltjahr: beim angegebenen Jahr bleiben
            }
            return result
        }

        /** Tagesangabe -> Datum, sonst null (dann ist es kein Tag, z. B. ein Ort). Wochentage: bei past der letzte, sonst der nächste (heute zählt mit). */
        fun dayOf(text: String?, today: LocalDate, past: Boolean = false): LocalDate? {
            val words = fold(text).trimEnd('.', ',', '!', '?').trim()
            if (words.isEmpty()) return null
            RELATIVE_DAYS[words]?.let { return today.plusDays(it.toLong()) }
            calendarDate(text.orEmpty(), today, past)?.let { return it }
            var parts = words.split(" ")
            while (parts.size > 1 && parts[0] in DAY_PREFIXES) parts = parts.drop(1)
            if (parts.size == 1) {
                WEEKDAY_WORDS[parts[0]]?.let { wanted ->
                    val current = today.dayOfWeek.value - 1
                    if (past) { // der letzte vergangene dieses Namens
                        val back = (current - wanted).mod(7).let { if (it == 0) 7 else it }
                        return today.minusDays(back.toLong())
                    }
                    return today.plusDays((wanted - current).mod(7).toLong())
                }
            }
            RELATIVE_DAYS[parts.joinToString(" ")]?.let { return today.plusDays(it.toLong()) }
            return null
        }

        /** 'morgen in Langen', 'Langen, tomorrow', 'tomorrow' -> (Ort ohne Tag, Datum oder null). Tag am Anfang oder Ende, bis vier Wörter. */
        fun splitDay(text: String?, today: LocalDate, past: Boolean = false): Pair<String, LocalDate?> {
            val raw = text.orEmpty().trim()
            if (raw.isEmpty()) return "" to null
            dayOf(raw, today, past)?.let { return "" to it }
            val words = raw.replace(",", " , ").split(SPACES).filter { it.isNotEmpty() }
            for (size in minOf(4, words.size - 1) downTo 1) {
                for ((head, rest) in listOf(words.take(size) to words.drop(size), words.takeLast(size) to words.dropLast(size))) {
                    dayOf(head.joinToString(" "), today, past)?.let { return trimConnectors(rest) to it }
                }
            }
            return raw to null
        }

        private fun trimConnectors(words: List<String>): String {
            var w = words
            while (w.isNotEmpty() && (fold(w.first()) in CONNECTORS || w.first() == ",")) w = w.drop(1)
            while (w.isNotEmpty() && (fold(w.last()) in CONNECTORS || w.last() == ",")) w = w.dropLast(1)
            return w.joinToString(" ").replace(" , ", ", ").trim(' ', ',')
        }

        /**
         * Ort und Tag aus den Argumenten, egal in welchem Feld sie stehen. Ein Tag im Ortsfeld gewinnt (das Tagesfeld kann ein
         * Standardwert des Alias sein); steht dort ein Tag, darf das Tagesfeld den Ort enthalten.
         */
        fun placeAndDay(arguments: Map<String, Any?>, dayKey: String, today: LocalDate, past: Boolean): Pair<String, LocalDate?> {
            val placeRaw = arguments["place"]?.toString().orEmpty().trim()
            val dayRaw = arguments[dayKey]?.toString().orEmpty().trim()
            var (place, day) = splitDay(placeRaw, today, past)
            if (dayRaw.isNotEmpty()) {
                val (rest, other) = splitDay(dayRaw, today, past)
                if (rest.isNotEmpty() && other == null && (day != null || place.isEmpty())) {
                    place = listOf(place, rest).filter { it.isNotEmpty() }.joinToString(", ") // vertauscht: Ort im Tagesfeld
                } else if (rest.isNotEmpty() && other == null) {
                    throw ToolError(if (past) "Date '$dayRaw' not understood. Allowed: $DATE_HELP." else "'$dayRaw' is not a day. Use $DAY_HELP.")
                } else {
                    if (rest.isNotEmpty()) place = listOf(place, rest).filter { it.isNotEmpty() }.joinToString(", ")
                    day = day ?: other
                }
            }
            return place to day
        }

        /** Vergangener Tag: 'yesterday', 'day before yesterday', 'today', Wochentag, '2020-11-25', '25.11.2020', '25.11.20', '25.11.'. Leer = gestern. */
        fun parseDate(text: String?, today: LocalDate): LocalDate {
            if (text.isNullOrBlank()) return today.minusDays(1)
            return dayOf(text, today, past = true) ?: throw ToolError("Date '$text' not understood. Allowed: $DATE_HELP.")
        }

        private fun longDate(d: LocalDate) = "${WEEKDAYS[d.dayOfWeek.value - 1]}, $d"

        private fun rangeText(today: LocalDate) =
            "today (${longDate(today)}) to the day after tomorrow (${longDate(today.plusDays((FORECAST_DAYS - 1).toLong()))})"

        private fun JsonElement?.text(): String = (this as? JsonPrimitive)?.contentOrNull ?: this.toString()

        /** [place]: Name aus dem Geocoding; ohne ihn der Ort, den wttr.in nennt. */
        fun forecastText(data: JsonObject, dayIndex: Int, start: Int, end: Int, step: Int, place: String? = null): String {
            val shown = place?.takeIf { it.isNotEmpty() } ?: run {
                val area = ((data["nearest_area"] as? JsonArray)?.firstOrNull() as? JsonObject) ?: JsonObject(emptyMap())
                val parts = listOf("areaName", "region", "country").mapNotNull { k ->
                    ((area[k] as? JsonArray)?.firstOrNull() as? JsonObject)?.string("value")?.takeIf { it.isNotEmpty() }
                }
                parts.distinct().joinToString(", ") // "Berlin, Berlin, Germany" -> "Berlin, Germany"
            }
            val days = (data["weather"] as? JsonArray).orEmpty()
            if (dayIndex >= days.size) throw ToolError("There is no forecast for that day.")
            val day = days[dayIndex] as JsonObject
            val lines = mutableListOf(
                "Weather for $shown, ${longDate(LocalDate.parse(day.string("date")!!))}: " +
                    "${day["mintempC"].text()} to ${day["maxtempC"].text()}°C",
            )
            for (h in (day["hourly"] as? JsonArray).orEmpty()) {
                val hour = h as JsonObject
                val clock = hour["time"].text().toInt() / 100
                if (clock < start || clock >= end || (clock - start) % step != 0) continue
                val desc = (((hour["weatherDesc"] as? JsonArray)?.firstOrNull() as? JsonObject)?.string("value") ?: "?").trim()
                lines += "%02d:00 %s, %s°C (feels like %s°C), rain %s%%, wind %s %s km/h".format(
                    clock, desc, hour["tempC"].text(), hour["FeelsLikeC"].text(), hour["chanceofrain"].text(),
                    compass(hour["winddirDegree"].text().toDouble()), hour["windspeedKmph"].text(),
                )
            }
            if (lines.size == 1) throw ToolError("There is no data for the requested hours.")
            return lines.joinToString("\n")
        }

        fun historicalText(place: String, day: LocalDate, daily: JsonObject): String {
            fun value(key: String): JsonElement? = (daily[key] as? JsonArray)?.firstOrNull()?.takeIf { it !is kotlinx.serialization.json.JsonNull }
            if (value("temperature_2m_max") == null) {
                throw ToolError("No data for $day yet (the archive lags a few days behind).")
            }
            val code = value("weathercode")?.text()?.toDoubleOrNull()?.toInt()
            val wind = value("winddirection_10m_dominant")?.text()?.toDoubleOrNull()
            return listOf(
                "Weather in $place on ${longDate(day)}: ${WMO[code] ?: "unknown"}",
                "High ${value("temperature_2m_max").text()}°C, low ${value("temperature_2m_min").text()}°C",
                "Precipitation ${value("precipitation_sum").text()} mm",
                "Wind up to ${value("windspeed_10m_max").text()} km/h" + (if (wind != null) " from ${compass(wind)}" else ""),
            ).joinToString("\n")
        }

        /** Passt der Zusatz ('Hesse', 'Hessen', 'DE') zum Treffer? Wortanfänge genügen (Hesse/Hessen, Thüringen/Thuringia). */
        fun hintMatches(found: JsonObject, hint: String): Boolean {
            val have = fold(listOf("admin1", "admin2", "admin3", "country").joinToString(" ") { found.string(it).orEmpty() }).split(" ")
            val code = found.string("country_code").orEmpty().lowercase()
            for (wanted in fold(hint).split(" ").filter { it.isNotEmpty() }) {
                if (wanted == code || wanted in have) return true
                val size = minOf(5, wanted.length)
                if (size >= 4 && have.any { it.length >= size && it.take(size) == wanted.take(size) }) return true
            }
            return false
        }

        /** Mehrdeutiger Ortsname ('Langen'): bei Zusatz ('Langen, Hessen') den passenden Treffer wählen, sonst den ersten. */
        fun pickPlace(results: List<JsonObject>, hint: String): JsonObject =
            results.takeIf { hint.isNotBlank() }?.firstOrNull { hintMatches(it, hint) } ?: results.first()

        private fun found(result: JsonObject): Place {
            val name = listOf("name", "admin1", "country").mapNotNull { result.string(it)?.takeIf { s -> s.isNotEmpty() } }.distinct().joinToString(", ")
            return Place(result["latitude"].text(), result["longitude"].text(), name)
        }
    }
}

// --- Websuche -----------------------------------------------------------------------------------------

/**
 * Websuche: zuerst über SearXNG (eigene Metasuche, JSON-Schnittstelle; Adresse im Eintrag "searxng" der mcp_servers.json, z. B. der PC im
 * Heimnetz), sonst über die HTML-Ausgabe von DuckDuckGo, die Programmen oft eine Bot-Abfrage schickt. Wie servers/websearch_server.py.
 */
class WebsearchServer(name: String, searxng: String? = null, private val fetcher: Fetcher) : LocalServer(name) {
    private val searxngBase = searxng?.trim()?.takeIf { it.isNotEmpty() && it.lowercase() !in setOf("off", "none", "aus") }
        ?.let { if ("://" in it) it else "http://$it" }?.trimEnd('/')

    override val tools = listOf(
        tool(
            "search", "Searches the web and returns the top results with a short excerpt.",
            listOf(Triple("query", "string", "What to search for"), Triple("count", "integer", "Number of results, default 5")),
            listOf("query"),
        ),
    )
    override val handlers = mapOf<String, (Map<String, Any?>) -> String>("search" to ::search)

    private fun search(arguments: Map<String, Any?>): String {
        val query = arguments["query"]?.toString().orEmpty().trim()
        if (query.isEmpty()) throw ToolError("The search query is missing.")
        val limit = arguments["count"]?.toString()?.toDoubleOrNull()?.toInt()?.coerceIn(1, 8) ?: 5
        var note = ""
        if (searxngBase != null) {
            try {
                val found = searchSearxng(searxngBase, query, limit)
                if (found.isNotEmpty()) return formatResults(found) + pageExcerpt(found, query)
                note = " SearXNG found nothing either."
            } catch (e: ToolError) {
                note = " ${e.message}"
            }
        }
        val page = fetcher.fetch("https://html.duckduckgo.com/html/", mapOf("q" to query, "kl" to "wt-wt"))
        val results = parseResults(page, limit)
        if (results.isEmpty() && isBlocked(page)) throw ToolError("The search service asked for a human check (bot protection) and returned no results. Tell the user the web search is currently blocked; do not make up results." + note)
        if (results.isEmpty()) throw ToolError("No results (or the search service rejected the request)." + note)
        return formatResults(results) + pageExcerpt(results, query)
    }

    /**
     * Auszug aus dem besten Treffer (Wikipedia/Fandom bevorzugt): Die Schnipsel der Suchmaschine reichen für Fragen zu einer Figur oder Serie
     * kaum („Read 251 titles…“). Fehler bleiben still, dann gibt es nur die Liste.
     */
    private fun pageExcerpt(results: List<Result>, query: String): String {
        for (hit in excerptCandidates(results).take(TRIES)) { // Fandom u. a. sperren Programme (403): dann der nächste Treffer
            val text = runCatching { excerpt(fetcher.fetch(hit.url, null), query) }.getOrDefault("")
            if (text.isNotEmpty()) return "\n\nExcerpt from ${hit.title} (${hit.url}):\n$text"
        }
        return ""
    }

    private fun searchSearxng(base: String, query: String, limit: Int): List<Result> {
        val page = try {
            fetcher.fetch(searxngUrl(base, query), null)
        } catch (e: ToolError) {
            throw ToolError("SearXNG ($base) not reachable: ${e.message}")
        }
        val data = runCatching { AppJson.parseToJsonElement(page) as JsonObject }.getOrNull()
            ?: throw ToolError("SearXNG ($base) gave no JSON (enable 'json' under search.formats in settings.yml).")
        return parseSearxng(data, limit)
    }

    data class Result(val title: String, val url: String, val snippet: String)

    companion object {
        private val LINK_RE = Regex("<a[^>]+class=\"result__a\"[^>]+href=\"(?<url>[^\"]+)\"[^>]*>(?<title>.*?)</a>", RegexOption.DOT_MATCHES_ALL)
        private val SNIPPET_RE = Regex("<a[^>]+class=\"result__snippet\"[^>]*>(?<text>.*?)</a>", RegexOption.DOT_MATCHES_ALL)
        private val ENTITY_RE = Regex("&(#x?[0-9a-fA-F]+|amp|lt|gt|quot|apos|nbsp);")

        internal fun unescape(text: String): String = ENTITY_RE.replace(text) { m ->
            when (val e = m.groupValues[1]) {
                "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
                else -> {
                    val code = if (e.startsWith("#x")) e.substring(2).toIntOrNull(16) else e.substring(1).toIntOrNull()
                    if (code != null) String(Character.toChars(code)) else m.value
                }
            }
        }

        internal fun searxngUrl(base: String, query: String) =
            "$base/search?q=" + URLEncoder.encode(query, "UTF-8") + "&format=json"

        /** Treffer aus der JSON-Antwort von SearXNG: results[] mit title, url, content. */
        internal fun parseSearxng(data: JsonObject, limit: Int): List<Result> =
            (data["results"] as? JsonArray).orEmpty().mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val url = obj.string("url")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                Result(clean(obj.string("title") ?: url), url, clean(obj.string("content").orEmpty()))
            }.take(limit)

        /** Bot-Abfrage von DuckDuckGo statt Treffern: wird nicht umgangen, sondern klar gemeldet (sonst erfand das Modell Ergebnisse). */
        internal fun isBlocked(page: String): Boolean {
            val lower = page.lowercase()
            return "anomaly-modal" in lower || "bots use duckduckgo too" in lower || "complete the following challenge" in lower
        }

        internal fun clean(fragment: String) =
            unescape(fragment.replace(Regex("<[^>]+>"), "")).trim().split(Regex("\\s+")).joinToString(" ")

        /** DuckDuckGo verpackt Links teils als //duckduckgo.com/l/?uddg=<Ziel>. */
        internal fun realUrl(raw: String): String {
            val url = unescape(raw)
            val target = Regex("[?&]uddg=([^&]*)").find(url)?.groupValues?.get(1)
            return if (target != null) URLDecoder.decode(target, "UTF-8") else url
        }

        fun parseResults(page: String, limit: Int): List<Result> {
            val links = LINK_RE.findAll(page).toList()
            return links.take(limit).mapIndexed { index, link ->
                val end = if (index + 1 < links.size) links[index + 1].range.first else page.length
                val snippet = SNIPPET_RE.find(page.substring(link.range.last + 1, end))
                Result(clean(link.groups["title"]!!.value), realUrl(link.groups["url"]!!.value), snippet?.let { clean(it.groups["text"]!!.value) }.orEmpty())
            }
        }

        private val SKIP_HOSTS = listOf("youtube.", "youtu.be", "reddit.", "twitter.", "x.com", "instagram.", "tiktok.", "facebook.", "pinterest.")
        private val PREFER_HOSTS = listOf("wikipedia.org", "fandom.com", "myanimelist.net", "anilist.co", "wiki")
        // Attributwerte können ">" enthalten (Wikipedia: Wiki-Quelltext in data-mw), deshalb Tags mit Anführungszeichen lesen
        private const val ATTRS = "(?:[^>\"']|\"[^\"]*\"|'[^']*')*"
        private val DROP_BLOCKS = Regex("<(script|style|noscript|nav|header|footer|form|svg|template|textarea|sup)\\b$ATTRS>.*?</\\1\\s*>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        private val BLOCK_TAG = Regex("<(?:/?(?:p|div|li|h[1-6]|tr|td|th|dd|dt|section|article|blockquote|aside|figcaption)|br)\\b$ATTRS>", RegexOption.IGNORE_CASE)
        private val ANY_TAG = Regex("<[a-zA-Z/!]$ATTRS>")
        /** Ab hier kommen Quellen und Linklisten, kein Inhalt mehr. */
        private val END_SECTION = Regex("id=\"(?:References|Notes|Citations|External_links|See_also|Einzelnachweise|Weblinks|Anmerkungen|Literatur)\"", RegexOption.IGNORE_CASE)
        private val CITE_MARK = Regex("\\[(?:\\d{1,3}|[a-z]|citation needed|Anm\\. \\d+)\\]")
        private val QUERY_WORD = Regex("[\\p{L}\\p{N}]{3,}")
        /** Füllwörter von Fragen zählen nicht („Wer ist Ruffy?“: „ist“ stünde sonst in jedem Absatz). */
        private val STOP_WORDS = setOf("about", "and", "any", "are", "auch", "can", "das", "dem", "den", "der", "des", "did", "die", "does", "ein", "eine", "einen", "einer", "erzähl", "erzähle", "for", "from", "für", "gibt", "has", "have", "her", "his", "how", "ihre", "ist", "mehr", "mich", "mir", "mit", "more", "noch", "oder", "sein", "seine", "sind", "some", "tell", "that", "the", "their", "there", "they", "this", "und", "von", "wann", "war", "waren", "warum", "was", "welche", "welcher", "welches", "wer", "were", "what", "when", "where", "which", "who", "wie", "with", "wo", "you", "your", "über")
        const val EXCERPT_CHARS = 900
        /** Höchstens so viel je Absatz: sonst füllt ein langer Handlungsabsatz den ganzen Auszug. */
        private const val PARAGRAPH_CHARS = 450
        private const val MIN_PARAGRAPH = 40
        private const val TRIES = 2

        /** Treffer für den Auszug, in Versuchsreihenfolge: Wikipedia/Fandom u. Ä. zuerst, Video- und Social-Media-Seiten nie. */
        internal fun excerptCandidates(results: List<Result>): List<Result> {
            val usable = results.filter { r -> r.url.startsWith("http") && SKIP_HOSTS.none { it in host(r.url) } }
            return (usable.filter { r -> PREFER_HOSTS.any { it in host(r.url) } } + usable).distinct()
        }

        internal fun pickExcerptResult(results: List<Result>): Result? = excerptCandidates(results).firstOrNull()

        private fun host(url: String) = url.substringAfter("://").substringBefore('/').lowercase()

        private fun paragraphs(page: String): List<String> {
            val body = END_SECTION.find(page)?.let { page.substring(0, it.range.first) } ?: page
            return BLOCK_TAG.split(DROP_BLOCKS.replace(body, " "))
                .map { clean(CITE_MARK.replace(ANY_TAG.replace(it, ""), "")) }
                .map { if (it.length > PARAGRAPH_CHARS) it.take(PARAGRAPH_CHARS).substringBeforeLast(' ').trimEnd() + " …" else it }
                .filter { p -> p.length >= MIN_PARAGRAPH && !p.startsWith("↑") && !p.startsWith("^") && "{{" !in p && "[[" !in p }
                .distinct()
        }

        /**
         * Die Absätze der Seite mit den meisten Suchwörtern, in Seitenreihenfolge, zusammen höchstens [budget] Zeichen. Der erste längere
         * Absatz (bei Wikis die Zusammenfassung) zählt doppelt.
         */
        fun excerpt(page: String, query: String, budget: Int = EXCERPT_CHARS): String {
            val paragraphs = paragraphs(page)
            if (paragraphs.isEmpty()) return ""
            val words = QUERY_WORD.findAll(query.lowercase()).map { it.value }.filter { it !in STOP_WORDS }.toSet()
            val scores = paragraphs.map { p -> val lower = p.lowercase(); words.count { it in lower } }.toMutableList()
            val lead = paragraphs.indexOfFirst { it.length >= 80 }
            if (lead >= 0 && scores[lead] > 0) scores[lead] += 2
            val order = if (scores.max() == 0) paragraphs.indices.toList()
            else paragraphs.indices.filter { scores[it] > 0 }.sortedByDescending { scores[it] } // stabil: bei Gleichstand die frühere
            val chosen = mutableListOf<Int>()
            var used = 0
            for (i in order) {
                if (used >= budget) break
                chosen += i
                used += minOf(paragraphs[i].length, budget - used) + 1
            }
            var left = budget
            return chosen.sorted().mapNotNull { i ->
                if (left <= 0) return@mapNotNull null
                val p = paragraphs[i]
                (if (p.length > left) p.take(left).trimEnd() + " …" else p).also { left -= it.length + 1 }
            }.joinToString("\n")
        }

        fun formatResults(results: List<Result>): String =
            results.mapIndexed { i, r -> "${i + 1}. ${r.title} (${r.url})\n   ${r.snippet}".trimEnd() }.joinToString("\n")
    }
}

// --- Server aus der Konfiguration ---------------------------------------------------------------------

/**
 * Baut die Server der mcp_servers.json auf Android: "builtin" (oder ein Python-Skript der Desktop-App, das hier
 * eingebaut vorliegt) läuft im Prozess, "url" über HTTP. Eigene Kommandos (Unterprozesse) gibt es auf Android nicht.
 */
class DefaultServerFactory(
    private val fetcher: Fetcher = OkHttpFetcher(),
    /** Geheimnisse für ${NAME} in Headern (kein Zugriff auf Umgebungsvariablen des Geräts). */
    private val secret: (String) -> String? = { null },
    /** PEM-Text eines importierten Zertifikats nach Dateiname (ohne Pfad). */
    private val certificate: (String) -> String? = { null },
    private val http: OkHttpClient = OkHttpClient(),
    /** Speicher der Todos für den eingebauten Server "organizer". */
    private val todos: TodoStore? = null,
    /** Gerätekalender für cal_add und cal_list im Server "organizer" (ohne ihn gibt es diese Werkzeuge nicht). */
    private val calendar: CalendarBackend? = null,
    /** Uhr-App des Geräts für alarm_set und timer_set im Server "organizer". */
    private val clock: ClockBackend? = null,
    /** Die mitgelesenen Nachrichten für den eingebauten Server "messages" und ob das Mitlesen gerade möglich ist. */
    private val messages: MessageInbox? = null,
    private val messagesState: () -> MessagesServer.State = { MessagesServer.State.NO_ACCESS },
    private val german: () -> Boolean = { true },
    /** Die freigegebenen Ordner für den eingebauten Server "files" (Android: per Systemdialog freigegebene Ordner). */
    private val fileRoots: () -> List<FileRoot> = { emptyList() },
) : ServerFactory {
    override fun create(name: String, entry: JsonObject): McpClient {
        val builtin = entry.string("builtin") ?: scriptBuiltin(entry)
        when (builtin) {
            "weather" -> return WeatherServer(name, fetcher)
            "websearch" -> return WebsearchServer(name, entry.string("searxng"), fetcher)
            "organizer" -> return OrganizerServer(name, todos ?: throw McpException("Der Server 'organizer' braucht einen Speicher für die Todos."), calendar = calendar, clock = clock)
            "messages" -> return MessagesServer(name, messages ?: throw McpException("Der Server 'messages' ist auf diesem Gerät nicht verfügbar."), messagesState, german)
            "files" -> return FilesServer(name, fileRoots)
            null -> {}
            else -> throw McpException("Eingebauter Server '$builtin' unbekannt (weather, websearch, organizer, messages, files).")
        }
        val url = entry.string("url")
            ?: throw McpException("Server mit 'command' lassen sich auf Android nicht starten; 'url' oder 'builtin' verwenden.")
        val headers = (entry["headers"] as? JsonObject).orEmpty().mapValues { (it.value as? JsonPrimitive)?.contentOrNull.orEmpty() }
        val certName = entry.string("cert")?.substringAfterLast('/')?.substringAfterLast('\\')
        val pem = certName?.let { certificate(it) ?: throw McpException("Zertifikat '$certName' ist nicht importiert.") }
        return HttpMcpClient(name, url, headers, pem, secret, http)
    }

    /** Die mitgelieferten Python-Server der Desktop-App erkennt man am Skriptnamen. */
    private fun scriptBuiltin(entry: JsonObject): String? {
        val args = (entry["args"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        return when {
            args.any { it.endsWith("weather_server.py") } -> "weather"
            args.any { it.endsWith("websearch_server.py") } -> "websearch"
            else -> null
        }
    }
}
