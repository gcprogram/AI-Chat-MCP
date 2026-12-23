package app.aichatmcp.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val BACKEND_SERVER = "server"
const val BACKEND_LOCAL = "local"
const val LANGUAGE_EN = "en"
const val LANGUAGE_DE = "de"

/** Konfiguration (gleiche JSON-Schlüssel wie config.json der Python-App). Defekte Daten führen zu Defaults. */
@Serializable
data class Config(
    /** Voller Basis-URL inkl. /v1 - dadurch passt auch jeder OpenAI-kompatible Online-Dienst. */
    @SerialName("base_url") val baseUrl: String = "http://127.0.0.1:1234/v1",
    @SerialName("api_key") val apiKey: String = "",
    /** Eigene Zertifizierungsstelle (PEM-Text, llm-ca.crt des llm-server) für einen Server mit selbst ausgestelltem Zertifikat; leer = Zertifikate des Systems. */
    @SerialName("ca_pem") val caPem: String = "",
    val model: String = "",
    val models: List<String> = emptyList(),
    val persona: String = "companion",
    @SerialName("user_name") val userName: String = "Nutzer",
    val temperature: Double = 0.7,
    @SerialName("max_reply_tokens") val maxReplyTokens: Int = 600,
    @SerialName("context_tokens") val contextTokens: Int = 8192,
    /** Gegen Wiederholungen bei kleinen Modellen; repeat_penalty 0 = nicht senden (Online-Dienste lehnen ihn ab). */
    @SerialName("top_p") val topP: Double = 0.9,
    @SerialName("frequency_penalty") val frequencyPenalty: Double = 0.3,
    @SerialName("presence_penalty") val presencePenalty: Double = 0.2,
    @SerialName("repeat_penalty") val repeatPenalty: Double = 1.1,
    @SerialName("confirm_tools") val confirmTools: Boolean = true,
    @SerialName("max_tool_calls") val maxToolCalls: Int = 3,
    @SerialName("tool_result_chars") val toolResultChars: Int = 2000,
    @SerialName("tool_timeout") val toolTimeout: Int = 60,
    /** "server" (LM Studio, OpenAI, ...) oder "local" (llama.cpp auf dem Gerät, nur Android). */
    val backend: String = BACKEND_SERVER,
    /** Lokales Modell: Pfad zu einer GGUF-Datei oder eine content://-URI (vom Dateiauswahldialog). */
    @SerialName("local_model") val localModel: String = "",
    @SerialName("local_model_name") val localModelName: String = "",
    /** Antwortet der Server nicht, rechnet das Modell auf dem Handy ([localModel]); siehe [ServerFallback]. Nur mit [BACKEND_SERVER]. */
    @SerialName("fallback_local") val fallbackLocal: Boolean = false,
    /** Rollenspiel mit Buchvorlage: nach so vielen Antworten kommt die Szene zum Ende und die nächste beginnt (0 = nur von Hand weiter). */
    @SerialName("roleplay_turns") val roleplayTurns: Int = 8,
    /** Buch-Rollenspiel als Solo-Abenteuer (Entscheidungen, Verwundungen, Beziehungen): zuletzt gewählt. */
    @SerialName("solo_adventure") val soloAdventure: Boolean = false,
    /** Solo-Abenteuer: nach so vielen Szenen vergeht eine Nacht (eine Verwundung heilt, die falschen Entscheidungen des Tages beginnen von vorn). */
    @SerialName("solo_scenes_per_day") val soloScenesPerDay: Int = Solo.DEFAULT_SCENES_PER_DAY,
    /** Solo-Abenteuer: Art der Entscheidungen ("classic", "strands", "mixed"). */
    @SerialName("solo_mode") val soloMode: String = "classic",
    /** Solo-Abenteuer: Text der Szenen ("retell" = der Spielleiter erzählt sie nach, "book" = der Originaltext wird ungekürzt angezeigt und vorgelesen). */
    @SerialName("solo_text") val soloText: String = "retell",
    /** Benachrichtigungen von WhatsApp und Telegram mitlesen (nur im Arbeitsspeicher), damit der Companion sie vorlesen kann. Zusätzlich braucht es den Benachrichtigungszugriff des Systems. */
    @SerialName("catch_messages") val catchMessages: Boolean = false,
    /** Nachdenken (Reasoning) von Qwen3-Modellen auf dem Gerät. Aus = schneller und weniger Gerede über die Regeln; Qwen3 "Instruct" denkt ohnehin nie. */
    @SerialName("local_thinking") val localThinking: Boolean = false,
    /** Vom Nutzer gewählter Modellordner (`content://`-Adresse des Ordners); leer = der app-eigene Ordner. */
    @SerialName("model_folder") val modelFolder: String = "",
    /** Für den eingebauten Server "files" freigegebene Ordner (`content://`-Adressen, nur Lesezugriff). */
    @SerialName("file_roots") val fileRoots: List<String> = emptyList(),
    @SerialName("local_threads") val localThreads: Int = 4,
    /** Bildmodell (beschreibt Bilder als Text): nur die Anzeigenamen, die Dateien liegen im privaten Speicher der App. */
    @SerialName("vision_model_name") val visionModelName: String = "",
    @SerialName("vision_proj_name") val visionProjName: String = "",
    /** Antworten des Companions vorlesen (Sprachausgabe des Geräts). */
    @SerialName("speak_replies") val speakReplies: Boolean = false,
    /** Nach der Spracheingabe die Nachricht sofort senden. */
    @SerialName("voice_auto_send") val voiceAutoSend: Boolean = false,
    /** Fehlt das Offline-Sprachpaket, die Online-Erkennung von Google benutzen (das Audio geht dann an Google). */
    @SerialName("speech_online") val speechOnline: Boolean = true,
    /** Schlüsselwörter aus mcp_servers.json (`keywords` je Alias) lösen Werkzeuge aus. Standard: aus. */
    @SerialName("keywords_enabled") val keywordsEnabled: Boolean = false,
    /** Beim Vorlesen mit Stimmen für wörtliche Rede: Reden, die die Regeln nicht zuordnen, vom Server (KI) zuordnen lassen. Standard: aus (Textausschnitte gehen an den Server). */
    @SerialName("dialogue_judge") val dialogueJudge: Boolean = false,
    /** Sprechgeschwindigkeit der Sprachausgabe (1.0 = normal; die deutschen Stimmen sprechen etwa 20 % langsamer als die englischen, deshalb ist 1.2 der Standard). */
    @SerialName("speech_rate") val speechRate: Double = 1.2,
    /**
     * Standardstimmen je Sprache und Rolle: Schlüssel "de/narrator", "de/female", "de/male" (Sprache = Sprach-Kürzel), Wert = Name der Stimme (Systemstimme oder
     * "piper:<Ordner>"). Sie gelten überall: Erzähler beim Vorlesen und Spielen (bei einer Hauptfigur nach ihrem Geschlecht), Companions ohne eigene Stimme (nach
     * Geschlecht) und die wörtliche Rede. Leer = Standardstimme der Sprache.
     */
    @SerialName("default_voices") val defaultVoices: Map<String, String> = emptyMap(),
    /** Beim Vorlesen von Büchern wechselt die Stimme bei wörtlicher Rede (Stimmen für Männer und Frauen aus [defaultVoices]; nur mit einer Piper-Stimme als Erzähler). */
    @SerialName("dialogue_voices") val dialogueVoices: Boolean = true,
    /** Piper: Stärke der Zufallsschwankung der Stimme (0.667 = Vorgabe der Stimme; höher = lebendiger, aber unruhiger). */
    @SerialName("piper_noise") val piperNoise: Double = 0.667,
    /** Piper: Schwankung der Sprechrhythmik/Betonung (0.8 = Vorgabe; höher = abwechslungsreicher, bei zu viel Stolpern). */
    @SerialName("piper_noise_w") val piperNoiseW: Double = 0.8,
    /** Spracheingabe: "google" (Erkennung des Systems) oder "whisper" (eigenes Modell auf dem Gerät, komplett offline). */
    @SerialName("speech_engine") val speechEngine: String = "google",
    /** Ordnername des gewählten Whisper-Modells; leer = das erste installierte. */
    @SerialName("whisper_model") val whisperModel: String = "",
    /**
     * Sprache, in der Whisper schreibt: leer = Antwortsprache des Companions (Whisper übersetzt dann, was in einer anderen Sprache gesprochen wird,
     * z. B. Deutsch zu einem englischen Companion), "auto" = die gesprochene Sprache erkennen und so schreiben, sonst ein Code ("de", "en", …).
     */
    @SerialName("whisper_language") val whisperLanguage: String = "",
    /** Companion-ID -> Datum (ISO) des zuletzt gezeigten Tagesupdates; es gibt nur einen Eintrag (einmal pro Tag für alle Companions). */
    @SerialName("briefing_days") val briefingDays: Map<String, String> = emptyMap(),
    /** Tägliche Push-Nachricht (Kurzübersicht der Todos) zur Uhrzeit [dailyReminderTime] ("HH:mm"). */
    @SerialName("daily_reminder") val dailyReminder: Boolean = false,
    @SerialName("daily_reminder_time") val dailyReminderTime: String = Reminder.DEFAULT_TIME,
    /** Sprache der Oberfläche: "en" (Standard) oder "de". Die Antwortsprache legt der Companion fest, nicht diese Einstellung. */
    @SerialName("ui_language") val uiLanguage: String = LANGUAGE_EN,
    /** Die Einführung beim Erststart wurde durchlaufen (oder übersprungen); bestehende Installationen gelten als eingeführt. */
    @SerialName("onboarding_done") val onboardingDone: Boolean = false,
    /** Gewählter Anbieter für das Chat-Modell im Netz (siehe [Providers]); leer = aus der Server-Adresse erkannt. */
    val provider: String = "",
    /** Im Chatfenster das Bild des Companions als Hintergrund zeigen (abgedunkelt, damit der Text lesbar bleibt). */
    @SerialName("chat_background") val chatBackground: Boolean = true,
    /** Antwortvorschläge über der Eingabe: [SUGGEST_OFF], [SUGGEST_BUTTON] (Glühbirne) oder [SUGGEST_AUTO] (still nach jeder Antwort, nur mit Server). */
    @SerialName("suggest_replies") val suggestReplies: String = SUGGEST_AUTO,
    /** Die Eingabetaste der Tastatur sendet (statt einer neuen Zeile). */
    @SerialName("enter_sends") val enterSends: Boolean = false,
    /** Die Tastatur im Chat bitten, nichts zu lernen (Inkognito, IME_FLAG_NO_PERSONALIZED_LEARNING). */
    @SerialName("private_keyboard") val privateKeyboard: Boolean = false,
) {
    fun sanitize(): Config = copy(
        suggestReplies = suggestReplies.takeIf { it == SUGGEST_OFF || it == SUGGEST_BUTTON } ?: SUGGEST_AUTO,
        baseUrl = Providers.normalizeUrl(baseUrl).ifEmpty { "http://127.0.0.1:1234/v1" },
        caPem = caPem.trim(),
        userName = userName.trim().ifEmpty { "Nutzer" },
        temperature = temperature.coerceIn(0.0, 2.0),
        speechRate = speechRate.coerceIn(0.5, 2.5),
        piperNoise = piperNoise.coerceIn(0.0, 1.5),
        piperNoiseW = piperNoiseW.coerceIn(0.0, 1.5),
        dailyReminderTime = Reminder.parseTime(dailyReminderTime)?.let { Reminder.format(it) } ?: Reminder.DEFAULT_TIME,
        maxReplyTokens = maxReplyTokens.coerceIn(16, 8192),
        contextTokens = contextTokens.coerceIn(1024, 1_000_000),
        topP = topP.coerceIn(0.05, 1.0),
        frequencyPenalty = frequencyPenalty.coerceIn(-2.0, 2.0),
        presencePenalty = presencePenalty.coerceIn(-2.0, 2.0),
        repeatPenalty = repeatPenalty.coerceIn(0.0, 2.0),
        maxToolCalls = maxToolCalls.coerceIn(0, 10),
        toolResultChars = toolResultChars.coerceIn(200, 20000),
        toolTimeout = toolTimeout.coerceIn(5, 600),
        backend = if (backend == BACKEND_LOCAL) BACKEND_LOCAL else BACKEND_SERVER,
        uiLanguage = if (uiLanguage == LANGUAGE_DE) LANGUAGE_DE else LANGUAGE_EN,
        localThreads = localThreads.coerceIn(1, 16),
    )

    /**
     * Die Standardstimme für [languageTag] und [gender] (null = Erzähler): erst die Stimme der Rolle, bei Frau/Mann ohne eigene Wahl die des Erzählers;
     * leer = Standardstimme der Sprache.
     */
    fun defaultVoice(languageTag: String?, gender: Gender?): String {
        val lang = languageTag?.substringBefore('-')?.lowercase().orEmpty()
        val narrator = defaultVoices["$lang/narrator"].orEmpty()
        return when (gender) {
            Gender.FEMALE -> defaultVoices["$lang/female"].orEmpty().ifEmpty { narrator }
            Gender.MALE -> defaultVoices["$lang/male"].orEmpty().ifEmpty { narrator }
            null -> narrator
        }
    }

    /** Eine Standardstimme setzen (leer = löschen). [role]: "narrator", "female" oder "male". */
    fun withDefaultVoice(languageTag: String?, role: String, voice: String): Config {
        val key = languageTag?.substringBefore('-')?.lowercase().orEmpty() + "/" + role
        return copy(defaultVoices = if (voice.isEmpty()) defaultVoices - key else defaultVoices + (key to voice))
    }

    /** Zusätzliche Sampling-Parameter für die Anfrage; neutrale Werte werden weggelassen. */
    fun samplingParams(): Map<String, Double> = buildMap {
        if (topP < 1.0) put("top_p", topP)
        if (frequencyPenalty != 0.0) put("frequency_penalty", frequencyPenalty)
        if (presencePenalty != 0.0) put("presence_penalty", presencePenalty)
        if (repeatPenalty != 0.0 && repeatPenalty != 1.0) put("repeat_penalty", repeatPenalty)
    }

    fun toJson(): String = AppJson.encodeToString(serializer(), sanitize())

    companion object {
        fun fromJson(text: String?): Config {
            if (text.isNullOrBlank()) return Config()
            return try {
                val config = AppJson.decodeFromString(serializer(), text).sanitize()
                // Eine Konfiguration aus einer Version ohne Einführung gehört einer bestehenden Installation: nicht noch einmal einführen
                val hasFlag = (AppJson.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject)?.containsKey("onboarding_done") == true
                if (hasFlag) config else config.copy(onboardingDone = true)
            } catch (_: Exception) {
                Config()
            }
        }
    }
}
