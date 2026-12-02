package app.aichatmcp.core.translate

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private val DU = ADDRESS_HINTS.getValue(ADDRESS_DU)
private val SIE = ADDRESS_HINTS.getValue(ADDRESS_SIE)

/** Entspricht AddressTest in AI-Translator (tests/test_address.py des Desktop-Programms). */
class AddressTest {
    @Test
    fun hintOnlyForGermanTargetAndAChosenAddress() {
        assertEquals(DU, addressHint("Do you know?", "en", "de", ADDRESS_DU))
        assertEquals(SIE, addressHint("Do you know?", "en", "de-AT", ADDRESS_SIE))
        assertEquals("", addressHint("Do you know?", "en", "de", ADDRESS_AUTO))
        assertEquals("", addressHint("Do you know?", "en", "fr", ADDRESS_DU))
    }

    @Test
    fun englishTextNeedsAYou() {
        for (text in listOf("Is this yours?", "Help yourself.", "YOUR turn.", "Behave yourselves!")) {
            assertEquals(text, DU, addressHint(text, "en", "de", ADDRESS_DU))
        }
        for (text in listOf("The young man left.", "Bayou country.", "She left.")) {
            assertEquals(text, "", addressHint(text, "en", "de", ADDRESS_DU))
        }
    }

    @Test
    fun otherSourceLanguagesAndSystemPromptAlwaysGetIt() {
        assertEquals(SIE, addressHint("Tu viens ?", "fr", "de", ADDRESS_SIE))
        assertEquals(SIE, addressHint("Il pleut.", "fr", "de", ADDRESS_SIE))
        assertEquals(DU, addressHint(null, "en", "de", ADDRESS_DU))
    }

    @Test
    fun normalize() {
        assertEquals(ADDRESS_SIE, normalizeAddress("Sie"))
        assertEquals(ADDRESS_DU, normalizeAddress(" DU "))
        for (value in listOf("", null, "ihr", "3")) assertEquals(ADDRESS_AUTO, normalizeAddress(value))
    }

    @Test
    fun hintStandsInTheInstructionTextOfEachTurn() {
        val prompt = gemmaPrompt("Are you there?", "en", "de", context = "Where are you?" to "Wo bist du?", address = ADDRESS_DU)
        assertEquals(2, prompt.split(DU).size - 1)
        assertTrue(prompt.lastIndexOf(DU) < prompt.lastIndexOf("Please translate the following"))
        assertFalse(DU in gemmaPrompt("Are you there?", "en", "de"))
    }

    @Test
    fun turnWithoutYouGetsNoHint() {
        val prompt = gemmaPrompt("Are you there?", "en", "de", context = "It rained." to "Es regnete.", address = ADDRESS_SIE)
        assertEquals(1, prompt.split(SIE).size - 1)
        assertTrue(prompt.indexOf(SIE) > prompt.indexOf("Es regnete."))
    }

    @Test
    fun chatSystemPromptGetsTheHint() {
        val prompt = chatSystemPrompt("Translate from {source} to {target}.", "en", "de", mapOf("Potion" to "Trank"), ADDRESS_SIE)
        assertTrue(SIE.trim() in prompt)
        assertTrue(prompt.indexOf(SIE.trim()) < prompt.indexOf("glossary"))
        assertFalse("Sie" in chatSystemPrompt("Translate from {source} to {target}.", "en", "de", emptyMap()))
    }

    @Test
    fun pipelineSendsTheHint() = runTest {
        val backend = FakeBackend { _, _ -> Completion("Kommst du?", "stop") }
        val config = TranslateConfig(model = "google.translategemma-4b-it", langSource = "en", langTarget = "de", address = "du").sanitized()
        TranslationPipeline(backend, config).translateChunk(Chunk(1, "Are you coming?"), emptyMap())
        assertTrue(DU in backend.calls[0].prompt)
    }

    @Test
    fun configDefaultAndUnknownValues() {
        assertEquals(ADDRESS_AUTO, TranslateConfig().address)
        assertEquals(ADDRESS_AUTO, TranslateConfig(address = "formal").sanitized().address)
        assertEquals(ADDRESS_SIE, TranslateConfig(address = "Sie").sanitized().address)
    }
}
