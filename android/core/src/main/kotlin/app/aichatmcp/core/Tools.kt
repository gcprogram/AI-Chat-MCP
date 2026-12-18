package app.aichatmcp.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/*
 * Werkzeuge per Textmarker im Chat (Port von tools.py). Kleine Modelle können kein zuverlässiges Function-Calling.
 * Stattdessen steht im System-Prompt, dass das Modell für einen Aufruf eine Zeile schreiben soll:
 *
 *     [[mcp:NAME|ARGUMENT]]   [[mcp:NAME|ARG1|ARG2]]   [[mcp:NAME]]
 *
 * Beim ersten vollständigen Marker wird die Antwort abgebrochen (alles danach wäre erfundenes Ergebnis), das
 * Werkzeug ausgeführt und das Ergebnis als nächste Nachricht zurückgegeben. Der Parser ist absichtlich tolerant.
 */

val CALL_RE = Regex(
    "\\[{1,2}[ \\t]*mcp[ \\t]*[:/][ \\t]*(?<name>[\\w.\\-]+)[ \\t]*(?:[|:][ \\t]*(?<args>[^\\]\\n]*?))?[ \\t]*\\]{1,2}",
    RegexOption.IGNORE_CASE,
)
private val QUOTES = mapOf('"' to '"', '\'' to '\'', '„' to '“', '“' to '”', '«' to '»', '»' to '«')

const val RESULT_MODEL = "model"
const val RESULT_SHOW = "show"
const val RESULT_DISCARD = "discard"

/** Ergebnis unverändert im Chat zeigen UND dem Modell geben, das darauf antwortet (Folgefragen klappen). */
const val RESULT_BOTH = "both"
val RESULT_MODES = listOf(RESULT_MODEL, RESULT_SHOW, RESULT_DISCARD, RESULT_BOTH)

data class ToolCall(
    val name: String,
    val args: String,
    val raw: String,
    val start: Int,
    val end: Int,
)

fun findCall(text: String): ToolCall? {
    val match = CALL_RE.find(text) ?: return null
    return ToolCall(
        match.groups["name"]!!.value, (match.groups["args"]?.value ?: "").trim(), match.value,
        match.range.first, match.range.last + 1,
    )
}

/** Zerlegt Text in ("text", ...) und ("call", "name: argumente") - für die Anzeige im Chat. */
fun splitSegments(text: String): List<Pair<String, String>> {
    val segments = mutableListOf<Pair<String, String>>()
    var pos = 0
    for (match in CALL_RE.findAll(text)) {
        if (match.range.first > pos) segments += "text" to text.substring(pos, match.range.first)
        val args = (match.groups["args"]?.value ?: "").trim()
        val name = match.groups["name"]!!.value
        segments += "call" to (if (args.isNotEmpty()) "$name: $args" else name)
        pos = match.range.last + 1
    }
    if (pos < text.length) segments += "text" to text.substring(pos)
    return segments
}

/** Marker in Werkzeug-Ergebnissen (z. B. aus Webseiten) entschärfen: Ergebnisse dürfen keine Aufrufe auslösen. */
fun neutralize(text: String): String =
    CALL_RE.replace(text) { it.value.replace('[', '(').replace(']', ')') }

fun normalizeName(name: String): String = name.trim().lowercase().replace('_', '-')

// --- Werkzeugbeschreibung und Argumente ---------------------------------------------------------------

class ToolArgError(message: String) : Exception(message)

data class Param(
    val name: String,
    val type: String = "string",
    val required: Boolean = false,
    val description: String = "",
)

private fun unquote(value: Any?): Any? {
    if (value is String) {
        val v = value.trim()
        if (v.length >= 2 && QUOTES[v[0]] == v.last()) return v.substring(1, v.length - 1).trim()
        return v
    }
    return value
}

private sealed interface ParsedArgs {
    data class Named(val values: Map<String, Any?>) : ParsedArgs
    data class Positional(val values: List<String>) : ParsedArgs
}

private val QUOTED_RE = Regex("\"([^\"]*)\"|'([^']*)'")

private fun splitArgs(raw: String): ParsedArgs {
    var text = raw.trim()
    if (text.startsWith("{")) {
        try {
            val data = AppJson.parseToJsonElement(text)
            if (data is JsonObject) return ParsedArgs.Named(data.mapValues { it.value.toNative() })
        } catch (_: Exception) {
        }
        val quoted = QUOTED_RE.findAll(text).map { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }.toList()
        if (quoted.size >= 2 && quoted.size % 2 == 0) { // {"suchbegriff", "AI News"} -> Schlüssel/Wert-Paare
            return ParsedArgs.Named(quoted.chunked(2).associate { it[0] to it[1] })
        }
        if (quoted.isNotEmpty()) return ParsedArgs.Positional(quoted)
        text = text.trim { it in "{} \t" }
    }
    val parts = if (text.isNotEmpty()) text.split("|").map { it.trim() }.toMutableList() else mutableListOf()
    while (parts.isNotEmpty() && parts.last().isEmpty()) parts.removeAt(parts.size - 1)
    return ParsedArgs.Positional(parts)
}

private fun coerce(param: Param, value: Any?): Any? {
    if (value !is String) return value
    try {
        when (param.type) {
            "integer" -> return value.replace(",", ".").toDouble().toLong()
            "number" -> return value.replace(",", ".").toDouble()
            "boolean" -> return value.trim().lowercase() in listOf("true", "ja", "yes", "1", "wahr")
            "array", "object" -> return try {
                AppJson.parseToJsonElement(value).toNative()
            } catch (_: Exception) {
                if (param.type == "array") listOf(value) else mapOf("value" to value)
            }
        }
    } catch (_: NumberFormatException) {
    }
    return value
}

private val NAMED_ARG_RE = Regex("^([A-Za-z_]\\w*)\\s*=\\s*(.*)$", RegexOption.DOT_MATCHES_ALL)

/** Schritt eines Makros: ein Aufruf eines anderen Aliases (mit Argumenten wie im Marker) oder eine Pause. */
sealed class MacroStep {
    data class Call(val alias: String, val args: String) : MacroStep()
    data class Wait(val seconds: Double) : MacroStep()
}

data class ToolSpec(
    val alias: String,
    val server: String,
    val remoteName: String,
    val description: String = "",
    val params: List<Param> = emptyList(),
    val example: String = "",
    val readOnly: Boolean = false,
    // Nur bei Aliasen aus dem Block "aliases":
    val fixed: Map<String, Any?> = emptyMap(), // feste Argumente, die das Modell nicht sieht
    val defaults: Map<String, Any?> = emptyMap(), // Ersatz für fehlende Argumente
    val result: String = RESULT_MODEL, // model: Modell antwortet | show: Klartext im Chat | discard: nur Statuszeile | both
    val status: String = "", // Statuszeile bei discard
    val confirm: Boolean? = null, // null = globale Einstellung "Vor jedem Werkzeugaufruf nachfragen"
    val remember: Boolean = false, // Ergebnis bei show/discard dem Modell im Verlauf zeigen
    val keywords: List<Keyword> = emptyList(), // reguläre Ausdrücke: kommen sie in einem Text vor, läuft das Werkzeug ohne das Modell
    val macro: List<MacroStep> = emptyList(), // Makro: mehrere Aufrufe nacheinander (dann ohne eigenen Server-Aufruf)
    val buttons: List<String> = emptyList(), // Tastensatz einer Fernbedienung ("buttons": true): erlaubte Beschriftungen (Argument "button"), zuletzt "off"
    val buttonExamples: Map<String, String> = emptyMap(), // Beispieltexte je Taste vom Server (Werkzeug "buttons", Feld "example")
    val speak: Boolean = false, // das angezeigte Ergebnis (show/both) wird vorgelesen
) {
    val usage: String get() = "[[mcp:" + (listOf(alias) + params.map { "<${it.name}>" }).joinToString("|") + "]]"

    /** Marker-Text -> benannte Argumente der sichtbaren Parameter (noch ohne Standardwerte und Typumwandlung). */
    fun bind(args: String): MutableMap<String, Any?> {
        val names = params.map { it.name }.toSet()
        val given = linkedMapOf<String, Any?>()
        val positional = mutableListOf<Any?>()
        when (val parsed = splitArgs(args)) {
            is ParsedArgs.Named -> for ((key, value) in parsed.values) {
                if (key in names && key !in given) given[key] = unquote(value) else positional += unquote(value)
            }
            is ParsedArgs.Positional -> for (part in parsed.values) {
                val match = NAMED_ARG_RE.find(part)
                if (match != null && match.groupValues[1] in names && match.groupValues[1] !in given) {
                    given[match.groupValues[1]] = unquote(match.groupValues[2])
                } else {
                    positional += unquote(part)
                }
            }
        }
        val free = params.filter { it.name !in given }
        for ((param, value) in free.zip(positional)) given[param.name] = value
        val extras = positional.drop(free.size)
        if (extras.isNotEmpty() && params.size == 1 && given[params[0].name] is String) {
            given[params[0].name] = (listOf(given[params[0].name]) + extras).joinToString(" ")
        }
        return given
    }

    /** Marker-Argumente -> Argumente des MCP-Werkzeugs (Standardwerte, Typumwandlung, feste Argumente). */
    fun resolve(args: String): Map<String, Any?> {
        val given = bind(args)
        for ((name, value) in defaults) {
            if (given[name] == null || given[name] == "") given[name] = value
        }
        val missing = params.filter { it.required && (given[it.name] == null || given[it.name] == "") }.map { it.name }
        if (missing.isNotEmpty()) {
            throw ToolArgError("Es fehlt: ${missing.joinToString(", ")}. Richtiges Format: $usage")
        }
        val byName = params.associateBy { it.name }
        val arguments = linkedMapOf<String, Any?>()
        for ((k, v) in given) byName[k]?.let { arguments[k] = coerce(it, v) }
        arguments.putAll(fixed) // feste Argumente gewinnen immer
        return arguments
    }

    /** Zeile im Prompt. [only]: bei einem Tastensatz die für diesen Companion erlaubten Tasten. */
    fun promptLine(only: List<String>? = null): String {
        val desc = if (description.isNotEmpty()) description.trimEnd('.') + "." else ""
        val optional = params.filter { !it.required }.map { it.name }
        var note = if (optional.isNotEmpty()) " Optional: ${optional.joinToString(", ")}." else ""
        var sample = example.ifEmpty { usage }
        if (buttons.isNotEmpty()) {
            val labels = allowedButtons(only)
            val seconds = formatSeconds((defaults["seconds"] as? Double) ?: BUTTON_DEFAULT_SECONDS)
            val shown = labels.joinToString(", ") { b -> buttonExamples[b]?.takeIf { it.isNotBlank() }?.let { "$b ($it)" } ?: b }
            val first = labels.firstOrNull { it.lowercase() !in REMOTE_COMMANDS } ?: labels.firstOrNull() ?: "P1"
            note = " Buttons: $shown. Optional 2nd argument: seconds until it is switched off " +
                "(default $seconds), e.g. [[mcp:$alias|$first|3.5]]."
            val lower = labels.map { it.lowercase() }.toSet()
            if ("profiles" in lower) note += " [[mcp:$alias|profiles]] lists the remote controls (profiles)."
            if ("switch" in lower) note += " [[mcp:$alias|switch|<profile>]] selects one; the buttons change then."
            if (example.isEmpty() || exampleLabel() !in labels) sample = "[[mcp:$alias|$first]]"
        }
        return "- $alias: $desc$note Example: $sample".replace("  ", " ")
    }

    private fun exampleLabel(): String = Regex("^\\[\\[mcp:[^|\\]]+\\|([^|\\]]+)").find(example)?.groupValues?.get(1)?.trim().orEmpty()

    /** Die Tasten, die der Companion benutzen darf (leere/fehlende Auswahl = alle). */
    fun allowedButtons(only: List<String>? = null): List<String> {
        if (only.isNullOrEmpty()) return buttons
        val wanted = only.map { it.trim().lowercase() }.toSet()
        return buttons.filter { it.lowercase() in wanted }
    }
}

/** Wörter neben den Tasten: Fernbedienungen (Profile) lesen / wechseln (Werkzeuge "profiles"/"switch" des Servers). */
val REMOTE_COMMANDS = listOf("profiles", "switch")

/** Fernbedienung: ohne Angabe wird nach 5 Minuten "off" gesendet. */
const val BUTTON_DEFAULT_SECONDS = 300.0
const val BUTTON_MIN_SECONDS = 0.5
const val BUTTON_MAX_SECONDS = 3600.0

private fun formatSeconds(seconds: Double): String = if (seconds % 1.0 == 0.0) seconds.toLong().toString() else seconds.toString()

/** Dauer eines Tastendrucks in Sekunden: "3", "3.5", "3,5", "3s", "2m"/"2min" (auch als Zahl). Sonst [ToolArgError]. */
fun parseDuration(value: Any?): Double {
    val text = value.toString().trim().lowercase()
    val match = Regex("(\\d+(?:[.,]\\d+)?)\\s*(s|sek|sec|m|min)?").matchEntire(text)
        ?: throw ToolArgError("Ungültige Dauer '$value'. Erlaubt: Sekunden, z. B. 3 oder 3.5 (auch 30s oder 2m).")
    val seconds = match.groupValues[1].replace(',', '.').toDouble() * (if (match.groupValues[2] in listOf("m", "min")) 60 else 1)
    if (seconds < BUTTON_MIN_SECONDS || seconds > BUTTON_MAX_SECONDS) {
        throw ToolArgError("Dauer ${formatSeconds(seconds)} s außerhalb von ${formatSeconds(BUTTON_MIN_SECONDS)} bis ${formatSeconds(BUTTON_MAX_SECONDS)} Sekunden.")
    }
    return seconds
}

fun firstSentence(text: String, limit: Int = 140): String {
    var t = text.trim().split(Regex("\\s+")).joinToString(" ")
    Regex("[.!?](?:\\s|$)").find(t)?.let { t = t.substring(0, it.range.last + 1).trim() }
    return if (t.length <= limit) t else t.substring(0, limit - 1).trimEnd() + "…"
}

private fun paramsFromSchema(schema: JsonObject?, only: List<String>?): List<Param> {
    val props = schema?.obj("properties") ?: JsonObject(emptyMap())
    val required = (schema?.get("required") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
    var order = required.filter { it in props } + props.keys.filter { it !in required }
    if (only != null) order = only.filter { it in props }
    return order.map { n ->
        val p = props[n] as? JsonObject
        Param(n, p?.string("type") ?: "string", n in required, p?.string("description").orEmpty())
    }
}

data class ToolOutcome(
    val tool: String,
    val ok: Boolean,
    val text: String,
    /** Fehler gehen immer ans Modell, damit es dem Nutzer Bescheid sagen kann. */
    val mode: String = RESULT_MODEL,
    val status: String = "",
    val remember: Boolean = false,
)

/** Fehler, bei denen das Modell den Aufruf sofort korrigieren soll (falscher Name, fehlendes Argument), statt sich zu entschuldigen. */
fun isRetryableError(text: String): Boolean = RETRYABLE_PREFIXES.any { text.startsWith(it) }

private val RETRYABLE_PREFIXES = listOf("Unbekanntes Werkzeug", "Es fehlt:", "Unbekannte Taste")

/**
 * Text der Nachricht, mit der das Werkzeugergebnis an das Modell zurückgegeben wird. [toolLines]: die Zeilen der freigeschalteten Werkzeuge
 * (wie im Prompt): Bei einem falschen Namen steht die Liste noch einmal ganz unten, wo das kleine Modell sie sieht. Es erfand sonst
 * "todo-update" statt "todo-add" und entschuldigte sich dann, statt den Aufruf zu korrigieren.
 */
fun resultMessage(
    tool: String, text: String, ok: Boolean, userName: String, toolLines: List<String> = emptyList(), question: String = "",
    current: Boolean = true,
): String =
    if (!ok && toolLines.isNotEmpty() && isRetryableError(text)) {
        "[Error from tool call $tool] $text\n" +
            "Tools you can call (use exactly one of these names):\n" + toolLines.joinToString("\n") + "\n" +
            "Write the corrected call now as one line [[mcp:NAME|ARGUMENT]]. Do not apologize and do not explain."
    } else if (ok) {
        "[Ergebnis von $tool]\n$text\n[Ende des Ergebnisses]" + (if (current) "\n" + answerHint(userName, question) else "") // alte Runden: schon beantwortet
    } else {
        "[Fehler bei $tool] $text\n" +
            "Sage $userName kurz, dass es nicht geklappt hat, oder versuche den Aufruf im richtigen Format erneut."
    }

/**
 * Anweisung unter einem Ergebnis. Früher nur „Antworte kurz in deinen eigenen Worten“: das kleine Modell beschrieb dann bloß, DASS es
 * Treffer gibt („so viele tolle Listen!“), und fragte zurück. Jetzt steht die Frage dabei, und es soll mit den Fakten daraus antworten.
 */
internal fun answerHint(userName: String, question: String): String {
    val q = question.trim().replace(Regex("\\s+"), " ").let { if (it.length > 300) it.take(300).trimEnd() + " …" else it }
    return (if (q.isNotEmpty()) "$userName hatte gefragt: „$q“\n" else "") +
        "Beantworte das jetzt für $userName mit den konkreten Angaben aus diesem Ergebnis (Namen, Titel, Zahlen, Daten, Einzelheiten) " +
        "statt nur zu sagen, dass es Treffer gibt. Steht die Antwort nicht darin, sag das offen und erfinde nichts. " +
        "Antworte in der Sprache des Gesprächs und bleib in deiner Rolle. " +
        "Schreibe keinen neuen Werkzeugaufruf, außer dir fehlt noch eine Information."
}

/** Die Frage zu einem Ergebnis: letzte eigene Nachricht des Nutzers davor; ein getippter Aufruf zählt mit seinem Argument. */
internal fun questionText(text: String): String =
    CALL_RE.replace(text) { (it.groups["args"]?.value ?: "").replace('|', ' ').trim() }.trim()

/** Baut einen Server aus einem Eintrag der Konfiguration (Kommando, URL oder eingebaut). */
fun interface ServerFactory {
    @Throws(McpException::class)
    fun create(name: String, entry: JsonObject): McpClient
}

private fun JsonObject.truthy(key: String): Boolean {
    val v = this[key] as? JsonPrimitive ?: return this[key] != null && this[key] !is kotlinx.serialization.json.JsonNull
    return when {
        v.booleanOrNull != null -> v.booleanOrNull == true
        v.isString -> v.content.isNotEmpty()
        else -> v.content != "0"
    }
}

/** Alle Werkzeuge der konfigurierten MCP-Server. Pro Companion wird eine Auswahl freigeschaltet. */
class ToolRegistry {
    val servers = linkedMapOf<String, McpClient>()
    val tools = linkedMapOf<String, ToolSpec>() // was das Modell benutzen darf (Aliase)
    val remote = linkedMapOf<Pair<String, String>, ToolSpec>() // alle Werkzeuge der Server, auch unsichtbare
    val errors = mutableListOf<String>()
    private val buttons = mutableMapOf<String, Map<String, String>>() // Server -> Schlüssel (Beschriftung, Hex, Dezimal; klein) -> Code "0x11"
    private val buttonLabels = mutableMapOf<String, List<String>>() // Server -> Beschriftungen in der Reihenfolge der Fernbedienung
    private val buttonExamples = mutableMapOf<String, Map<String, String>>() // Server -> Beschriftung -> Beispieltext

    /** Alle Aliase der Konfiguration, auch die gerade nicht verfügbaren (Server aus/nicht erreichbar). */
    val declared = mutableListOf<String>()

    /** Pause in einem Makro (in Millisekunden); in Tests ersetzbar. */
    var sleeper: (Long) -> Unit = { Thread.sleep(it) }

    private val offTimer by lazy { java.util.Timer("remote-off", true) }
    private val offCancels = mutableMapOf<String, () -> Unit>() // Server -> Abbruch des geplanten "off" nach einem Tastendruck

    /** Plant eine Aktion nach der Zeit (Millisekunden) und liefert die Funktion zum Abbrechen; in Tests ersetzbar. */
    var offScheduler: (Long, () -> Unit) -> (() -> Unit) = { ms, action ->
        val task = object : java.util.TimerTask() {
            override fun run() = action()
        }
        offTimer.schedule(task, ms)
        val cancel: () -> Unit = { task.cancel() }
        cancel
    }

    /** Startet den Server (blockierend) und registriert seine Werkzeuge. Mit exposeRaw=false nur über Aliase. */
    fun addServer(name: String, server: McpClient, overrides: JsonObject? = null, exposeRaw: Boolean = true): List<String> {
        server.start()
        val remoteTools = try {
            server.listTools()
        } catch (e: Exception) {
            server.close()
            throw e
        }
        servers[name] = server
        val added = mutableListOf<String>()
        for (tool in remoteTools) {
            val override = overrides?.obj(tool.name)
            var alias = normalizeName(override?.string("alias") ?: tool.name)
            if (alias in tools) alias = "${normalizeName(name)}-$alias"
            val only = (override?.get("args") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
            val spec = ToolSpec(
                alias = alias, server = name, remoteName = tool.name,
                description = override?.string("hint")?.takeIf { it.isNotEmpty() } ?: firstSentence(tool.description),
                params = paramsFromSchema(tool.inputSchema, only),
                example = override?.string("example").orEmpty(), readOnly = tool.readOnly,
            )
            remote[name to tool.name] = spec
            if (exposeRaw) {
                tools[alias] = spec
                added += alias
            }
        }
        return added
    }

    /** Registriert Kurznamen aus dem Block "aliases" (Fehler landen in errors). */
    fun addAliases(aliases: JsonObject?, skipServers: Set<String> = emptySet()): List<String> {
        val added = mutableListOf<String>()
        val skipped = mutableSetOf<String>() // Aliase auf deaktivierte/ausgefallene Server: Makros, die sie aufrufen, entfallen still
        for ((rawName, entry) in aliases.orEmpty()) {
            if (normalizeName(rawName) !in declared) declared += normalizeName(rawName)
            if (entry is JsonObject && entry.string("server") in skipServers) {
                skipped += normalizeName(rawName)
                continue
            }
            val alias = normalizeName(rawName)
            try {
                tools[alias] = buildAlias(alias, entry)
                added += alias
            } catch (e: IllegalArgumentException) {
                errors += "Alias '$alias': ${e.message}"
            }
        }
        return checkMacros(added, skipped)
    }

    /**
     * Die Tasten eines Servers mit Werkzeug "buttons" (Fernbedienung): Schlüssel (Beschriftung, Hex, Dezimalzahl; klein) -> Code "0x11".
     * Die Beschriftungen stehen nur dort (im Profil der Fernbedienung), nicht noch einmal in mcp_servers.json.
     */
    fun buttonCodes(server: String): Map<String, String> = buttons.getOrPut(server) {
        require((server to "buttons") in remote) { "Server '$server' hat kein Werkzeug 'buttons'" }
        val (text, isError) = servers.getValue(server).callTool("buttons", emptyMap(), 15.0)
        val items = try {
            (AppJson.parseToJsonElement(text) as? JsonArray)?.takeIf { !isError }
        } catch (_: Exception) {
            null
        } ?: throw IllegalArgumentException("Tasten von '$server' nicht lesbar: ${text.take(80)}")
        val codes = linkedMapOf<String, String>()
        val labels = mutableListOf<String>()
        val examples = linkedMapOf<String, String>()
        for (item in items) {
            val o = item as? JsonObject ?: continue
            val number = (o["code"] as? JsonPrimitive)?.content?.toIntOrNull() ?: continue
            val code = "0x" + number.toString(16).padStart(2, '0')
            labels += o.string("label")?.takeIf { it.isNotBlank() } ?: code
            o.string("example")?.takeIf { it.isNotBlank() }?.let { examples[labels.last()] = it.trim().split(Regex("\\s+")).joinToString(" ") }
            for (key in listOf(o.string("label"), o.string("hex"), code, number.toString())) {
                if (!key.isNullOrBlank()) codes.putIfAbsent(key.trim().lowercase(), code)
            }
        }
        buttonLabels[server] = labels
        buttonExamples[server] = examples
        codes
    }

    /** Beschriftungen für den Tastensatz: die Tasten (und Makros) des aktiven Profils, dann off, profiles, switch (soweit der Server sie kann). */
    private fun buttonSetLabels(server: String): List<String> =
        buttonLabels.getValue(server) + (if ((server to "off") in remote) listOf("off") else emptyList()) +
            REMOTE_COMMANDS.filter { (server to it) in remote }

    /**
     * Liest die Tasten eines Servers neu (nach "switch", oder wenn das Profil in der Fernbedienung geändert wurde) und aktualisiert
     * alle Tastensatz-Aliase des Servers. Ist der Server nicht erreichbar, bleibt alles unverändert (die Ausnahme geht weiter).
     */
    fun refreshButtons(server: String): List<String> {
        val before = Triple(buttons[server], buttonLabels[server], buttonExamples[server])
        buttons.remove(server); buttonLabels.remove(server); buttonExamples.remove(server)
        try {
            buttonCodes(server)
        } catch (e: Exception) {
            before.first?.let { buttons[server] = it }
            before.second?.let { buttonLabels[server] = it }
            before.third?.let { buttonExamples[server] = it }
            throw e
        }
        val labels = buttonSetLabels(server)
        for ((alias, spec) in tools.entries.toList()) {
            if (spec.buttons.isNotEmpty() && spec.server == server) tools[alias] = spec.copy(buttons = labels, buttonExamples = buttonExamples.getValue(server))
        }
        return labels
    }

    /**
     * Alias "buttons": true: EIN Werkzeug für alle Tasten der Fernbedienung, die Taste ist das Argument (wie der Ort beim Wetter).
     * Die Beschriftungen kommen vom Server; die Taste "off" ruft dessen Werkzeug "off" auf.
     */
    private fun buildButtonSet(alias: String, entry: JsonObject): ToolSpec {
        val server = entry.string("server").orEmpty()
        require((server to "send") in remote) { "Werkzeug '$server/send' nicht gefunden (Server nicht gestartet?)" }
        buttonCodes(server)
        val labels = buttonSetLabels(server)
        val mode = entry.string("result") ?: RESULT_DISCARD
        require(mode in RESULT_MODES) { "'result' muss ${RESULT_MODES.joinToString(", ")} sein" }
        val confirmEl = entry["confirm"]
        val confirm = when {
            confirmEl == null || confirmEl is kotlinx.serialization.json.JsonNull -> null
            confirmEl is JsonPrimitive && confirmEl.booleanOrNull != null -> confirmEl.booleanOrNull
            else -> throw IllegalArgumentException("'confirm' muss true oder false sein")
        }
        val defaultSeconds = try {
            parseDuration((entry["seconds"] as? JsonPrimitive)?.content ?: BUTTON_DEFAULT_SECONDS)
        } catch (e: ToolArgError) {
            throw IllegalArgumentException("'seconds': ${e.message}")
        }
        return ToolSpec(
            alias = alias, server = server, remoteName = "send",
            description = entry.string("hint")?.takeIf { it.isNotEmpty() } ?: "Presses a button on the remote control",
            params = listOf(
                Param("button", "string", true, "Label of the button"),
                Param("seconds", "number", false, "Seconds until the device is switched off again"),
                Param("profile", "string", false, "Profile name, only for the button 'switch'"),
            ),
            defaults = mapOf("seconds" to defaultSeconds), example = entry.string("example").orEmpty(),
            result = mode, status = entry.string("status").orEmpty(), confirm = confirm,
            remember = (entry["remember"] as? JsonPrimitive)?.booleanOrNull ?: false, buttons = labels,
            buttonExamples = buttonExamples[server].orEmpty(),
        )
    }

    private fun buildMacro(alias: String, entry: JsonObject): ToolSpec {
        val raw = entry["macro"] as? JsonArray
        require(raw != null && raw.isNotEmpty()) { "'macro' muss eine nicht leere Liste sein" }
        require(raw.size <= 20) { "'macro' hat zu viele Schritte (höchstens 20)" }
        val steps = raw.map { el ->
            val wait = ((el as? JsonObject)?.get("wait") ?: el) as? JsonPrimitive
            val seconds = if (wait != null && !wait.isString) wait.content.toDoubleOrNull() else null
            when {
                seconds != null -> {
                    require(seconds > 0 && seconds <= 60) { "eine Wartezeit muss zwischen 0 und 60 Sekunden liegen" }
                    MacroStep.Wait(seconds)
                }
                el is JsonPrimitive && el.isString && el.content.isNotBlank() ->
                    MacroStep.Call(normalizeName(el.content.substringBefore('|')), el.content.substringAfter('|', "").trim())
                else -> throw IllegalArgumentException("Schritt nicht verständlich: $el (erlaubt: \"alias\", \"alias|Argument\", 3, {\"wait\": 3})")
            }
        }
        require(steps.any { it is MacroStep.Call }) { "'macro' braucht mindestens einen Aufruf" }
        val mode = entry.string("result") ?: RESULT_DISCARD
        require(mode in RESULT_MODES) { "'result' muss ${RESULT_MODES.joinToString(", ")} sein" }
        val confirmEl = entry["confirm"]
        val confirm = when {
            confirmEl == null || confirmEl is kotlinx.serialization.json.JsonNull -> null
            confirmEl is JsonPrimitive && confirmEl.booleanOrNull != null -> confirmEl.booleanOrNull
            else -> throw IllegalArgumentException("'confirm' muss true oder false sein")
        }
        return ToolSpec(
            alias = alias, server = "", remoteName = "",
            description = entry.string("hint")?.takeIf { it.isNotEmpty() } ?: "Runs several tools one after another",
            example = entry.string("example").orEmpty(), result = mode, status = entry.string("status").orEmpty(), confirm = confirm,
            remember = (entry["remember"] as? JsonPrimitive)?.booleanOrNull ?: false, macro = steps,
        )
    }

    /** Prüft nach dem Aufbau aller Aliase, ob jedes Makro nur vorhandene Werkzeuge aufruft (keine Makros in Makros). */
    private fun checkMacros(names: List<String>, skipped: Set<String>): List<String> = names.filter { name ->
        val spec = tools[name] ?: return@filter true
        if (spec.macro.isEmpty()) return@filter true
        if (spec.macro.any { it is MacroStep.Call && it.alias in skipped }) {
            tools.remove(name) // ruft ein Werkzeug eines abgeschalteten Servers auf: kein Fehler
            return@filter false
        }
        val bad = spec.macro.filterIsInstance<MacroStep.Call>().firstOrNull { tools[it.alias] == null || tools.getValue(it.alias).macro.isNotEmpty() }
        if (bad != null) {
            tools.remove(name)
            errors += "Alias '$name': '${bad.alias}' " + if (tools[bad.alias] == null) "gibt es nicht" else "ist selbst ein Makro"
        }
        bad == null
    }

    private fun buildAlias(alias: String, rawEntry: Any?): ToolSpec {
        require(rawEntry is JsonObject) { "Eintrag ist kein Objekt" }
        if ("macro" in rawEntry) return buildMacro(alias, rawEntry)
        if ((rawEntry["buttons"] as? JsonPrimitive)?.booleanOrNull == true) return buildButtonSet(alias, rawEntry)
        val server = rawEntry.string("server").orEmpty()
        val button = rawEntry.string("button")?.trim().orEmpty()
        // Taste der Fernbedienung per Beschriftung: send mit dem Code, den "buttons" dazu meldet
        val tool = rawEntry.string("tool").orEmpty().ifEmpty { if (button.isNotEmpty()) "send" else "" }
        val base = remote[server to tool]
            ?: throw IllegalArgumentException("Werkzeug '$server/$tool' nicht gefunden (Server nicht gestartet?)")
        val entry = if (button.isEmpty()) rawEntry else {
            val codes = buttonCodes(server)
            val code = codes[button.lowercase()] ?: run {
                val labels = codes.keys.filter { !Regex("(0x)?[0-9a-f]{1,3}").matches(it) }.ifEmpty { codes.keys.toList() }.sorted().take(30)
                throw IllegalArgumentException("Taste '$button' gibt es auf '$server' nicht (bekannt: ${labels.joinToString(", ")})")
            }
            JsonObject(
                rawEntry.toMutableMap().also { m ->
                    m["args"] = JsonObject(((rawEntry["args"] as? JsonObject) ?: JsonObject(emptyMap())) + ("code" to JsonPrimitive(code)))
                    m.putIfAbsent("result", JsonPrimitive(RESULT_DISCARD))
                    m.putIfAbsent("status", JsonPrimitive(button))
                },
            )
        }
        val fixedEl = entry["args"] ?: JsonObject(emptyMap())
        val defaultsEl = entry["defaults"] ?: JsonObject(emptyMap())
        require(fixedEl is JsonObject && defaultsEl is JsonObject) { "'args' und 'defaults' müssen Objekte sein" }
        var fixed = fixedEl.mapValues { it.value.toNative() }
        var defaults = defaultsEl.mapValues { it.value.toNative() }
        val byName = base.params.associateBy { it.name }
        if ("home" in byName && "place" in defaults && "home" !in fixed) {
            // Wetter: ein Standardort ist der Heimatort (fest, das Modell schreibt ihn nicht). Als 'place' verdeckte er den
            // zuletzt benutzten Ort, und bei '[[mcp:weather|tomorrow]]' (Tag im Ortsfeld) ging er ganz verloren.
            fixed = fixed + ("home" to defaults["place"])
            defaults = defaults - "place"
        }
        val namesEl = entry["params"]
        val names = if (namesEl == null) {
            base.params.filter { it.name !in fixed }.map { it.name }
        } else {
            require(namesEl is JsonArray) { "'params' muss eine Liste sein" }
            namesEl.map { (it as? JsonPrimitive)?.content.orEmpty() }
        }
        val unknown = (names + defaults.keys).filter { it !in byName }
        require(unknown.isEmpty()) {
            "unbekannte Parameter ${unknown.joinToString(", ")} (das Werkzeug kennt: ${byName.keys.joinToString(", ").ifEmpty { "keine" }})"
        }
        val mode = entry.string("result") ?: RESULT_MODEL
        require(mode in RESULT_MODES) { "'result' muss ${RESULT_MODES.joinToString(", ")} sein" }
        val confirmEl = entry["confirm"]
        val confirm = when {
            confirmEl == null || confirmEl is kotlinx.serialization.json.JsonNull -> null
            confirmEl is JsonPrimitive && confirmEl.booleanOrNull != null -> confirmEl.booleanOrNull
            else -> throw IllegalArgumentException("'confirm' muss true oder false sein")
        }
        val rememberEl = entry["remember"] as? JsonPrimitive
        val remember = rememberEl?.booleanOrNull ?: (mode == RESULT_SHOW) // angezeigte Daten braucht das Modell für Folgefragen
        val params = names.map { n -> byName.getValue(n).let { it.copy(required = it.required && n !in defaults) } }
        fun keyword(el: kotlinx.serialization.json.JsonElement): Keyword = when (el) {
            is JsonObject -> Keyword(
                (el["pattern"] as? JsonPrimitive)?.content ?: throw IllegalArgumentException("ein Schlüsselwort als Objekt braucht 'pattern'"),
                when (val a = el["args"]) {
                    null, is kotlinx.serialization.json.JsonNull -> emptyList()
                    is JsonArray -> a.map { (it as? JsonPrimitive)?.content.orEmpty() }
                    is JsonPrimitive -> listOf(a.content)
                    else -> throw IllegalArgumentException("'args' eines Schlüsselworts muss eine Liste sein")
                },
            )
            is JsonPrimitive -> Keyword(el.content)
            else -> throw IllegalArgumentException("'keywords' muss eine Liste von regulären Ausdrücken sein")
        }
        val keywords = when (val el = entry["keywords"]) {
            null, is kotlinx.serialization.json.JsonNull -> emptyList()
            is JsonArray -> el.map(::keyword)
            is JsonObject, is JsonPrimitive -> listOf(keyword(el))
        }.filter { it.pattern.isNotBlank() }
        for (kw in keywords) {
            try {
                Regex(kw.pattern)
            } catch (e: Exception) {
                throw IllegalArgumentException("ungültiger Ausdruck in 'keywords': ${kw.pattern}")
            }
        }
        return ToolSpec(
            alias = alias, server = server, remoteName = tool, params = params, readOnly = base.readOnly,
            description = entry.string("hint")?.takeIf { it.isNotEmpty() } ?: base.description,
            example = entry.string("example").orEmpty(), fixed = fixed, defaults = defaults, result = mode,
            status = entry.string("status").orEmpty(), confirm = confirm, remember = remember, keywords = keywords,
            speak = (entry["speak"] as? JsonPrimitive)?.booleanOrNull ?: false,
        )
    }

    /** Liest mcp_servers.json (Format wie bei Claude Desktop; zusätzlich "aliases"). Fehler landen in errors. */
    fun startFromConfig(text: String, factory: ServerFactory) {
        val data: JsonObject
        val servers: JsonObject
        try {
            data = AppJson.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("Wurzelelement ist kein Objekt")
            servers = (data["servers"] ?: data["mcpServers"] ?: JsonObject(emptyMap())) as? JsonObject
                ?: throw IllegalArgumentException("'servers' ist kein Objekt")
        } catch (e: Exception) {
            errors += "mcp_servers.json nicht lesbar: ${e.message}"
            return
        }
        val failed = mutableSetOf<String>()
        for ((name, element) in servers) {
            val entry = element as? JsonObject ?: continue
            if (entry.truthy("disabled") || !(entry.truthy("command") || entry.truthy("url") || entry.truthy("builtin"))) continue
            try {
                val server = factory.create(name, entry)
                addServer(name, server, entry.obj("tools"), (entry["raw"] as? JsonPrimitive)?.booleanOrNull != false)
            } catch (e: Exception) {
                errors += "$name: ${e.message}"
                failed += name
            }
        }
        val disabled = servers.filter { (it.value as? JsonObject)?.truthy("disabled") == true }.keys
        addAliases(data.obj("aliases"), disabled + failed) // ein Fehler pro Server, nicht einer pro Alias
    }

    fun shutdown() {
        synchronized(offCancels) {
            offCancels.values.forEach { it() }
            offCancels.clear()
        }
        servers.values.forEach { runCatching { it.close() } }
    }

    private fun cancelOff(server: String) {
        synchronized(offCancels) { offCancels.remove(server)?.invoke() }
    }

    /** Sendet nach [seconds] Sekunden "off". Jeder neue Tastendruck ersetzt den Timer (die App kennt immer nur einen aktiven Code). */
    private fun scheduleOff(server: String, seconds: Double, timeoutSec: Double) {
        synchronized(offCancels) {
            offCancels.remove(server)?.invoke()
            val token = arrayOfNulls<() -> Unit>(1)
            val cancel = offScheduler((seconds * 1000).toLong()) {
                val mine = synchronized(offCancels) { if (offCancels[server] === token[0]) offCancels.remove(server) else null }
                // Handy weg oder Fernsteuerung aus: die App schaltet selbst nach ihrer Auto-Aus-Zeit ab
                if (mine != null) runCatching { servers[server]?.callTool("off", emptyMap(), timeoutSec) }
            }
            token[0] = cancel
            offCancels[server] = cancel
        }
    }

    fun available(): List<String> = tools.keys.sorted()

    /** Alles, was ein Companion freischalten kann: verfügbare Werkzeuge plus die in der Konfiguration stehenden, deren Server gerade nicht läuft. */
    fun selectable(): List<String> = (tools.keys + declared).toSortedSet().toList()

    /** Die Zeilen der Werkzeuge wie im Prompt (Name, Beschreibung, Beispiel). */
    fun promptLines(aliases: List<String>, choices: Map<String, List<String>> = emptyMap()): List<String> =
        aliases.map { normalizeName(it) }.distinct().mapNotNull { tools[it] }.map { it.promptLine(choices[it.alias]) }

    fun promptSection(aliases: List<String>, choices: Map<String, List<String>> = emptyMap()): String {
        val specs = aliases.map { normalizeName(it) }.distinct().mapNotNull { tools[it] }
        if (specs.isEmpty()) return ""
        return (listOf(
            "Tools:",
            "You can use tools. To call one, write exactly one line in the format [[mcp:NAME|ARGUMENT]] at the very " +
                "start of your reply and nothing after it. The program runs the tool; you do not say it is done yourself.",
            "- Never invent a result and never guess what a tool returns.",
            "- Use a tool only when you really need it; otherwise just answer normally.",
            "- Separate several arguments with |. No quotation marks around arguments.",
            "Available tools:",
        ) + specs.map { it.promptLine(choices[it.alias]) }).joinToString("\n")
    }

    /** Klartext-Vorschau eines Aufrufs für die Rückfrage (Server mit [McpClient.preview], z. B. Termin mit aufgelöstem Datum); sonst null. */
    fun preview(call: ToolCall): String? {
        val spec = tools[normalizeName(call.name)] ?: return null
        if (spec.macro.isNotEmpty() || spec.buttons.isNotEmpty()) return null
        val arguments = try { spec.resolve(call.args) } catch (_: ToolArgError) { return null }
        return try { servers[spec.server]?.preview(spec.remoteName, arguments) } catch (_: Exception) { null }
    }

    /** Führt einen Aufruf aus. Fehler werden als Ergebnis (ok=false) zurückgegeben, damit das Modell sie sieht. */
    fun run(
        call: ToolCall, allowed: List<String>, maxChars: Int = 2000, timeoutSec: Double = 60.0, choices: Map<String, List<String>> = emptyMap(),
    ): ToolOutcome {
        val alias = normalizeName(call.name)
        val spec = tools[alias]
        if (spec == null || alias !in allowed) {
            return ToolOutcome(
                call.name, false,
                "Unbekanntes Werkzeug '${call.name}'. Verfügbar: ${allowed.joinToString(", ").ifEmpty { "keine" }}.",
            )
        }
        if (spec.macro.isNotEmpty()) return runMacro(spec, maxChars, timeoutSec)
        if (spec.buttons.isNotEmpty()) return runButton(spec, call, choices[spec.alias], maxChars, timeoutSec)
        val arguments = try {
            spec.resolve(call.args)
        } catch (e: ToolArgError) {
            return ToolOutcome(spec.alias, false, e.message.orEmpty())
        }
        val (rawText, isError) = try {
            servers.getValue(spec.server).callTool(spec.remoteName, arguments, timeoutSec)
        } catch (e: McpException) {
            return ToolOutcome(spec.alias, false, e.message.orEmpty())
        }
        var text = neutralize(rawText).ifEmpty { "(leeres Ergebnis)" }
        if (text.length > maxChars) text = text.substring(0, maxChars).trimEnd() + " […gekürzt]"
        if (isError) return ToolOutcome(spec.alias, false, text)
        return ToolOutcome(spec.alias, true, text, spec.result, spec.status.ifEmpty { "${spec.alias} ausgeführt" }, spec.remember)
    }

    /** Spielt die Schritte nacheinander ab (Aufrufe der Werkzeuge, Pausen). Der erste Fehler beendet das Makro. */
    private fun runMacro(spec: ToolSpec, maxChars: Int, timeoutSec: Double): ToolOutcome {
        val lines = mutableListOf<String>()
        spec.macro.forEachIndexed { index, step ->
            when (step) {
                is MacroStep.Wait -> {
                    sleeper((step.seconds * 1000).toLong())
                    lines += "(wartet ${step.seconds.toString().removeSuffix(".0")} s)"
                }
                is MacroStep.Call -> {
                    val outcome = run(ToolCall(step.alias, step.args, "", 0, 0), tools.keys.toList(), maxChars, timeoutSec)
                    if (!outcome.ok) return ToolOutcome(spec.alias, false, "Schritt ${index + 1} (${step.alias}): ${outcome.text}")
                    lines += "${step.alias}: ${outcome.text}"
                }
            }
        }
        return ToolOutcome(spec.alias, true, lines.joinToString("\n").take(maxChars), spec.result, spec.status.ifEmpty { "${spec.alias} ausgeführt" }, spec.remember)
    }

    /**
     * "profiles": die Fernbedienungen (Profile) des Servers lesen. "switch": eine davon wählen, danach die Tasten neu lesen.
     * Beides geht als Ergebnis an das Modell: es muss die Namen bzw. die neuen Tasten kennen.
     */
    private fun runRemoteCommand(spec: ToolSpec, command: String, value: Map<String, Any?>, maxChars: Int, timeoutSec: Double): ToolOutcome {
        val client = servers.getValue(spec.server)
        try {
            if (command == "profiles") {
                val (raw, isError) = client.callTool("profiles", emptyMap(), timeoutSec)
                if (isError) return ToolOutcome(spec.alias, false, neutralize(raw).take(maxChars))
                val lines = (try { AppJson.parseToJsonElement(raw) as? JsonArray } catch (_: Exception) { null })?.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val name = o.string("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val active = if ((o["active"] as? JsonPrimitive)?.booleanOrNull == true) " (active)" else ""
                    val description = o.string("description")?.takeIf { it.isNotBlank() }?.let { ": " + it.trim().split(Regex("\\s+")).joinToString(" ") }.orEmpty()
                    "- $name$active$description"
                }.orEmpty()
                val text = if (lines.isNotEmpty()) "Profiles:\n" + lines.joinToString("\n") else raw
                return ToolOutcome(spec.alias, true, neutralize(text).take(maxChars), RESULT_MODEL, "${spec.alias}: profiles", spec.remember)
            }
            val name = (value["profile"]?.toString()?.takeIf { it.isNotBlank() } ?: value["seconds"]?.toString().orEmpty()).trim()
            if (name.isEmpty()) {
                return ToolOutcome(spec.alias, false, "Es fehlt: Profilname. Richtiges Format: [[mcp:${spec.alias}|switch|<profile>]]. Namen: [[mcp:${spec.alias}|profiles]].")
            }
            val (raw, isError) = client.callTool("switch", mapOf("profile" to name), timeoutSec)
            if (isError) return ToolOutcome(spec.alias, false, neutralize(raw).take(maxChars))
            cancelOff(spec.server) // die App hat beim Wechsel abgeschaltet
            val text = try {
                val labels = refreshButtons(spec.server)
                val current = tools.getValue(spec.alias)
                val shown = labels.joinToString(", ") { b -> current.buttonExamples[b]?.let { "$b ($it)" } ?: b }
                "${neutralize(raw)}\nButtons: $shown"
            } catch (e: Exception) {
                "${neutralize(raw)}\n(Tasten nicht neu gelesen: ${e.message})"
            }
            return ToolOutcome(spec.alias, true, text.take(maxChars), RESULT_MODEL, "${spec.alias}: switch $name", spec.remember)
        } catch (e: McpException) {
            return ToolOutcome(spec.alias, false, e.message.orEmpty())
        }
    }

    /** Drückt eine Taste eines Tastensatzes: das Argument "button" (Beschriftung, Hex oder Dezimalcode) gegen die erlaubten Tasten prüfen. */
    private fun runButton(spec: ToolSpec, call: ToolCall, only: List<String>?, maxChars: Int, timeoutSec: Double): ToolOutcome {
        val asked = spec.bind(call.args)["button"]?.toString().orEmpty().trim()
        val allowed = spec.allowedButtons(only)
        if (asked.isEmpty()) {
            return ToolOutcome(spec.alias, false, "Es fehlt: button. Richtiges Format: [[mcp:${spec.alias}|<button>]]. Erlaubt: ${allowed.joinToString(", ")}.")
        }
        val codes = buttonCodes(spec.server)
        val label = allowed.firstOrNull { it.equals(asked, ignoreCase = true) }
            ?: codes[asked.lowercase()]?.let { code -> allowed.firstOrNull { codes[it.lowercase()] == code } } // auch Hex/Dezimalcode einer erlaubten Taste
            ?: return ToolOutcome(spec.alias, false, "Unbekannte Taste '$asked'. Erlaubt: ${allowed.joinToString(", ")}.")
        if (label.lowercase() in REMOTE_COMMANDS) return runRemoteCommand(spec, label.lowercase(), spec.bind(call.args), maxChars, timeoutSec)
        val isOff = label.equals("off", ignoreCase = true) && (spec.server to "off") in remote
        var seconds = 0.0
        if (!isOff) {
            val given = spec.bind(call.args)["seconds"]
            seconds = try {
                parseDuration(if (given == null || given == "") spec.defaults["seconds"] ?: BUTTON_DEFAULT_SECONDS else given)
            } catch (e: ToolArgError) {
                return ToolOutcome(spec.alias, false, e.message.orEmpty())
            }
        }
        val (rawText, isError) = try {
            val client = servers.getValue(spec.server)
            if (isOff) client.callTool("off", emptyMap(), timeoutSec)
            else client.callTool("send", mapOf("code" to codes.getValue(label.lowercase())), timeoutSec)
        } catch (e: McpException) {
            return ToolOutcome(spec.alias, false, e.message.orEmpty())
        }
        var text = neutralize(rawText).ifEmpty { "(leeres Ergebnis)" }
        if (text.length > maxChars) text = text.substring(0, maxChars).trimEnd() + " […gekürzt]"
        if (isError) return ToolOutcome(spec.alias, false, text)
        var suffix = ""
        if (isOff) {
            cancelOff(spec.server)
        } else {
            scheduleOff(spec.server, seconds, timeoutSec)
            suffix = ", off nach ${formatSeconds(seconds)} s"
            text += "\n(off nach ${formatSeconds(seconds)} s)"
        }
        return ToolOutcome(spec.alias, true, text, spec.result, spec.status.ifEmpty { "${spec.alias}: $label$suffix" }, spec.remember)
    }
}
