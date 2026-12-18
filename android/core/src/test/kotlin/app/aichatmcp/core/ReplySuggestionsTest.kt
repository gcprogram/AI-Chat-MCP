package app.aichatmcp.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReplySuggestionsTest {
    @Test
    fun parsesJsonList() {
        assertEquals(listOf("Erzähl mehr!", "Wirklich?", "Und dann?"), ReplySuggestions.parse("""["Erzähl mehr!", "Wirklich?", "Und dann?"]"""))
    }

    @Test
    fun parsesJsonInCodeBlockAndKeepsAtMostThree() {
        val raw = "Hier:\n```json\n[\"a b\", \"c d\", \"e f\", \"g h\"]\n```"
        assertEquals(listOf("a b", "c d", "e f"), ReplySuggestions.parse(raw))
    }

    @Test
    fun parsesNumberedLinesWithoutJson() {
        val raw = "Vorschläge:\n1. „Wie war dein Tag?“\n2) **Erzähl mir davon.**\n- Ich: Klingt gut!"
        assertEquals(listOf("Wie war dein Tag?", "Erzähl mir davon.", "Klingt gut!"), ReplySuggestions.parse(raw))
    }

    @Test
    fun dropsDuplicatesEmptyAndTooLong() {
        val long = "x".repeat(ReplySuggestions.MAX_CHARS + 1)
        assertEquals(listOf("Ja", "Nein"), ReplySuggestions.parse("""["Ja", "ja", "", "$long", "Nein"]"""))
        assertTrue(ReplySuggestions.parse("").isEmpty())
    }

    @Test
    fun promptHasLastTurnsWithoutToolsAndAsksForUserView() {
        val history = (1..10).map { Message(if (it % 2 == 1) "user" else "assistant", "Zug $it") } +
            Message("user", "Ergebnis", kind = TOOL_RESULT, tool = "wetter")
        val prompt = ReplySuggestions.prompt(history, "Mia", "Freundlich.", "Stefan", "Deutsch")
        val text = prompt.last().content
        assertEquals("system", prompt.first().role)
        assertTrue("Zug 10" in text && "Zug 5" in text)
        assertFalse("Zug 4" in text)
        assertFalse("Ergebnis" in text)
        assertTrue("Sicht von Stefan" in text && "JSON" in text)
        assertTrue("Mia: Zug 10" in text && "Stefan: Zug 9" in text)
    }

    @Test
    fun promptInEnglishForOtherLanguages() {
        val prompt = ReplySuggestions.prompt(listOf(Message("assistant", "Hi!")), "Ann", "", "", "English")
        assertTrue("point of view of User" in prompt.last().content)
    }

    @Test
    fun configKeepsChatInputSettings() {
        assertEquals(SUGGEST_AUTO, Config().suggestReplies)
        assertEquals(SUGGEST_AUTO, Config(suggestReplies = "quatsch").sanitize().suggestReplies)
        val c = Config.fromJson(Config(suggestReplies = SUGGEST_BUTTON, enterSends = true, privateKeyboard = true).toJson())
        assertEquals(SUGGEST_BUTTON, c.suggestReplies)
        assertTrue(c.enterSends && c.privateKeyboard)
        assertFalse(Config.fromJson("""{"model": "m"}""").enterSends)
    }
}
