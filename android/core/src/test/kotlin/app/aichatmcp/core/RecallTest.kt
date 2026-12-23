package app.aichatmcp.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecallTest {
    private val book = listOf(
        "Am Morgen frühstückte Tom Brot mit Marmelade und las die Zeitung.",
        "In der Nacht erschien der Geist an der Wand, und der Atem gefror.",
        "Der Schmied goss eine Silberklinge gegen die Werwölfe im Tal.",
        "Mittags regnete es, und die Straße war leer.",
        "Zwei Geister schwebten durch die Tür, ein Schrei gellte durch das Haus.",
    )

    private fun index() = TextIndex(book.mapIndexed { i, t -> Passage(i, "Buch", t) })

    @Test
    fun searchFindsInflectedAndCompoundWords() {
        assertEquals(setOf(1, 4), index().search("Geistern", 5).map { it.index }.toSet())
        assertEquals(2, index().search("Silber", 1).single().index)
        assertEquals(2, index().search("Werwolf", 1).single().index)
        assertEquals(setOf(1, 4), index().search("Geisterbegegnung", 5).map { it.index }.toSet())
        assertTrue(index().search("Raumschiff", 5).isEmpty())
        assertTrue(index().search("der die und", 5).isEmpty())
        assertTrue(TextIndex(emptyList()).search("Geist", 5).isEmpty())
        assertEquals(TextIndex.stem("wolf"), TextIndex.stem("wolves"))
    }

    @Test
    fun splitKeepsAllTextAndRespectsTheSize() {
        val long = (1..60).joinToString(" ") { "Satz Nummer $it endet hier." }
        val pieces = TextIndex.split("Kurz.\n\nAuch kurz.\n\n$long\r\n\r\nEnde.", 300)
        assertTrue(pieces.all { it.length <= 450 }, pieces.map { it.length }.toString())
        assertTrue(pieces.first().startsWith("Kurz.\nAuch kurz."))
        val words = pieces.joinToString(" ").split(Regex("\\s+"))
        assertEquals(("Kurz. Auch kurz. $long Ende.").split(" "), words)
    }

    @Test
    fun materialKeepsTheOrderOfTheBookWithinTheBudget() {
        val found = index().material("Schrei Geist Atem", 200)
        assertEquals(listOf(1, 4), found.map { it.index })
        assertEquals(1, index().material("Schrei Geist Atem", 10).size) // das beste immer, auch wenn es länger ist
    }

    @Test
    fun scenesAreContiguousDoNotOverlapAndStayInOneBook() {
        val quiet = { n: Int -> "Absatz $n handelt vom Wetter und vom Essen in der Stadt." }
        val a = (0 until 30).map { if (it in 10..12) "Der Geist kam näher, Kälte und Schrei $it." else quiet(it) }
        val b = (0 until 30).map { if (it in 0..1) "Ein Geist stand dort, ein Schrei $it." else quiet(it) }
        val all = a.mapIndexed { i, t -> Passage(i, "A", t) } + b.mapIndexed { i, t -> Passage(30 + i, "B", t) }
        val scenes = TextIndex(all).scenes("Geist Schrei Kälte", 3, 300)
        assertEquals(2, scenes.size) // mehr Szenen gibt es nicht
        assertTrue(scenes[0].map { it.index }.containsAll(listOf(10, 11, 12)))
        assertTrue(scenes[0].first().index < 10, "etwas Text davor: ${scenes[0].map { it.index }}")
        assertEquals(30, scenes[1].first().index) // nicht über die Buchgrenze zurück
        scenes.forEach { s -> assertEquals(s.map { it.index }, (s.first().index..s.last().index).toList()); assertEquals(1, s.map { it.source }.distinct().size) }
        assertTrue(TextIndex(all).scenes("Raumschiff", 3, 300).isEmpty())
    }

    @Test
    fun pickKeepsRecentAndRelevantLines() {
        val lines = listOf("- Der Schlüssel liegt unter der Eiche.") + (1..30).map { "- Belanglose Tatsache Nummer $it über das Wetter." } + "- Ganz neu: Mara ist verletzt."
        val picked = Recall.pick(lines, "Mara sucht den Schlüssel an der Eiche", 300, keepLast = 1)
        assertEquals(lines.first(), picked.first()) // alt, aber wichtig für den nächsten Schritt
        assertEquals(lines.last(), picked.last())
        assertTrue(picked.sumOf { it.length + 1 } <= 300)
        assertEquals(lines, Recall.pick(lines, "egal", 100_000))
        assertTrue(Recall.pick(listOf("x".repeat(500)), "egal", 100).single().length <= 102)
        assertTrue(Recall.pick(emptyList(), "egal", 100).isEmpty())
    }

    @Test
    fun passagesOnlyWhenTheyReallyFit() {
        val old = (1..20).map { "Mia" to "Sie redete über das Wetter und den Markt, Tag $it." } + ("Ren" to "Ren versteckte das Amulett in der hohlen Eiche am Fluss.")
        assertEquals(listOf("Ren"), Recall.passages(old, "Wo ist das Amulett? Die Eiche war leer.", 400).map { it.source })
        assertTrue(Recall.passages(old, "Raumschiff Galaxie", 400).isEmpty())
        assertTrue(Recall.passages(emptyList(), "Amulett", 400).isEmpty())
    }
}
