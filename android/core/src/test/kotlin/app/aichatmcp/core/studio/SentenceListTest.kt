package app.aichatmcp.core.studio

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SentenceListTest {
    private val sample = """
        # Erklärung oben, wird nie aufgenommen.
        ## Stufe 1: Grundlaute
        Der erste Satz ist kurz.
        # --- Gruppe ---
        Der zweite Satz folgt sogleich.

        ## Stufe 2: Seltene Laute
        Drei Brote liegen drüben auf dem Tisch.
    """.trimIndent()

    @Test
    fun sectionsSkipCommentsLikeInPython() {
        val sections = SentenceList.sections(sample)
        assertEquals(listOf("Stufe 1: Grundlaute", "Stufe 2: Seltene Laute"), sections.map { it.title })
        assertEquals(listOf("Der erste Satz ist kurz.", "Der zweite Satz folgt sogleich."), sections[0].sentences)
        assertEquals(listOf("Drei Brote liegen drüben auf dem Tisch."), sections[1].sentences)
    }

    @Test
    fun importedFileLosesItsCommentLines() {
        val sentences = SentenceSplitter.split(SentenceList.stripComments(sample))
        assertTrue(sentences.none { "Erklärung" in it || "Stufe" in it || "Gruppe" in it }, sentences.toString())
        assertEquals(3, sentences.size, sentences.toString())
    }

    @Test
    fun standardListHasThreeStagesWithoutDuplicates() {
        val file = File("../../tools/voice/sentences_standard_de.txt")
        val sections = SentenceList.sections(file.readText())
        assertEquals(3, sections.size)
        assertTrue(sections.all { it.title.startsWith("Stufe ") && it.sentences.isNotEmpty() })
        val all = sections.flatMap { it.sentences }
        assertEquals(all.size, all.toSet().size, "doppelte Sätze in der Standardliste")
        // das Studio übernimmt die Stufen zeilenweise: jede Zeile muss sich als eine Aufnahme sprechen lassen
        val bad = all.filter { line -> line.any { it.isDigit() } || line.split(' ').size !in 3..28 }
        assertTrue(bad.isEmpty(), "Zeilen mit Ziffern oder unpassender Länge: $bad")
    }
}
