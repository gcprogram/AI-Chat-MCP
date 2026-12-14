package app.aichatmcp.core.studio

/**
 * Satzlisten im Format von `tools/voice`: eine Zeile je Satz, Zeilen mit `#` sind Erklärungen und werden nie aufgenommen,
 * eine Zeile `## Titel` beginnt einen Teil (z. B. eine Stufe der Standardliste `sentences_standard_de.txt`).
 * Gegenstück zu `load_sentences`/`load_sections` in `tools/voice/voicelib.py`.
 */
object SentenceList {
    data class Section(val title: String, val sentences: List<String>)

    private fun isComment(line: String) = line.trimStart().startsWith("#")

    /** Ersetzt Kommentarzeilen durch Leerzeilen (Absatzgrenzen bleiben), bevor ein Text in Sätze zerlegt wird. */
    fun stripComments(text: String): String =
        text.replace("\r\n", "\n").lines().joinToString("\n") { if (isComment(it)) "" else it }

    /** Teile einer Satzliste; Sätze vor dem ersten `## Titel` bilden einen Teil ohne Titel. Leere Teile fallen weg. */
    fun sections(text: String): List<Section> {
        val result = mutableListOf<Section>()
        var title = ""
        var current = mutableListOf<String>()
        fun flush() {
            if (current.isNotEmpty()) result += Section(title, current)
            current = mutableListOf()
        }
        for (raw in text.replace("\r\n", "\n").lines()) {
            val line = raw.trim()
            when {
                line.startsWith("## ") -> { flush(); title = line.removePrefix("## ").trim() }
                line.isEmpty() || isComment(line) -> Unit
                else -> current += line
            }
        }
        flush()
        return result
    }
}
