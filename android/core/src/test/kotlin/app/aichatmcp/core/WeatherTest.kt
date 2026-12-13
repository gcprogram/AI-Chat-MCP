package app.aichatmcp.core

import java.net.URI
import java.net.URLDecoder
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Wetter: Ort und Tag in beliebiger Reihenfolge, Ortszusätze, zuletzt benutzter Ort, Heimatort (wie tests/test_weather.py). */
class WeatherTest {
    private val today = LocalDate.of(2026, 12, 13) // ein Sonntag
    private val tomorrow = today.plusDays(1)

    private val places = mapOf(
        "langen" to """[{"name": "Langen", "admin1": "Lower Saxony", "country": "Germany", "country_code": "DE", "latitude": 53.6, "longitude": 8.6},
            {"name": "Langen", "admin1": "Hesse", "admin2": "Offenbach", "country": "Germany", "country_code": "DE", "latitude": 49.99, "longitude": 8.67}]""",
        "berlin" to """[{"name": "Berlin", "admin1": "Land Berlin", "country": "Germany", "latitude": 52.52, "longitude": 13.41}]""",
        "63225" to """[{"name": "Langen", "admin1": "Hesse", "country": "Germany", "latitude": 49.99, "longitude": 8.67}]""",
    )
    private val german = mapOf("\"Lower Saxony\"" to "\"Niedersachsen\"", "\"Hesse\"" to "\"Hessen\"", "\"Germany\"" to "\"Deutschland\"")

    private fun forecastJson(): String {
        val days = (0..2).joinToString(",") { offset ->
            val hours = (0 until 24 step 3).joinToString(",") { h ->
                """{"time": "${h * 100}", "tempC": "$offset", "FeelsLikeC": "0", "chanceofrain": "10", "winddirDegree": "225", "windspeedKmph": "7", "weatherDesc": [{"value": "Sunny"}]}"""
            }
            """{"date": "${today.plusDays(offset.toLong())}", "mintempC": "$offset", "maxtempC": "${offset + 5}", "hourly": [$hours]}"""
        }
        return """{"nearest_area": [{"areaName": [{"value": "Squamish"}]}], "weather": [$days]}"""
    }

    private val urls = mutableListOf<String>()

    private fun query(url: String): Map<String, String> = URI(url).rawQuery.split("&").associate {
        it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), "UTF-8")
    }

    private fun fake(url: String): String = when {
        "wttr.in" in url -> forecastJson()
        "geocoding" in url -> {
            val q = query(url)
            var results = places[q.getValue("name").lowercase()]
            if (results != null && q["language"] == "de") german.forEach { (en, de) -> results = results!!.replace(en, de) }
            if (results == null) "{}" else """{"results": $results}"""
        }
        "archive" in url -> """{"daily": {"temperature_2m_max": [6.1], "temperature_2m_min": [0.3], "precipitation_sum": [0.0],
            "weathercode": [3], "windspeed_10m_max": [10.7], "winddirection_10m_dominant": [157]}}"""
        else -> error(url)
    }

    private fun newServer() = WeatherServer("weather", { url, _ -> urls += url; fake(url) }, { today })
    private val server = newServer()

    private fun geocoded() = urls.filter { "geocoding" in it }.map { query(it).getValue("name") }
    private fun weatherCoords() = urls.filter { "wttr.in" in it }.map { URI(it).path.trim('/') }

    private fun call(tool: String, vararg args: Pair<String, String>): String {
        val (text, isError) = server.callTool(tool, mapOf(*args))
        if (isError) throw ToolError(text)
        return text
    }

    @Test
    fun dayWordsGermanEnglishWeekdaysAndDates() {
        val cases = mapOf(
            "today" to 0, "heute" to 0, "Tomorrow" to 1, "morgen" to 1, "morgen früh" to 1, "day after tomorrow" to 2,
            "the day after tomorrow" to 2, "übermorgen" to 2, "uebermorgen" to 2, "Monday" to 1, "am Dienstag" to 2,
            "Sonntag" to 0, "2026-12-15" to 2, "14.12." to 1, "14.12.2026" to 1,
        )
        for ((text, offset) in cases) assertEquals(today.plusDays(offset.toLong()), WeatherServer.dayOf(text, today), text)
        for (place in listOf("Langen", "Langen Hesse", "Frankfurt am Main", "Squamish", "")) assertNull(WeatherServer.dayOf(place, today), place)
        assertEquals(LocalDate.of(2026, 12, 7), WeatherServer.dayOf("Monday", today, past = true)) // Rückblick: der letzte Montag
        assertEquals(LocalDate.of(2026, 12, 6), WeatherServer.dayOf("Sonntag", today, past = true))
    }

    @Test
    fun placeAndDayInAnyOrder() {
        val cases = listOf(
            mapOf("place" to "tomorrow", "day" to "today") to ("" to tomorrow), // Tag im Ortsfeld, Tagesfeld = Alias-Standard
            mapOf("place" to "tomorrow", "day" to "Langen Hesse") to ("Langen Hesse" to tomorrow), // vertauscht
            mapOf("place" to "Langen (Hessen)", "day" to "morgen") to ("Langen (Hessen)" to tomorrow),
            mapOf("place" to "Langen morgen") to ("Langen" to tomorrow),
            mapOf("place" to "morgen in Langen, Hessen") to ("Langen, Hessen" to tomorrow),
            mapOf("place" to "Langen", "day" to "2026-12-14") to ("Langen" to tomorrow),
            mapOf("place" to "Frankfurt am Main") to ("Frankfurt am Main" to null),
        )
        for ((arguments, expected) in cases) assertEquals(expected, WeatherServer.placeAndDay(arguments, "day", today, past = false), arguments.toString())
    }

    @Test
    fun tomorrowAloneUsesTheLastPlaceAndIsNeverSearched() {
        call("forecast", "place" to "Berlin", "day" to "today")
        val text = call("forecast", "place" to "tomorrow", "day" to "today")
        assertTrue(text.startsWith("Weather for Berlin, Land Berlin, Germany, Monday, 2026-12-14"), text)
        assertEquals(listOf("Berlin"), geocoded()) // der letzte Ort wird nicht neu gesucht, "tomorrow" nie
        assertTrue("Squamish" !in text)
    }

    @Test
    fun withoutPlaceTheHomeIsUsedAndWithoutHomeTheModelAsks() {
        val other = WeatherServer("weather", { _, _ -> "{}" }, { today })
        val (message, isError) = other.callTool("forecast", mapOf("place" to "tomorrow"))
        assertTrue(isError && "Ask the user which place" in message, message)
        val text = call("forecast", "place" to "tomorrow", "day" to "today", "home" to "Langen, Hesse")
        assertTrue("Weather for Langen, Hesse, Germany, Monday, 2026-12-14" in text, text)
        assertEquals(listOf("Langen"), geocoded())
    }

    @Test
    fun swappedArgumentsAndRegionSuffixAreResolved() {
        val cases = listOf(
            "tomorrow" to "Langen Hesse", "Langen (Hessen)" to "morgen", "Langen Hessen" to "tomorrow",
            "Langen, Hesse" to "Monday", "63225" to "2026-12-14",
        )
        for ((place, day) in cases) {
            urls.clear()
            val (text, isError) = newServer().callTool("forecast", mapOf("place" to place, "day" to day))
            assertTrue(!isError && "Langen, Hesse, Germany, Monday, 2026-12-14: 1 to 6°C" in text, "$place|$day: $text")
            assertEquals(listOf("49.99,8.67"), weatherCoords(), "$place|$day")
        }
    }

    @Test
    fun outOfRangeAndBadDaysSayWhatIsExpected() {
        for (day in listOf("2026-12-20", "Friday")) {
            val e = assertFailsWith<ToolError> { call("forecast", "place" to "Berlin", "day" to day) }
            assertTrue("covers only today (Sunday, 2026-12-13) to the day after tomorrow (Tuesday, 2026-12-15)" in e.message!!, e.message)
        }
        assertTrue("weather-past" in assertFailsWith<ToolError> { call("forecast", "place" to "Berlin", "day" to "yesterday") }.message!!)
        val bad = assertFailsWith<ToolError> { call("forecast", "place" to "Berlin", "day" to "nextweek") }.message!!
        assertTrue("'nextweek' is not a day. Use today, tomorrow, day after tomorrow, a weekday" in bad, bad)
        assertTrue(urls.isEmpty()) // nichts gesucht
    }

    @Test
    fun unknownPlaceIsNotGuessed() {
        val e = assertFailsWith<ToolError> { call("forecast", "place" to "Padaborn", "day" to "tomorrow") }
        assertTrue("Place 'Padaborn' not found" in e.message!!)
        assertTrue(weatherCoords().isEmpty())
    }

    @Test
    fun historicalTakesSwappedArgumentsAndTheLastPlace() {
        var text = call("historical", "place" to "yesterday", "date" to "Langen (Hessen)")
        assertTrue("Weather in Langen, Hesse, Germany on Saturday, 2026-12-12: overcast" in text, text)
        text = call("historical", "place" to "vorgestern") // ohne Ort: der zuletzt benutzte
        assertTrue("Langen, Hesse, Germany on Friday, 2026-12-11" in text, text)
        assertTrue("use the forecast" in assertFailsWith<ToolError> { call("historical", "place" to "Langen", "date" to "2026-12-20") }.message!!)
    }

    @Test
    fun theDefaultPlaceOfAnOldConfigBecomesTheHomePlace() {
        val registry = ToolRegistry()
        registry.startFromConfig(
            """{"servers": {"weather": {"builtin": "weather", "raw": false}},
            "aliases": {"weather": {"server": "weather", "tool": "forecast", "params": ["place", "day"], "defaults": {"place": "Langen, Hesse", "day": "today"}},
                        "weather-past": {"server": "weather", "tool": "historical", "params": ["place", "date"], "args": {"home": "Berlin"}}}}""",
            DefaultServerFactory(secret = { null }, fetcher = { _, _ -> "{}" }),
        )
        assertEquals(emptyList(), registry.errors)
        val weather = registry.tools.getValue("weather")
        assertEquals(mapOf("place" to "tomorrow", "day" to "today", "home" to "Langen, Hesse"), weather.resolve("tomorrow"))
        assertEquals(mapOf("day" to "today", "home" to "Langen, Hesse"), weather.resolve(""))
        assertEquals(mapOf("place" to "yesterday", "home" to "Berlin"), registry.tools.getValue("weather-past").resolve("yesterday"))
    }
}
