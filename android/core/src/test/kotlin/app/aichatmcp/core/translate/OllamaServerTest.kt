package app.aichatmcp.core.translate

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TranslateGemma hinter Ollama (z. B. über den llm-server): Chat statt Roh-Prompt (spiegelt tests/test_ollama_server.py im Translator). */
class OllamaServerTest {
    @Test
    fun onlyOllamaStyleNamesUseTheChatInterface() {
        for (model in listOf("translategemma:12b", "hf.co/mradermacher/translategemma-4b-it-GGUF:Q4_K_S"))
            assertTrue(TranslateConfig(model = model).translateGemmaChat, model)
        for (model in listOf("google.translategemma-4b-it", "translategemma-4b-it.Q4_K_S.gguf", "qwen3:8b"))
            assertFalse(TranslateConfig(model = model).translateGemmaChat, model)
    }

    @Test
    fun messagesHoldTheSameInstructionAsTheRawPrompt() {
        val glossary = mapOf("Potion" to "Trank")
        val context = Context("Where are you?", "Wo bist du?")
        val raw = gemmaPrompt("Are you there?", "en", "de", glossary, context, pronouns = true, address = "du")
        val m = gemmaMessages("Are you there?", "en", "de", glossary, context, pronouns = true, address = "du")
        assertEquals(listOf("user", "assistant", "user"), m.map { it.role })
        assertEquals(
            "<start_of_turn>user\n${m[0].content}<end_of_turn>\n<start_of_turn>model\n${m[1].content}<end_of_turn>\n" +
                "<start_of_turn>user\n${m[2].content}<end_of_turn>\n<start_of_turn>model\n",
            raw,
        )
        assertFalse("<start_of_turn>" in m[2].content)
        assertTrue(m[2].content.endsWith("\n\n\nAre you there?"))
    }
}
