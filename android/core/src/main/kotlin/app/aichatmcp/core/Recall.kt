package app.aichatmcp.core

import kotlin.math.ln

/** Ein Stück Text in der Ablage: laufende Nummer, Herkunft (Buch, Kapitel) und Wortlaut. */
data class Passage(val index: Int, val source: String, val text: String)

/**
 * Die Ablage zum Nachschlagen ("RAG"): Texte werden in kurze Stücke geteilt, und zu einer Frage oder einem Kapitelplan kommen nur die passenden in den Prompt.
 *
 * Die Suche ist eine Wortsuche (BM25) ohne Embedding-Modell: Sie läuft auf jedem Handy sofort und ohne Netz. Gegen den Nachteil (sie kennt keine Synonyme) helfen
 * gekürzte Wortstämme ("Geister" findet "Geist"), zusammengesetzte Wörter ("Silber" findet "Silberklinge" und umgekehrt) und Suchwörter vom Modell
 * ([WorldPrompts.searchWords]).
 */
class TextIndex(val passages: List<Passage>) {
    private val lengths = IntArray(passages.size)
    private val postings = HashMap<String, HashMap<Int, Int>>() // Stamm -> Stück -> Anzahl
    private val average: Double

    init {
        passages.forEachIndexed { i, p ->
            for (w in stems(p.text)) {
                lengths[i]++
                postings.getOrPut(w) { HashMap() }.merge(i, 1, Int::plus)
            }
        }
        average = (lengths.sum().toDouble() / passages.size.coerceAtLeast(1)).coerceAtLeast(1.0)
    }

    /** Bewertung jedes Stücks zur Anfrage; 0 = kein Wort kommt vor. */
    fun scores(query: String): DoubleArray {
        val out = DoubleArray(passages.size)
        for (q in stems(query).distinct()) {
            val counts = HashMap<Int, Double>()
            for ((word, hits) in postings) {
                val weight = related(q, word)
                if (weight > 0) hits.forEach { (i, n) -> counts.merge(i, n * weight, Double::plus) }
            }
            if (counts.isEmpty()) continue
            val rare = ln(1 + (passages.size - counts.size + 0.5) / (counts.size + 0.5))
            for ((i, n) in counts) out[i] += rare * n * (K + 1) / (n + K * (1 - B + B * lengths[i] / average))
        }
        return out
    }

    /** Die passendsten Stücke, das beste zuerst. */
    fun search(query: String, max: Int): List<Passage> {
        val s = scores(query)
        return passages.indices.filter { s[it] > 0 }.sortedByDescending { s[it] }.take(max).map { passages[it] }
    }

    /** Die passendsten Stücke bis zusammen [maxChars] Zeichen, in der Reihenfolge des Textes. */
    fun material(query: String, maxChars: Int): List<Passage> {
        var used = 0
        return search(query, passages.size).takeWhile { used += it.text.length; used <= maxChars || used == it.text.length }.sortedBy { it.index }
    }

    /**
     * Zusammenhängende Szenen: die [count] Abschnitte von etwa [size] Zeichen, in denen sich die Treffer häufen, in der Reihenfolge des Buches. Ein wenig Text
     * davor gehört dazu, weil sich eine Begegnung meist vorher ankündigt.
     */
    fun scenes(query: String, count: Int, size: Int): List<List<Passage>> {
        if (passages.isEmpty()) return emptyList()
        val s = scores(query)
        val perScene = (size / (passages.sumOf { it.text.length } / passages.size).coerceAtLeast(1)).coerceAtLeast(1)
        val taken = BooleanArray(passages.size)
        val out = mutableListOf<IntRange>()
        while (out.size < count) {
            var best: IntRange? = null
            var bestSum = 0.0
            for (start in 0..(passages.size - perScene).coerceAtLeast(0)) {
                val range = start until minOf(start + perScene, passages.size)
                if (range.any { taken[it] } || passages[range.first].source != passages[range.last].source) continue
                val sum = range.sumOf { s[it] }
                if (sum > bestSum) { bestSum = sum; best = range }
            }
            val found = best ?: break
            // beginnt die Fundstelle gleich am Anfang des Fensters, etwas früher einsetzen
            var from = found.first
            val firstHit = found.first { s[it] > 0 }
            var lead = perScene / 4 - (firstHit - found.first)
            while (lead-- > 0 && from > 0 && !taken[from - 1] && passages[from - 1].source == passages[found.first].source) from--
            val range = from until minOf(from + perScene, passages.size)
            range.forEach { taken[it] = true }
            out += range
        }
        return out.sortedBy { it.first }.map { r -> r.map { passages[it] } }
    }

    companion object {
        private const val K = 1.4
        private const val B = 0.6

        private val WORD = Regex("[\\p{L}\\p{N}]+")

        // häufige Wörter ohne eigene Aussage; der Rest regelt sich über die Seltenheit
        private val STOP = (
            "der die das den dem des ein eine einer eines einem einen und oder aber nicht ist sind war waren wird werden wurde hat haben hatte hatten sich sie er es wir ihr ihm ihn ihre ihren seine seinen " +
                "mit von vom zum zur für auf aus bei nach über unter vor wie was wer wen wem wann warum welche welcher welches als auch nur noch schon dann wenn dass weil man mir mich dir dich kann können gibt " +
                "the and but not are was were has have had his her him she they them their you your with from for that this what who whom when why which how into onto there then than can could would does did about all"
            ).split(' ').toSet()

        private val ENDINGS = listOf("ern", "em", "en", "er", "es", "e", "n", "s", "ing", "ed")

        /** Grober Wortstamm für Deutsch und Englisch: Umlaute zusammengelegt, Endungen ab, "wolves" wie "wolf". */
        fun stem(word: String): String {
            var w = word.lowercase().replace('ä', 'a').replace('ö', 'o').replace('ü', 'u').replace("ß", "ss")
            ENDINGS.firstOrNull { w.endsWith(it) && w.length - it.length >= 3 }?.let { w = w.dropLast(it.length) }
            return if (w.endsWith("v")) w.dropLast(1) + "f" else w
        }

        fun stems(text: String): List<String> = WORD.findAll(text).map { it.value }.filter { it.length >= 3 && it.lowercase() !in STOP }.map(::stem).toList()

        /** Wie gut ein Wort des Textes zu einem Suchwort passt: gleich 1, zusammengesetzt 0,6, sonst 0. */
        private fun related(query: String, word: String): Double = when {
            query == word -> 1.0
            query.length >= 4 && word.startsWith(query) || query.length >= 5 && word.contains(query) -> 0.6
            word.length >= 5 && (query.startsWith(word) || query.endsWith(word)) -> 0.6
            else -> 0.0
        }

        /** Teilt einen Text an Absätzen in Stücke von etwa [size] Zeichen (kurze Absätze zusammen, sehr lange an Satzenden geteilt). */
        fun split(text: String, size: Int = 700): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            fun close() { if (cur.isNotBlank()) out += cur.toString().trim(); cur.setLength(0) }
            for (p in text.replace("\r\n", "\n").split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() }) {
                val pieces = if (p.length <= size * 3 / 2) listOf(p) else sentences(p, size)
                for (piece in pieces) {
                    if (cur.isNotEmpty() && cur.length + piece.length > size) close()
                    if (cur.isNotEmpty()) cur.append('\n')
                    cur.append(piece)
                }
            }
            close()
            return out
        }

        private fun sentences(p: String, size: Int): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            for (s in p.split(Regex("(?<=[.!?…][“”\"»«]?)\\s+")).flatMap { it.chunked(size) }) {
                if (cur.isNotEmpty() && cur.length + s.length > size) { out += cur.toString(); cur.setLength(0) }
                if (cur.isNotEmpty()) cur.append(' ')
                cur.append(s)
            }
            if (cur.isNotEmpty()) out += cur.toString()
            return out
        }

        /** Ablage aus benannten Texten (Buch oder Kapitel -> Text). */
        fun of(texts: List<Pair<String, String>>, size: Int = 700): TextIndex {
            var n = 0
            return TextIndex(texts.flatMap { (source, text) -> split(text, size).map { Passage(n++, source, it) } })
        }
    }
}

/** Auswahl für den Prompt: Was nicht mehr hineinpasst, wird nach Bedeutung für den nächsten Schritt weggelassen, nicht einfach vorn abgeschnitten. */
object Recall {
    /**
     * Höchstens [maxChars] Zeichen aus [lines]: immer die letzten [keepLast] (das eben Geschehene), dann die zu [query] passenden, dann die neuesten; Reihenfolge wie in [lines].
     */
    fun pick(lines: List<String>, query: String, maxChars: Int, keepLast: Int = 0): List<String> {
        val all = lines.map { it.trim() }.filter { it.isNotEmpty() }
        if (all.sumOf { it.length + 1 } <= maxChars) return all
        val s = TextIndex(all.mapIndexed { i, t -> Passage(i, "", t) }).scores(query)
        val order = all.indices.toList().takeLast(keepLast).reversed() + all.indices.filter { s[it] > 0 }.sortedByDescending { s[it] } + all.indices.reversed()
        val chosen = sortedSetOf<Int>()
        var used = 0
        for (i in order) {
            if (i in chosen || used + all[i].length + 1 > maxChars) continue
            chosen += i
            used += all[i].length + 1
        }
        if (chosen.isEmpty() && all.isNotEmpty()) return listOf("… " + all.last().takeLast(maxChars).trimStart())
        return chosen.map { all[it] }
    }

    /** Frühere Stellen, die deutlich zu [query] passen (höchstens [maxChars] Zeichen), in ihrer Reihenfolge; leer, wenn nichts passt. */
    fun passages(texts: List<Pair<String, String>>, query: String, maxChars: Int, size: Int = 300): List<Passage> {
        if (maxChars < 80 || texts.isEmpty()) return emptyList()
        val index = TextIndex.of(texts, size)
        val s = index.scores(query)
        val best = s.maxOrNull() ?: 0.0
        if (best < MIN_SCORE) return emptyList()
        var used = 0
        return index.search(query, 6).filter { s[it.index] >= best * 0.5 && s[it.index] >= MIN_SCORE }
            .filter { p -> (used + p.text.length <= maxChars).also { if (it) used += p.text.length } }.sortedBy { it.index }
    }

    private const val MIN_SCORE = 2.0
}
