package app.aichatmcp.core

import app.aichatmcp.core.StoryProof.Change
import app.aichatmcp.core.StoryProof.Outcome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ein Korrektor mit fester Antwort; merkt sich die Anfrage. */
private class ProofBackend(val cancelIt: Boolean = false, val answer: (String) -> String) : LlmBackend {
    var messages: List<WireMessage> = emptyList()
    var temperature = -1.0
    var extra: Map<String, Double>? = null

    override fun streamChat(
        model: String, messages: List<WireMessage>, temperature: Double, maxTokens: Int, stop: List<String>, cancel: CancelToken, extra: Map<String, Double>,
    ): Flow<StreamEvent> = flow {
        this@ProofBackend.messages = messages
        this@ProofBackend.temperature = temperature
        this@ProofBackend.extra = extra
        for (piece in answer(messages.last().content.substringBefore("\n\nGib den korrigierten")).chunked(9)) emit(StreamEvent.Content(piece))
        if (cancelIt) cancel.cancel()
    }
}

class StoryProofTest {
    private val wrong = "Haruka hielt ein langes Schwert, das Miasem Blut in den Adern gefrieren ließ. Ren öffte den Mund."
    private val right = "Haruka hielt ein langes Schwert, das Mias Blut in den Adern gefrieren ließ. Ren öffnete den Mund."

    private fun story(vararg entries: StoryEntry) = Story(
        "s", "Die Brücke", setup = StorySetup("Nachts an einer Brücke.", userName = "Tom"),
        members = listOf(StoryMember("haruka", "Haruka"), StoryMember("ren", "Ren"), StoryMember("mia", "Mia")), entries = entries.toList(),
    )

    private fun line(text: String) = StoryEntry(EntryKind.LINE, speaker = "ren", text = text, model = "m")

    @Test
    fun onlyTextsOfTheModelAreChecked() {
        val s = story(StoryEntry(EntryKind.NARRATION, text = "Nacht."), line("Ren kam."), StoryEntry(EntryKind.USER, text = "Ich komm auch"),
            StoryEntry(EntryKind.DIRECTION, text = "Lauf!", target = "ren"), StoryEntry(EntryKind.USER_DIRECTION, text = "Sturm"), line("Mia ging.").copy(proofed = true))
        assertEquals(listOf(0, 1), StoryProof.pending(s))
        assertEquals(3, StoryProof.total(s))
        assertEquals(listOf(0, 1, 5), StoryProof.pending(StoryProof.reset(s)))
    }

    @Test
    fun changesListsTheCorrectedWords() {
        assertEquals(listOf(Change("Miasem", "Mias"), Change("öffte", "öffnete")), StoryProof.changes(wrong, right))
        assertEquals(emptyList(), StoryProof.changes(wrong, wrong))
        assertEquals(listOf(Change("", "sehr")), StoryProof.changes("Es war kalt.", "Es war sehr kalt."))
        assertEquals(listOf(Change("sehr", "")), StoryProof.changes("Es war sehr kalt.", "Es war kalt."))
    }

    @Test
    fun correctionIsTakenOverAndCanBeUndone() {
        val (s, outcome) = StoryProof.apply(story(line(wrong)), 0, right)
        assertEquals(Outcome.CORRECTED, outcome)
        assertEquals(right, s.entries[0].text)
        assertEquals(wrong, s.entries[0].original)
        assertEquals("m", s.entries[0].model) // der Verfasser bleibt
        assertEquals(1, StoryProof.correctedCount(s))
        assertTrue(StoryProof.pending(s).isEmpty())
        assertTrue("öffnete" in StoryExport.markdown(s) && "öffte" !in StoryExport.markdown(s))

        val back = StoryProof.undoAll(s)
        assertEquals(wrong, back.entries[0].text)
        assertEquals("", back.entries[0].original)
        assertTrue(StoryProof.pending(back).isEmpty()) // nicht gleich wieder dieselbe Änderung
    }

    @Test
    fun secondPassKeepsTheFirstOriginal() {
        val first = StoryProof.apply(story(line(wrong)), 0, right).first
        val better = right.replace("langes Schwert", "langes, schmales Schwert")
        val second = StoryProof.apply(StoryProof.reset(first), 0, better).first
        assertEquals(better, second.entries[0].text)
        assertEquals(wrong, second.entries[0].original)
        // kommt das Original wieder heraus, ist nichts mehr als korrigiert markiert
        assertEquals("", StoryProof.apply(second, 0, wrong).first.entries[0].original)
    }

    @Test
    fun rewritingShorteningAndAnsweringAreRejected() {
        val s = story(line(wrong))
        val bad = listOf(
            "", // leere Antwort (z. B. Kontext voll)
            "Haruka hielt ein langes Schwert.", // gekürzt
            "Der Text enthält zwei Fehler: „Miasem“ und „öffte“.", // geantwortet statt korrigiert
            "In der Dunkelheit zog die Kriegerin Haruka ihre Klinge, und Mia erstarrte, während Ren verblüfft den Mund aufriss.", // neu geschrieben
            right.replace("Ren", "Rolf"), // Name geändert
            right.replace(". Ren", ".\n\nRen"), // Absätze verschoben
        )
        for (raw in bad) {
            val (after, outcome) = StoryProof.apply(s, 0, raw)
            assertEquals(Outcome.REJECTED, outcome, raw)
            assertEquals(wrong, after.entries[0].text)
            assertEquals("", after.entries[0].original)
            assertTrue(after.entries[0].proofed)
        }
    }

    @Test
    fun shortContributionsMayChangeAFewWords() {
        assertTrue(StoryProof.accept("Er gehen schnell.", "Er ging schnell.", emptyList()))
        assertFalse(StoryProof.accept("Er ging schnell nach Hause.", "Am Abend kam die Frau zurück.", emptyList()))
    }

    @Test
    fun wrappingOfTheAnswerIsRemoved() {
        val spoken = "Ren rief: „Halt!“ Dann lief er."
        for (raw in listOf(spoken, "Korrigierter Text:\n$spoken", "Hier ist der korrigierte Text:\n\n$spoken", "```\n$spoken\n```", "Ren rief: \"Halt!\" Dann lief er.", "Ren rief: „Halt!\" Dann lief er."))
            assertEquals(Outcome.UNCHANGED, StoryProof.apply(story(line(spoken)), 0, raw).second, raw)
    }

    @Test
    fun engineAsksForACorrectionOnly() = runBlocking {
        val backend = ProofBackend { it.replace("Miasem", "Mias").replace("öffte", "öffnete") }
        val engine = StoryEngine({ backend }, { Config(temperature = 0.9, repeatPenalty = 1.2) }, { "m" })
        val (s, outcome) = engine.proofread(story(StoryEntry(EntryKind.NARRATION, text = "Nacht."), line(wrong)), 1)!!
        assertEquals(Outcome.CORRECTED, outcome)
        assertEquals(right, s.entries[1].text)
        assertFalse(s.entries[0].proofed)
        assertEquals(0.1, backend.temperature)
        assertEquals(emptyMap(), backend.extra) // Strafen für Wiederholungen würden das Abschreiben stören
        assertTrue("Haruka, Ren, Mia, Tom" in backend.messages.last().content)
        assertNull(StoryEngine({ ProofBackend(cancelIt = true) { right } }, { Config() }, { "m" }).proofread(story(line(wrong)), 0))
    }

    @Test
    fun oldStoriesWithoutTheNewFieldsStillLoad() {
        val e = AppJson.decodeFromString(StoryEntry.serializer(), """{"kind":"LINE","speaker":"ren","text":"Ren kam."}""")
        assertEquals("", e.original)
        assertFalse(e.proofed)
    }
}
