package app.aichatmcp.core

/**
 * "Korrektur lesen" für gemeinsame Geschichten: Das Modell liest jeden Beitrag noch einmal einzeln und verbessert nur Fehler. Anlass: Gemma 4 26B schreibt
 * flüssig, macht aber einzelne Schreibfehler ("Miasem Blut", "öffte"); beim zweiten Lesen mit niedriger Temperatur findet es sie selbst.
 *
 * Ein Modell kann dabei auch umschreiben, kürzen oder antworten statt korrigieren. Deshalb wird jede Fassung geprüft ([accept]) und nur übernommen, wenn sie
 * dem Original fast gleicht; das Original bleibt in [StoryEntry.original] und lässt sich zurückholen ([undo]). Zeilen des Nutzers und Regie bleiben unberührt.
 */
object StoryProof {
    /** Was aus einem Beitrag wurde. */
    enum class Outcome { UNCHANGED, CORRECTED, REJECTED }

    data class Change(val before: String, val after: String)

    private fun g(s: Story, de: String, en: String) = if (s.german) de else en

    private fun readable(e: StoryEntry) = (e.kind == EntryKind.LINE || e.kind == EntryKind.NARRATION) && e.text.isNotBlank()

    /** Beiträge, die noch nicht geprüft sind (Index in [Story.entries]). */
    fun pending(s: Story): List<Int> = s.entries.indices.filter { readable(s.entries[it]) && !s.entries[it].proofed }

    /** Wie viele Beiträge sich überhaupt prüfen lassen. */
    fun total(s: Story): Int = s.entries.count { readable(it) }

    fun correctedCount(s: Story): Int = s.entries.count { it.original.isNotEmpty() }

    /** Alles noch einmal prüfen lassen (z. B. mit einem anderen Modell); die Originale bleiben erhalten. */
    fun reset(s: Story): Story = s.copy(entries = s.entries.map { if (it.proofed) it.copy(proofed = false) else it })

    fun messages(s: Story, index: Int): List<WireMessage> {
        val names = (s.members.map { it.name } + s.setup.userName).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")
        return listOf(
            WireMessage("system", g(s, "Du bist Korrektor. Du verbesserst nur Fehler in Rechtschreibung, Grammatik und Wortwahl. Stil und Inhalt bleiben unverändert.",
                "You are a proofreader for texts in ${s.setup.language}. You only correct mistakes in spelling, grammar and word choice. Style and content stay unchanged.")),
            WireMessage("user", s.entries[index].text.trim() + "\n\n" +
                g(s, "Gib den korrigierten Text vollständig zurück, sonst nichts. Ist er fehlerfrei, gib ihn unverändert zurück. Diese Namen sind richtig: $names.",
                    "Return the complete corrected text and nothing else. If it has no mistakes, return it unchanged. These names are correct: $names.")),
        )
    }

    /** Großzügig: Der Text kommt ganz zurück. Reicht es doch nicht, fällt die gekürzte Fassung bei [accept] durch. */
    fun maxTokens(s: Story, index: Int): Int = (s.entries[index].text.length / 2 + 120).coerceAtMost(2048)

    private val INTRO = Regex("""^(?:hier ist |here is )?(?:der |the )?(?:korrigierte[rn]? text|corrected text)[^\n:]*:\s*""", RegexOption.IGNORE_CASE)

    /** Entfernt Beiwerk der Antwort (Codeblock, "Korrigierter Text:") und gleicht die Anführungszeichen dem Original an. */
    fun clean(raw: String, original: String, german: Boolean): String {
        var t = raw.replace("\r", "").trim()
        if (t.startsWith("```") && t.endsWith("```") && t.length > 6) t = t.removeSuffix("```").substringAfter('\n', "").trim()
        t = t.replace(INTRO, "").replace(Regex("[ \t]+\n"), "\n").trim()
        if (german) t = StoryDirector.germanQuotes(t)
        if (german && '"' in t && '"' !in original) {
            var open = false
            t = t.map { c -> if (c == '"') { open = !open; if (open) '„' else '“' } else c }.joinToString("")
        }
        return t
    }

    private fun words(t: String) = t.split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun paragraphs(t: String) = t.split(Regex("\n+")).count { it.isNotBlank() }

    /** Die geänderten Stellen, Wort für Wort verglichen (längste gemeinsame Folge); benachbarte Änderungen zusammengefasst. */
    fun changes(before: String, after: String): List<Change> {
        val a = words(before)
        val b = words(after)
        val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        val out = mutableListOf<Change>()
        val gone = mutableListOf<String>()
        val new = mutableListOf<String>()
        fun flush() {
            if (gone.isNotEmpty() || new.isNotEmpty()) out += Change(gone.joinToString(" "), new.joinToString(" "))
            gone.clear()
            new.clear()
        }
        var i = 0
        var j = 0
        while (i < a.size || j < b.size) {
            if (i < a.size && j < b.size && a[i] == b[j]) { flush(); i++; j++ }
            else if (j >= b.size || (i < a.size && lcs[i + 1][j] >= lcs[i][j + 1])) gone += a[i++]
            else new += b[j++]
        }
        flush()
        return out
    }

    /**
     * Ist [corrected] eine Korrektur und keine neue Fassung? Gleiche Zahl von Absätzen, ähnliche Länge, höchstens ein Viertel der Wörter geändert
     * (drei sind immer erlaubt) und jeder Name aus dem Original noch da.
     */
    fun accept(original: String, corrected: String, names: List<String>): Boolean {
        if (corrected.isBlank() || paragraphs(corrected) != paragraphs(original)) return false
        val n = words(original).size
        val changed = changes(original, corrected).sumOf { maxOf(words(it.before).size, words(it.after).size) }
        if (changed > maxOf(3, n / 4)) return false
        if (kotlin.math.abs(corrected.length - original.length) > maxOf(20, original.length / 5)) return false
        return names.filter { it.isNotBlank() }.all { name ->
            val re = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(name) + "(?![\\p{L}\\p{N}])")
            !re.containsMatchIn(original) || re.containsMatchIn(corrected)
        }
    }

    /** Übernimmt die Antwort des Modells für Beitrag [index]; der Beitrag gilt danach als geprüft. */
    fun apply(s: Story, index: Int, raw: String): Pair<Story, Outcome> {
        val e = s.entries[index]
        val before = e.text.trim()
        val after = clean(raw, before, s.german)
        val outcome = when {
            after == before -> Outcome.UNCHANGED
            accept(before, after, s.members.map { it.name }) -> Outcome.CORRECTED
            else -> Outcome.REJECTED
        }
        val updated = if (outcome == Outcome.CORRECTED) corrected(e, after) else e
        return s.copy(entries = s.entries.toMutableList().also { it[index] = updated.copy(proofed = true) }) to outcome
    }

    /** Beim zweiten Durchgang bleibt das erste Original stehen; kommt genau das wieder heraus, ist nichts mehr korrigiert. */
    private fun corrected(e: StoryEntry, after: String): StoryEntry {
        val original = e.original.ifEmpty { e.text }
        return e.copy(text = after, original = if (original.trim() == after) "" else original)
    }

    /** Holt das Original eines Beitrags zurück; er gilt weiter als geprüft (sonst käme dieselbe Änderung wieder). */
    fun undo(s: Story, index: Int): Story {
        val e = s.entries.getOrNull(index) ?: return s
        if (e.original.isEmpty()) return s
        return s.copy(entries = s.entries.toMutableList().also { it[index] = e.copy(text = e.original, original = "") })
    }

    fun undoAll(s: Story): Story = s.entries.indices.fold(s) { acc, i -> undo(acc, i) }
}
