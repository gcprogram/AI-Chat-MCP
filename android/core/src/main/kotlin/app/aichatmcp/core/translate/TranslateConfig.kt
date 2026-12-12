package app.aichatmcp.core.translate

const val MIN_CHUNK_CHARS = 500
const val MAX_CHUNK_CHARS = 20000
const val DEFAULT_CHUNK_CHARS = 3500

/** {source}/{target} werden beim Senden ersetzt. Wird nur für Nicht-TranslateGemma-Modelle benutzt. */
const val DEFAULT_PROMPT = "Translate the following text from {source} to {target}. " +
    "Output only the translation, without comments. Preserve Markdown formatting."

/**
 * Einstellungen einer Übersetzung. [model] ist der Modellname (Server) oder der Dateiname des Modells auf dem Gerät;
 * daran erkennt die Pipeline TranslateGemma.
 */
data class TranslateConfig(
    val model: String = "",
    val langSource: String = "en",
    val langTarget: String = "de",
    val translationPrompt: String = DEFAULT_PROMPT,
    val maxChunkChars: Int = DEFAULT_CHUNK_CHARS,
    val useContext: Boolean = true,
    /** Englisch → Deutsch: „she“ nie als „er“ (Hinweis im Prompt, sonst Ersetzung). */
    val checkPronouns: Boolean = true,
    /** Anrede im Deutschen: „auto“ (Modell entscheidet), „du“ oder „sie“ (Address.kt). */
    val address: String = ADDRESS_AUTO,
    /** Originalsprache aus dem Dokument erkennen statt der gewählten zu vertrauen. */
    val detectLanguage: Boolean = true,
) {
    val isTranslateGemma: Boolean get() = "translategemma" in model.lowercase()

    /**
     * TranslateGemma über die Chat-Schnittstelle statt mit dem Roh-Prompt: Ollama (Namen mit Tag wie `translategemma:12b` oder `hf.co/...`, auch
     * hinter dem llm-server) wendet das Template selbst an; LM Studio (`google.translategemma-4b-it`) und Dateinamen auf dem Gerät nicht.
     */
    val translateGemmaChat: Boolean get() {
        val m = model.lowercase()
        return isTranslateGemma && (":" in m || m.startsWith("hf.co/"))
    }

    fun sanitized(): TranslateConfig = copy(
        langSource = Languages.normalizeCode(langSource).ifEmpty { "en" },
        langTarget = Languages.normalizeCode(langTarget).ifEmpty { "de" },
        maxChunkChars = maxChunkChars.coerceIn(MIN_CHUNK_CHARS, MAX_CHUNK_CHARS),
        translationPrompt = translationPrompt.ifBlank { DEFAULT_PROMPT },
        address = normalizeAddress(address),
    )
}
