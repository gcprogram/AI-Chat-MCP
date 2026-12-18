package app.aichatmcp.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Antwortvorschläge: Einstellung [Config.suggestReplies]. */
const val SUGGEST_OFF = "off"
/** Erst auf Knopfdruck (Glühbirne) erzeugen. */
const val SUGGEST_BUTTON = "button"
/** Nach jeder Antwort still erzeugen (nur mit einem Server; das Modell auf dem Handy rechnet erst auf Knopfdruck). */
const val SUGGEST_AUTO = "auto"

/**
 * Vorschläge für die nächste Nachricht des Nutzers: Nach einer Antwort des Companions fragt die App das Modell außerhalb des Verlaufs
 * nach 2 bis 3 kurzen Antworten, die der Nutzer wählen kann, statt selbst zu tippen. Nichts davon kommt in den Verlauf oder ins Gedächtnis.
 */
object ReplySuggestions {
    const val COUNT = 3
    const val MAX_CHARS = 140
    const val MAX_TOKENS = 200
    private const val TURNS = 6
    private const val TURN_CHARS = 600

    /** Die Anfrage an das Modell: der Companion kurz, die letzten Gesprächszüge (ohne Werkzeugergebnisse), dann die Bitte um JSON. */
    fun prompt(history: List<Message>, personaName: String, personaDescription: String, userName: String, language: String): List<WireMessage> {
        val german = language.trim().lowercase().let { it.startsWith("deu") || it.startsWith("ger") || it == "de" }
        val turns = history.filter { !it.isTool && it.content.isNotBlank() }.takeLast(TURNS)
        val user = userName.ifBlank { if (german) "Nutzer" else "User" }
        val persona = personaName.ifBlank { "Companion" }
        val log = turns.joinToString("\n\n") { m ->
            val who = if (m.role == "user") user else persona
            "$who: ${shorten(m.content)}"
        }
        val about = personaDescription.trim().take(400)
        return if (german) listOf(
            WireMessage("system", "Du hilfst $user beim Antworten in einem Chat mit $persona. Du schreibst nur die verlangte JSON-Liste."),
            WireMessage(
                "user",
                buildString {
                    if (about.isNotEmpty()) append("Über $persona: $about\n\n")
                    append("Bisheriger Chat:\n$log\n\n")
                    append("Schlage $COUNT kurze, deutlich verschiedene Nachrichten vor, die $user jetzt an $persona schreiben könnte. ")
                    append("Aus der Sicht von $user (nicht von $persona), in der Sprache des Chats ($language), natürlich und locker, je höchstens 15 Wörter. ")
                    append("Antworte nur mit einer JSON-Liste von Zeichenketten, zum Beispiel [\"…\", \"…\", \"…\"].")
                },
            ),
        ) else listOf(
            WireMessage("system", "You help $user reply in a chat with $persona. You write only the requested JSON list."),
            WireMessage(
                "user",
                buildString {
                    if (about.isNotEmpty()) append("About $persona: $about\n\n")
                    append("Chat so far:\n$log\n\n")
                    append("Suggest $COUNT short, clearly different messages that $user could send to $persona now. ")
                    append("From the point of view of $user (not $persona), in the language of the chat ($language), natural and casual, at most 15 words each. ")
                    append("Answer only with a JSON list of strings, for example [\"…\", \"…\", \"…\"].")
                },
            ),
        )
    }

    /** Liest die Antwort des Modells: eine JSON-Liste (auch in einem Codeblock), sonst nummerierte oder Aufzählungszeilen. Höchstens [COUNT]. */
    fun parse(raw: String, personaName: String = ""): List<String> {
        val text = raw.trim()
        val fromJson = jsonList(text)
        val candidates = fromJson ?: text.lines().map { line ->
            line.trim().replace(BULLET, "")
        }.filter { it.isNotEmpty() && !it.startsWith("[") && !it.startsWith("```") && !it.endsWith(":") }
        val out = mutableListOf<String>()
        for (c in candidates) {
            val s = clean(c, personaName)
            if (s.length < 2 || s.length > MAX_CHARS) continue
            if (out.any { it.equals(s, ignoreCase = true) }) continue
            out += s
            if (out.size == COUNT) break
        }
        return out
    }

    private fun jsonList(text: String): List<String>? {
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        val array = runCatching { Json.parseToJsonElement(text.substring(start, end + 1)) as? JsonArray }.getOrNull() ?: return null
        return array.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
    }

    /** Ohne Anführungszeichen, Markdown und vorangestellten Sprecher ("Ich: …", "Nutzer: …"). */
    private fun clean(s: String, personaName: String): String {
        var t = s.trim().trim('*', '_').trim()
        SPEAKER.find(t)?.let { m -> if (personaName.isBlank() || !m.groupValues[1].equals(personaName, ignoreCase = true)) t = t.substring(m.range.last + 1).trim() }
        t = t.trim().removeSurrounding("\"").removeSurrounding("„", "“").removeSurrounding("“", "”").removeSurrounding("»", "«").trim()
        return t.replace(Regex("""\s+"""), " ")
    }

    private fun shorten(s: String): String {
        val t = s.trim().replace(Regex("""\s+"""), " ")
        return if (t.length <= TURN_CHARS) t else "…" + t.takeLast(TURN_CHARS)
    }

    private val BULLET = Regex("""^(\d+[.)]|[-*•])\s*""")
    private val SPEAKER = Regex("""^(Ich|Du|Nutzer|User|Me|You)\s*:""", RegexOption.IGNORE_CASE)
}
