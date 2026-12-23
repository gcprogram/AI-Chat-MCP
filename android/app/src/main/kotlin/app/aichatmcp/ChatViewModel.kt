package app.aichatmcp

import android.app.Application
import android.content.Intent
import android.net.Uri
import app.aichatmcp.audiobook.AudiobookExport
import app.aichatmcp.core.AudioChapter
import app.aichatmcp.core.AudiobookChapters
import app.aichatmcp.core.AudiobookJob
import app.aichatmcp.core.AudiobookNames
import app.aichatmcp.core.AudiobookVoices
import app.aichatmcp.core.BookMeta
import app.aichatmcp.core.estimatedAudioSeconds
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import java.io.File
import java.util.Locale
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.aichatmcp.core.AppJson
import app.aichatmcp.core.OwnCa
import okhttp3.OkHttpClient
import app.aichatmcp.core.COMPANION_EXTENSION
import app.aichatmcp.core.companionId
import app.aichatmcp.core.isCompanionFile
import app.aichatmcp.core.CharacterCard
import app.aichatmcp.core.CardException
import app.aichatmcp.core.CardRead
import app.aichatmcp.core.CARD_FILE_EXTENSION
import app.aichatmcp.core.PICTURE_ONLY_SUFFIX
import app.aichatmcp.core.exportBaseName
import app.aichatmcp.core.RandomWishes
import app.aichatmcp.core.RandomCharacter
import app.aichatmcp.core.CardExtras
import app.aichatmcp.core.Nudge
import app.aichatmcp.nudge.Nudges
import app.aichatmcp.core.CardSources
import app.aichatmcp.core.ChatClient
import app.aichatmcp.core.ChatEngine
import app.aichatmcp.core.ChatEvent
import app.aichatmcp.core.ChatFileException
import app.aichatmcp.core.ChatLog
import app.aichatmcp.core.BACKEND_LOCAL
import app.aichatmcp.core.BACKEND_SERVER
import app.aichatmcp.core.CancelToken
import app.aichatmcp.core.DocKind
import app.aichatmcp.core.DocText
import app.aichatmcp.core.KeywordHit
import app.aichatmcp.core.KeywordImport
import app.aichatmcp.core.KeywordRules
import app.aichatmcp.core.KeywordThrottle
import app.aichatmcp.core.LanguageDetect
import app.aichatmcp.core.RESULT_BOTH
import app.aichatmcp.core.RESULT_SHOW
import app.aichatmcp.core.ReadItem
import app.aichatmcp.core.ReadMark
import app.aichatmcp.core.ReadMarks
import app.aichatmcp.core.ReadPlan
import app.aichatmcp.core.Reader
import app.aichatmcp.core.ReaderEvents
import app.aichatmcp.core.ReaderState
import app.aichatmcp.core.ToolOutcome
import app.aichatmcp.core.normalizeName
import app.aichatmcp.core.splitSegments
import app.aichatmcp.core.DocumentException
import app.aichatmcp.core.Documents
import app.aichatmcp.core.ChatSession
import app.aichatmcp.core.Config
import app.aichatmcp.core.Providers
import app.aichatmcp.core.isLocalServer
import app.aichatmcp.core.warmUpMessages
import app.aichatmcp.core.CompanionImport
import app.aichatmcp.calendar.DeviceCalendar
import app.aichatmcp.clock.DeviceClock
import app.aichatmcp.core.DailyUpdate
import app.aichatmcp.core.DefaultServerFactory
import app.aichatmcp.core.Message
import app.aichatmcp.core.NoticeKind
import app.aichatmcp.core.Persona
import app.aichatmcp.core.SpeakerJudge
import app.aichatmcp.core.PiperNames
import app.aichatmcp.core.PiperPick
import app.aichatmcp.core.PiperStore
import app.aichatmcp.core.PiperVoice
import app.aichatmcp.core.ENGINE_WHISPER
import app.aichatmcp.core.WhisperModel
import app.aichatmcp.core.WhisperNames
import app.aichatmcp.core.ServerImport
import app.aichatmcp.core.Speech
import app.aichatmcp.core.TOOL_ERROR
import app.aichatmcp.core.TOOL_RESULT
import app.aichatmcp.core.TOOL_SHOWN
import app.aichatmcp.core.ToolCall
import app.aichatmcp.core.ToolRegistry
import app.aichatmcp.core.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import app.aichatmcp.local.LocalLlm
import app.aichatmcp.local.VisionLlm
import app.aichatmcp.local.ModelFallback
import app.aichatmcp.local.effectiveConfig
import app.aichatmcp.speech.DescribedPictures
import app.aichatmcp.speech.ReaderFocus
import app.aichatmcp.reminder.DailyReminder
import app.aichatmcp.work.GenerationService
import app.aichatmcp.report.ReportAction
import app.aichatmcp.messages.MessageHub
import app.aichatmcp.core.BookCast
import app.aichatmcp.core.BookFileNames
import app.aichatmcp.core.Gender
import app.aichatmcp.core.GenderGuess
import app.aichatmcp.core.Genders
import app.aichatmcp.core.SaveGame
import app.aichatmcp.core.SavedDecision
import app.aichatmcp.core.SavedRun
import app.aichatmcp.core.SavedSetup
import app.aichatmcp.core.SavedSolo
import app.aichatmcp.core.BookScenes
import app.aichatmcp.core.Consequence
import app.aichatmcp.core.Decision
import app.aichatmcp.core.DecisionKind
import app.aichatmcp.core.DecisionMode
import app.aichatmcp.core.Gamebook
import app.aichatmcp.core.Scene
import app.aichatmcp.core.Gamebooks
import app.aichatmcp.core.SummaryException
import app.aichatmcp.core.BookPart
import kotlinx.coroutines.sync.withLock
import app.aichatmcp.core.Summaries
import app.aichatmcp.core.SummaryData
import app.aichatmcp.core.BookEnd
import app.aichatmcp.core.BookPicture
import app.aichatmcp.core.RoleplayPrompt
import app.aichatmcp.core.SummaryLevel
import app.aichatmcp.core.WireMessage
import app.aichatmcp.core.Solo
import app.aichatmcp.core.SoloEnd
import app.aichatmcp.core.SoloState
import app.aichatmcp.core.RoleplaySetup
import app.aichatmcp.core.StreamEvent
import app.aichatmcp.core.ThinkSplitter
import app.aichatmcp.core.ReplySuggestions
import app.aichatmcp.core.SUGGEST_AUTO
import app.aichatmcp.core.SUGGEST_OFF
import app.aichatmcp.core.ReportText
import app.aichatmcp.core.DirStore
import app.aichatmcp.core.StoredFile
import app.aichatmcp.ui.tNow
import app.aichatmcp.speech.SpeechInput
import app.aichatmcp.speech.WhisperInput
import app.aichatmcp.speech.SpeechReaderOutput
import app.aichatmcp.speech.SpeechPacks
import app.aichatmcp.speech.SpeechOutput
import kotlinx.serialization.json.JsonObject

/** Eine Sprache der Offline-Spracherkennung: state = installed | available | downloading | unsupported. */
data class PackRow(val tag: String, val name: String, val state: String, val progress: Int = 0)

/** Beim Mitlesen einer Übersetzung: langsamstes Tempo (Faktor auf die Sprechgeschwindigkeit) und Vorrat (Elemente zu ca. 25 s), ab dem der Vorleser wieder schneller wird. */
private const val MIN_LIVE_FACTOR = 0.6
private const val LIVE_AHEAD_ITEMS = 12

private val PACK_LANGUAGES = listOf(
    "de-DE" to "Deutsch", "en-US" to "English (US)", "en-GB" to "English (UK)", "ja-JP" to "Japanisch (日本語)",
    "fr-FR" to "Französisch", "es-ES" to "Spanisch", "it-IT" to "Italienisch",
)

private val VOICE_SAMPLES = mapOf(
    "de-DE" to "Hallo, so klingt meine Stimme.",
    "en-US" to "Hello, this is how my voice sounds.",
    "en-GB" to "Hello, this is how my voice sounds.",
    "ja-JP" to "こんにちは、これが私の声です。",
    "fr-FR" to "Bonjour, voici ma voix.",
    "es-ES" to "Hola, así suena mi voz.",
    "it-IT" to "Ciao, ecco come suona la mia voce.",
)

/** Ein hochgeladenes Dokument, zu dem die App fragt, was damit geschehen soll. [tokens] grob geschätzt, [budget] = Platz im Kontext. */
data class PendingDoc(
    val name: String, val kind: DocKind, val text: String, val tokens: Int, val budget: Int, val image: Boolean = false,
    /** Woher die Datei kam (für die Vorlese-Marke; leer bei Bildbeschreibungen) und das eingelesene Dokument mit Seiten und Bildern. */
    val uri: String = "", val doc: DocText? = null,
)

/** Ein gewähltes Bild (verkleinert, als JPEG), das noch nicht beschrieben ist. */
class PendingImage(val name: String, val jpeg: ByteArray)

private sealed interface Loaded
private class LoadedDoc(val doc: app.aichatmcp.core.DocText) : Loaded
private class LoadedImage(val name: String, val jpeg: ByteArray) : Loaded

internal const val IMAGE_PROMPT = "Describe this image in 5 to 7 sentences. Start with the main subject, then the setting and background, then colors, lighting and notable details, and end with the overall impression. Describe only what is clearly visible. Do not invent people, objects or text; if something is not in the image, leave it out. Quote text only if you can actually read it. Write plain sentences only: no lists, no bullet points, no markdown, no headings."

enum class UiKind { USER, ASSISTANT, RESULT, RESULT_ERROR, SHOWN, INFO, ERROR, TOOL }

/** [typed] != 0: die Begrüßung, die beim Öffnen des Companions langsam getippt wird (die Zahl erkennt, ob sie schon getippt wurde). */
data class UiMessage(val kind: UiKind, val text: String, val typed: Int = 0)

/** Was zu einem Buch an Spielbuch-Vorbereitung schon da ist: Zahl der Szenen, noch nötige Anfragen, gefundene Handlungsstränge (nur wenn fertig). */
data class GamebookState(val scenes: Int, val requests: Int, val threads: List<String>, val book: Gamebook? = null) {
    val ready: Boolean get() = scenes > 0 && requests == 0
}

/** Ein laufendes Buch-Rollenspiel: Szene, Zahl der Antworten in dieser Szene und der Companion, zu dem man danach zurückkehrt. */
data class RoleplayRun(
    val setup: RoleplaySetup, val sceneIndex: Int, val turns: Int, val returnTo: String, val closing: Boolean = false,
    /** Solo-Abenteuer: Spielstand, die gerade angebotenen Entscheidungen, ob sie gerade abgefragt werden, und die Folge der letzten Entscheidung (gilt für eine Antwort). */
    val solo: SoloState = SoloState(), val decisions: List<Decision> = emptyList(), val asking: Boolean = false, val outcome: String = "",
    /** Solo-Abenteuer: Nummern der Szenen, die schon gespielt wurden oder gerade laufen (bei Strängen nicht in der Reihenfolge des Buches). */
    val played: Set<Int> = setOf(0),
    /** Reihenfolge, in der die angebotenen Entscheidungen angezeigt werden (gemischt, damit die der Handlung nicht immer oben steht). */
    val order: List<Int> = emptyList(),
    /** Die zuletzt gewählte Entscheidungsrunde bleibt sichtbar, die gewählte ([chosen]) ist markiert, bis die nächsten Möglichkeiten kommen. */
    val answered: List<Decision> = emptyList(), val chosen: Int = -1,
) {
    /** Wie viele Szenen der Geschichte schon gespielt sind (mit der laufenden) und wie viele es sind, ohne Vorspann. */
    val sceneNumber: Int get() = played.count { it !in setup.skip }
    val sceneTotal: Int get() = setup.scenes.size - setup.skip.size
}

class PendingConfirm(val call: ToolCall, val spec: ToolSpec?, val persona: String, private val answer: CompletableDeferred<Boolean>, val preview: String? = null) {
    fun answer(ok: Boolean) {
        answer.complete(ok)
    }
}

data class ToolsState(
    val available: List<String> = emptyList(), val errors: List<String> = emptyList(), val loading: Boolean = true,
    val selectable: List<String> = emptyList(), // available plus configured aliases whose server is not running
    val buttons: Map<String, List<String>> = emptyMap(), // button set alias -> its buttons
)

/** Mitgelieferte Dateien mit dem Kopfbild der Bildschirme "Buch schreiben", "Buch vorlesen" und "Buch spielen" (Persona-Format, aber keine Companions). */
const val HERO_WRITE = "hero_write.json"
const val HERO_READ = "hero_read.json"
const val HERO_PLAY = "hero_play.json"

private const val RESULT_PREVIEW_CHARS = 160

/** So viele Vorschaubilder der Chub-Suche bleiben im Zwischenspeicher. */
private const val MAX_CHUB_PICTURES = 200

/** So viele unklare Reden fragt der KI-Rückfall höchstens je Dokument ab (jede Frage kostet Zeit am Server). */
private const val MAX_JUDGED_SPEECHES = 400
private const val LONG_MESSAGE_CHARS = 900
private const val NL = "\n"

/** Ab so vielen neu berechneten Prompt-Tokens zählt eine Messung als "Modell bereit" (Laden samt Prompt), nicht als normale Antwort. */
private const val READY_MIN_TOKENS = 200

/** Kürzere Ladezeiten (z. B. mit gesichertem Cache) brauchen keinen Hinweis. */
private const val NOTICE_MIN_MS = 5_000L

class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val storage = openStorage(app) { name ->
        runCatching { app.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() } }.getOrNull()
    }
    private val folders = AppFolders(app)

    /** Die Modelldateien im Modellordner (liest der [ModelManager] im Hintergrund). */
    val modelFiles: List<StoredFile> get() = downloads.localModels

    /** Wo die Modelle liegen (Anzeige) und ob der Nutzer dafür einen eigenen Ordner gewählt hat. */
    var modelFolderLabel by mutableStateOf("")
        private set
    var modelFolderChosen by mutableStateOf(false)
        private set

    var config by mutableStateOf(Config())
        private set
    var personaIds by mutableStateOf<List<String>>(emptyList())
        private set

    /** Anzeigename je Companion-Kennung (die Kennung ist der Dateiname in Kleinbuchstaben mit "_"; angezeigt wird der Name aus der Datei). */
    var personaNames by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    private fun refreshPersonas() {
        personaIds = storage.personas.list()
        personaNames = personaIds.associateWith { id -> runCatching { storage.personas.load(id).name }.getOrDefault("").ifBlank { id } }
    }

    /** Der Name zur Kennung eines Companions (sonst die Kennung). */
    fun personaLabel(id: String): String = personaNames[id] ?: id

    /** Alle Companions mit Namen, Beschreibung, Regeln und Bild für die Übersicht (liest alle Dateien: nicht im Hauptthread aufrufen). */
    fun allPersonas(): List<Persona> = storage.personas.list().map { storage.personas.load(it) }.sortedBy { it.name.lowercase() }

    var persona by mutableStateOf(Persona())
        private set
    val messages = mutableStateListOf<UiMessage>()
    var live by mutableStateOf<ChatEvent.Live?>(null)
        private set
    var streaming by mutableStateOf(false)
        private set
    var status by mutableStateOf("Bereit")
        private set
    var contextLabel by mutableStateOf("")
        private set
    var input by mutableStateOf("")
        private set
    /** Antwortvorschläge zur letzten Antwort (Glühbirne); leer = keine. */
    var suggestions by mutableStateOf<List<String>>(emptyList())
        private set
    var suggesting by mutableStateOf(false)
        private set
    /** Die Vorschläge stehen über der Eingabe. */
    var showSuggestions by mutableStateOf(false)
        private set
    private var suggestJob: Job? = null
    private var suggestToken: CancelToken? = null
    var pendingConfirm by mutableStateOf<PendingConfirm?>(null)
        private set
    var tools by mutableStateOf(ToolsState())
        private set

    /** Gerätekalender für cal_add/cal_list und das Tagesupdate. */
    private val deviceCalendar = DeviceCalendar(getApplication<Application>())

    /** Uhr-App des Geräts für alarm_set/timer_set. */
    private val deviceClock = DeviceClock(getApplication<Application>())

    /** Darf die App den Kalender lesen und schreiben? (Einstellungen zeigen den Stand und fordern die Berechtigung an.) */
    var calendarAllowed by mutableStateOf(deviceCalendar.hasRead() && deviceCalendar.hasWrite())
        private set

    fun refreshCalendarPermission() {
        calendarAllowed = deviceCalendar.hasRead() && deviceCalendar.hasWrite()
    }
    var listening by mutableStateOf(false)
        private set
    /** Whisper erkennt gerade (Aufnahme ist zu Ende): der Mikrofon-Knopf ist solange gesperrt. */
    var recognizing by mutableStateOf(false)
        private set
    var packRows by mutableStateOf<List<PackRow>>(emptyList())
        private set
    var packNote by mutableStateOf("")
        private set
    var pendingDoc by mutableStateOf<PendingDoc?>(null)
        private set
    var docBusy by mutableStateOf(false)
        private set
    var pendingImage by mutableStateOf<PendingImage?>(null)
        private set
    var imageBusy by mutableStateOf(false)
        private set
    var visionBusy by mutableStateOf(false)
        private set
    var visionNote by mutableStateOf("")
        private set
    var voiceRows by mutableStateOf<List<PackRow>>(emptyList())
        private set
    var voiceNote by mutableStateOf("")
        private set
    var piperVoices by mutableStateOf<List<PiperVoice>>(emptyList())
        private set
    var piperNote by mutableStateOf("")
        private set
    var piperBusy by mutableStateOf(false)
        private set
    var whisperModels by mutableStateOf<List<WhisperModel>>(emptyList())
        private set
    var whisperNote by mutableStateOf("")
        private set
    var whisperBusy by mutableStateOf(false)
        private set
    var mcpText by mutableStateOf("")

    /** Vorschau eines Schlüsselwort-Imports (CSV/Excel), wartet auf "Übernehmen". */
    class KeywordImportPreview(val fileName: String, val result: KeywordImport.Result)

    var keywordImport by mutableStateOf<KeywordImportPreview?>(null)
    var keywordImportError by mutableStateOf("")
        private set
    var secretNames by mutableStateOf<List<String>>(emptyList())
        private set
    var certNames by mutableStateOf<List<String>>(emptyList())
        private set

    /** Wird bei jedem Bildimport erhöht, damit angezeigte Avatare neu geladen werden. */
    var avatarVersion by mutableStateOf(0)
        private set
    private val localLlm = LocalLlm.shared(app)
    private val fallback = ModelFallback.shared(app)

    /** Der Server fehlt und das Modell auf dem Handy vertritt ihn: Grund für die Hinweiszeile, sonst null. */
    val fallbackReason: String? get() = fallback.reason?.takeIf { app.aichatmcp.core.ServerFallback.available(config) }
    private val vision = VisionLlm(app)
    val visionAvailable: Boolean get() = visionVersion >= 0 && vision.available
    private var visionVersion by mutableStateOf(0) // ändert sich beim Import/Entfernen, damit die Oberfläche neu liest
    private val speechIn = SpeechInput(app)
    private val whisperIn = WhisperInput(storage.whisper) { config.localThreads }
    private var listeningWithWhisper = false
    private val speechOut = SpeechOutput(app)
    private val packs = SpeechPacks(app)

    /** Download-Manager für Modelle aus dem Katalog und von Hugging Face. */
    private val installedCallback: (app.aichatmcp.core.CatalogEntry?, String?) -> Unit = { entry, fileName -> modelInstalled(entry, fileName) }
    val downloads = ModelManager.shared(app).also { it.onInstalled = installedCallback }
    private var registry = ToolRegistry()
    private val session: ChatSession
    private val engine: ChatEngine
    private var turn: Job? = null


    // --- Anzeige ------------------------------------------------------------------------------------------

    private fun toUi(m: Message): UiMessage = when {
        m.kind == TOOL_SHOWN -> UiMessage(UiKind.SHOWN, m.content)
        m.kind == TOOL_RESULT || m.kind == TOOL_ERROR -> {
            val preview = m.content.split(Regex("\\s+")).joinToString(" ").let {
                if (it.length > RESULT_PREVIEW_CHARS) it.take(RESULT_PREVIEW_CHARS).trimEnd() + "…" else it
            }
            val label = if (m.kind == TOOL_RESULT) "Ergebnis" else "Fehler"
            UiMessage(if (m.kind == TOOL_RESULT) UiKind.RESULT else UiKind.RESULT_ERROR, "« $label von ${m.tool.ifEmpty { "Werkzeug" }}: $preview")
        }
        m.role == "user" -> UiMessage(UiKind.USER, shortened(m.content))
        else -> UiMessage(UiKind.ASSISTANT, m.content)
    }

    /** Lange Nutzernachrichten (z. B. ein eingefügtes Dokument) erscheinen gekürzt; das Modell bekommt den vollen Text. */
    private fun shortened(text: String): String =
        if (text.length <= LONG_MESSAGE_CHARS) text
        else text.take(300).trimEnd() + "\n[… ${text.length - 500} Zeichen ausgeblendet …]\n" + text.takeLast(200).trimStart()

    private var greetingSeq = 0

    /** Die nächste Nachricht ist eine gewählte Entscheidung (nicht frei getippt): [send] lässt dann die Karte mit der markierten Wahl stehen. */
    private var decisionSend = false

    /** Zeichnet Begrüßung und Verlauf neu (Companion-Wechsel, neuer Chat, geladener Chat). */
    private fun renderHistory() {
        clearSuggestions()
        dismissDoc()
        messages.clear()
        live = null
        if (persona.greeting.isNotEmpty()) messages += UiMessage(UiKind.ASSISTANT, persona.fill(persona.greeting, config.userName), typed = ++greetingSeq)
        session.history.forEach { messages += toUi(it) }
        updateContext()
    }

    private fun updateContext() {
        var text = "Kontext ≈ ${session.estimatedTokens()}/${session.config.contextTokens} Tokens"
        if (session.dropped > 0) text += " · ${session.dropped} ältere ausgeblendet"
        contextLabel = text
    }

    // --- Chat ---------------------------------------------------------------------------------------------

    private suspend fun askUser(call: ToolCall, spec: ToolSpec?): Boolean {
        val answer = CompletableDeferred<Boolean>()
        val preview = withContext(Dispatchers.Default) { registry.preview(call) } // z. B. der Termin mit aufgelöstem Datum und Wochentag
        pendingConfirm = PendingConfirm(call, spec, persona.name, answer, preview)
        try {
            return answer.await()
        } finally {
            pendingConfirm = null
        }
    }

    /** Eingabe aus dem Textfeld: Wer selbst tippt, braucht keine Vorschläge mehr; eine laufende Erzeugung wird abgebrochen. */
    fun updateInput(text: String) {
        if (text != input) cancelSuggestionWork()
        input = text
    }

    // --- Antwortvorschläge ---------------------------------------------------------------------------------

    /** Glühbirne: Vorschläge zeigen oder ausblenden; gibt es noch keine, werden sie jetzt erzeugt (auch mit dem Modell auf dem Handy). */
    fun toggleSuggestions() {
        if (showSuggestions) {
            showSuggestions = false
            return
        }
        showSuggestions = true
        if (suggestions.isEmpty() && !suggesting) requestSuggestions()
    }

    /** Ein Vorschlag kommt ins Eingabefeld (dort noch änderbar), gesendet wird wie sonst. */
    fun useSuggestion(text: String) {
        input = text
        showSuggestions = false
    }

    private fun clearSuggestions() {
        cancelSuggestionWork()
        suggestions = emptyList()
        showSuggestions = false
    }

    private fun cancelSuggestionWork() {
        if (!suggesting) return
        suggestToken?.stop()
        suggestToken?.cancel()
        suggestJob?.cancel()
        suggesting = false
        if (suggestions.isEmpty()) showSuggestions = false
    }

    /** Nach einer Antwort: im Modus "automatisch" still erzeugen, aber nur mit einem Server (das Modell auf dem Handy bremste sonst die nächste Anfrage). */
    private fun suggestAfterReply() {
        if (config.suggestReplies != SUGGEST_AUTO || config.backend == BACKEND_LOCAL || session.config.backend == BACKEND_LOCAL || userStopped) return
        if (roleplay?.setup?.solo == true) return // im Solo-Abenteuer gibt es eigene Entscheidungen
        if (session.history.lastOrNull()?.role != "assistant") return
        requestSuggestions()
    }

    private fun requestSuggestions() {
        if (config.suggestReplies == SUGGEST_OFF || streaming || suggesting) return
        val cfg = effectiveConfig(config)
        if (cfg.backend == BACKEND_LOCAL && cfg.localModel.isEmpty()) return
        if (cfg.backend != BACKEND_LOCAL && cfg.model.isEmpty()) return
        val history = buildList {
            if (persona.greeting.isNotEmpty()) add(Message("assistant", persona.fill(persona.greeting, config.userName)))
            addAll(session.history)
        }
        if (history.none { it.role == "assistant" }) return
        val prompt = ReplySuggestions.prompt(history, persona.name, persona.description, config.userName, persona.language)
        val token = CancelToken()
        suggestToken = token
        suggesting = true
        suggestJob = viewModelScope.launch {
            try {
                val raw = withContext(Dispatchers.IO) {
                    runCatching {
                        val backend = fallback.state.backend(cfg, fallback::plain)
                        val splitter = ThinkSplitter()
                        val out = StringBuilder()
                        backend.streamChat(cfg.model, prompt, 0.8, ReplySuggestions.MAX_TOKENS, emptyList(), token, emptyMap()).collect { event ->
                            if (event is StreamEvent.Content) splitter.feed(event.text).filter { !it.reasoning }.forEach { out.append(it.text) }
                        }
                        out.toString()
                    }.getOrNull()
                }
                if (token.cancelled || token.stopped || suggestToken !== token) return@launch
                val parsed = ReplySuggestions.parse(raw.orEmpty(), persona.name)
                suggestions = parsed
                if (parsed.isEmpty() && showSuggestions) {
                    showSuggestions = false
                    status = tNow("No suggestions came back.", "Es kamen keine Vorschläge.")
                }
            } finally {
                if (suggestToken === token) {
                    suggesting = false
                    suggestToken = null
                }
            }
        }
    }

    fun send() {
        val text = input.trim()
        if (streaming || text.isEmpty()) return
        clearSuggestions()
        // Schlüsselwörter in der Eingabe lösen das Werkzeug direkt aus; das Modell wird dann nicht gefragt (Entlastung, deterministisch)
        if (config.keywordsEnabled && !keywordRules().isEmpty && keywordRules().match(text).isNotEmpty()) {
            input = ""
            messages += UiMessage(UiKind.USER, shortened(text))
            triggerKeywords(text, "Eingabe", throttled = false)
            return
        }
        readerPause()
        if (config.backend == BACKEND_LOCAL && config.localModel.isEmpty()) {
            status = "Bitte zuerst in den Einstellungen eine Modelldatei wählen."
            return
        }
        if (config.backend != BACKEND_LOCAL && config.model.isEmpty()) {
            status = "Bitte zuerst in den Einstellungen ein Modell wählen."
            return
        }
        speechOut.stop()
        userStopped = false
        // wer frei weiterspielt, entscheidet erst am nächsten Szenenende; eine gewählte Entscheidung lässt die Karte mit der Markierung stehen
        val fromDecision = decisionSend
        decisionSend = false
        roleplay?.let { if (it.decisions.isNotEmpty() || (!fromDecision && it.answered.isNotEmpty())) roleplay = it.copy(decisions = emptyList(), answered = if (fromDecision) it.answered else emptyList(), chosen = if (fromDecision) it.chosen else -1) }
        input = ""
        session.config = effectiveConfig(config)
        modelNotice = if (config.backend == BACKEND_LOCAL && (warming || !localLlm.isLoaded(effectiveConfig(config)))) loadNoticeText() else null
        streaming = true
        syncKeepAlive()
        if (roleplay == null) Nudges.userWrote(getApplication(), persona.id) // die Wartezeit von "Nudge me" beginnt neu
        turn = viewModelScope.launch {
            try {
                engine.send(text).collect(::handle)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) { // auch Error (z. B. ExceptionInInitializerError): die App darf nicht abstürzen
                messages += UiMessage(UiKind.ERROR, "[Fehler] ${e.message}")
                status = "Fehler"
            } finally {
                streaming = false
                modelNotice = null
                syncKeepAlive()
                live = null
                saveChat()
                updateContext()
                afterRoleplayTurn()
                suggestAfterReply()
                takeNudges() // was während der Antwort eingetroffen ist
            }
        }
    }

    fun stop() {
        userStopped = true
        android.util.Log.w("AiChat", "stop() aufgerufen", Throwable())
        speechOut.stop()
        engine.cancel()
    }

    // --- Sprache -----------------------------------------------------------------------------------------

    private fun languageTag() = Speech.languageTag(persona.language)

    /** Mikrofon-Knopf: Aufnahme starten bzw. beenden. Die Berechtigung holt die Oberfläche vorher ein. */
    fun toggleListening() {
        if (listening) {
            if (listeningWithWhisper) whisperIn.finish() else speechIn.finish()
            return
        }
        if (streaming) return
        if (config.speechEngine == ENGINE_WHISPER) {
            val model = storage.whisper.resolve(config.whisperModel)
            if (model == null) {
                status = "Kein Whisper-Modell installiert (Einstellungen → Sprache)."
                return
            }
            readerPause()
            speechOut.stop()
            listening = true
            listeningWithWhisper = true
            speechMode = "Whisper, offline"
            recognizing = false
            whisperIn.start(
                model, WhisperNames.targetLanguage(config.whisperLanguage, languageTag()),
                onStatus = { status = it },
                onRecognizing = { recognizing = true },
                onResult = { text ->
                    listening = false
                    recognizing = false
                    input = text
                    status = "Erkannt ($speechMode)"
                    if (config.voiceAutoSend) send()
                },
                onError = { message ->
                    listening = false
                    recognizing = false
                    status = "$message ($speechMode)"
                },
            )
            return
        }
        listeningWithWhisper = false
        if (!speechIn.isAvailable()) {
            status = "Keine Spracherkennung auf diesem Gerät."
            return
        }
        readerPause()
        speechOut.stop()
        listening = true
        speechMode = "offline"
        status = "Höre zu… (offline)"
        speechIn.start(
            languageTag(),
            config.speechOnline,
            onPartial = { input = it },
            onResult = { text ->
                listening = false
                input = text
                status = "Erkannt ($speechMode)"
                if (config.voiceAutoSend) send()
            },
            onError = { message ->
                listening = false
                status = "$message ($speechMode)"
            },
            onMode = { offline ->
                speechMode = if (offline) "offline" else "online, Google"
                status = "Höre zu… ($speechMode)"
            },
        )
    }

    // --- Offline-Sprachpakete der Spracherkennung -----------------------------------------------------------

    val packsSupported: Boolean get() = packs.isSupported

    fun refreshPacks() {
        if (!packs.isSupported) return
        packNote = "Prüfe installierte Sprachpakete…"
        packs.check { result ->
            result.onSuccess { support ->
                val downloading = packRows.filter { it.state == "downloading" }.associateBy { it.tag }
                packRows = PACK_LANGUAGES.map { (tag, name) ->
                    downloading[tag] ?: PackRow(
                        tag, name,
                        when {
                            tag in support.installed -> "installed"
                            tag in support.downloadable || tag in support.pending -> "available"
                            else -> "unsupported"
                        },
                    )
                }
                packNote = ""
            }.onFailure { packNote = "Sprachpakete lassen sich nicht abfragen (${it.message})." }
        }
    }

    // --- Dokumente hochladen: Rückfrage "Was soll ich damit machen?" --------------------------------------

    /** Liest die gewählte Datei (TXT, MD, DOCX, PDF) und stellt die Rückfrage mit den drei Möglichkeiten. */
    fun loadDocument(uri: Uri) {
        if (streaming || docBusy) return
        docBusy = true
        status = "Lese Datei…"
        viewModelScope.launch {
            try {
                // dauerhafter Zugriff, damit sich das Vorlesen nach einem Neustart fortsetzen lässt (Vorlese-Marke)
                runCatching { getApplication<Application>().contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                val loaded = withContext(Dispatchers.IO) { readFile(uri) }
                endReading()
                pendingDoc = null
                pendingImage = null
                when (loaded) {
                    is LoadedDoc -> {
                        showDocument(loaded.doc, uri.toString())
                        rememberBookLocation(uri.toString())
                    }
                    is LoadedImage -> {
                        pendingImage = PendingImage(loaded.name, loaded.jpeg)
                        status = "Bild geladen: ${loaded.name}"
                    }
                }
            } catch (e: DocumentException) {
                status = e.message.orEmpty()
                messages += UiMessage(UiKind.ERROR, "[Datei] ${e.message}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                status = "Datei nicht lesbar"
                messages += UiMessage(UiKind.ERROR, "[Datei] ${e.message ?: e::class.simpleName}")
            } finally {
                docBusy = false
            }
        }
    }

    /** Liest eine Datei. [nameHint] ist der bekannte Dateiname (bei gelöschten Dateien liefert die Abfrage keinen). */
    private fun readFile(uri: Uri, nameHint: String? = null): Loaded {
        val app = getApplication<Application>()
        val resolver = app.contentResolver
        val name = nameHint ?: resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Datei"
        val kind = Documents.kindOf(name, if (nameHint == null) resolver.getType(uri) else null)
            ?: throw DocumentException("Dieses Dateiformat wird nicht unterstützt (möglich: PDF, TXT, MD, DOCX, EPUB, HTML, Bilder).")
        if (kind == DocKind.IMAGE) return LoadedImage(name, ImagePrep.jpeg(app, uri))
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (out.size() <= Documents.MAX_BYTES) { // eine Stelle über dem Limit genügt, um "zu groß" zu melden
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        } ?: throw DocumentException("Die Datei lässt sich nicht öffnen.")
        return LoadedDoc(Documents.read(name, kind, bytes) { PdfText.extract(app, it) })
    }

    // --- Bilder: ein kleines Bildmodell beschreibt sie als Text ---------------------------------------------

    /** Das Bildmodell beschreibt das gewählte Bild; die Beschreibung wird zum Text, mit dem dieselben Möglichkeiten gelten. */
    fun describeImage() {
        val image = pendingImage ?: return
        if (imageBusy || streaming) return
        if (!vision.available) {
            status = "Für Bilder fehlt das Bildmodell (Einstellungen → Bildmodell)."
            return
        }
        imageBusy = true
        status = "Beschreibe das Bild… (das Bildmodell wird geladen)"
        viewModelScope.launch {
            try {
                val text = Documents.completeSentences(withContext(Dispatchers.IO) { vision.describe(image.jpeg, IMAGE_PROMPT, config.localThreads) })
                if (text.isBlank()) {
                    status = "Keine Beschreibung erhalten."
                } else {
                    pendingImage = null
                    val tokens = (text.length / session.context.charsPerToken).toInt()
                    pendingDoc = PendingDoc("Bild ${image.name}", DocKind.IMAGE, text, tokens, session.documentBudgetTokens(), image = true)
                    status = "Bild beschrieben."
                    triggerKeywords(text, "Bildbeschreibung")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                status = "Bild konnte nicht beschrieben werden"
                messages += UiMessage(UiKind.ERROR, "[Bild] ${e.message ?: e::class.simpleName}")
            } finally {
                imageBusy = false
            }
        }
    }

    fun cancelImage() = vision.cancel()

    fun dismissImage() {
        vision.cancel()
        pendingImage = null
    }

    /** Kopiert das Sprachmodell des Bildmodells (GGUF) in den privaten Speicher. */
    fun importVisionModel(uri: Uri, name: String) = importVision(uri, vision.modelFile, name, true)

    /** Kopiert die Bild-Hilfsdatei (mmproj-GGUF) in den privaten Speicher. */
    fun importVisionProj(uri: Uri, name: String) = importVision(uri, vision.projFile, name, false)

    private fun importVision(uri: Uri, target: java.io.File, name: String, model: Boolean) {
        if (visionBusy) return
        visionBusy = true
        visionNote = "Kopiere $name…"
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { vision.importFile(uri, target) }
                saveConfig(if (model) config.copy(visionModelName = name) else config.copy(visionProjName = name))
                visionNote = "$name übernommen (${bytes / 1_000_000} MB)."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                visionNote = "Import fehlgeschlagen: ${e.message ?: e::class.simpleName}"
            } finally {
                visionBusy = false
                visionVersion++
            }
        }
    }

    fun removeVision() {
        vision.remove()
        saveConfig(config.copy(visionModelName = "", visionProjName = ""))
        visionNote = "Bildmodell entfernt."
        visionVersion++
    }

    /** Alternative 1: Text ins Eingabefeld übernehmen (auf das Kontextfenster gekürzt); die Frage schreibt der Nutzer dahinter. */
    fun docAsInput() {
        val doc = pendingDoc ?: return
        val fitted = Documents.fit(doc.text, session.documentBudgetTokens(), session.context.charsPerToken)
        input = (if (doc.image) Documents.imageInputText(doc.name.removePrefix("Bild "), fitted.text) else Documents.inputText(doc.name, fitted)) + "\n\n"
        pendingDoc = null
        status = if (fitted.truncated) "Eingelesen, aber auf den Anfang gekürzt (Kontext reicht nicht für alles). Frage dahinter schreiben."
        else "Eingelesen. Frage dahinter schreiben und senden."
    }

    /** Alternative 3: Zusammenfassung durch das Modell (bei langen Texten nur der Anfang, der in den Kontext passt). */
    fun docSummarize() {
        val doc = pendingDoc ?: return
        if (streaming) return
        val fitted = Documents.fit(doc.text, session.documentBudgetTokens(), session.context.charsPerToken)
        input = Documents.summaryPrompt(doc.name, fitted, persona.language.ifBlank { "Deutsch" })
        pendingDoc = null
        send()
    }

    // --- Vorleser: Tasten, Marken, Tonfokus --------------------------------------------------------------------------

    /** Eine Stimme für die erkannte Sprache des Textes fehlt: Der Nutzer entscheidet, ob er sie lädt oder trotzdem vorlesen lässt. */
    class VoicePrompt(val tag: String, val name: String, val proceed: () -> Unit)

    private var reader: Reader? = null
    private var pictures: DescribedPictures? = null
    private var readerDoc: PendingDoc? = null
    private val marks = storage.loadMarks()

    var readerState by mutableStateOf(ReaderState.STOPPED)
        private set
    var readerIndex by mutableStateOf(0)
        private set
    var readerTotal by mutableStateOf(0)
        private set
    var readerPage by mutableStateOf(0)
        private set
    var readerPages by mutableStateOf(0)
        private set
    var readerNote by mutableStateOf("")
        private set
    var voicePrompt by mutableStateOf<VoicePrompt?>(null)
        private set
    var markList by mutableStateOf(marks.all())
        private set

    /** Läuft gerade eine Vorlese-Sitzung (spielend oder pausiert)? */
    val docReading: Boolean get() = readerState != ReaderState.STOPPED || reader != null

    private val focus: ReaderFocus = ReaderFocus(getApplication(), object : ReaderFocus.Listener {
        override fun lostTemporarily() {
            if (reader?.state == ReaderState.PLAYING) status = "Vorlesen pausiert (Anruf oder anderer Ton), es geht danach weiter."
            reader?.focusLostTemporarily()
        }

        override fun lostPermanently() {
            if (reader?.state == ReaderState.PLAYING) status = "Vorlesen pausiert (eine andere App spielt Ton)."
            reader?.focusLostPermanently()
            abandonFocus()
        }

        override fun gained() {
            reader?.focusGained()
        }
    })

    private fun abandonFocus() = focus.abandon()

    private fun languageName(tag: String): String = PACK_LANGUAGES.firstOrNull { it.first == tag }?.second ?: tag

    /**
     * Alternative 2: Vorlesen, Abschnitt für Abschnitt (ohne Modell, daher ohne Kontextgrenze). Die Sprache richtet sich nach dem
     * Text (Buchstabenhäufigkeit), nicht nach dem Companion; fehlt dafür eine Stimme, fragt ein Dialog. Mit [fromMark] geht es dort
     * weiter, wo es zuletzt stehen geblieben ist.
     */
    fun docRead(fromMark: Boolean = false) {
        val doc = pendingDoc ?: return
        val source = doc.doc ?: DocText(doc.name, doc.kind, doc.text)
        val tag = LanguageDetect.detect(source.text)?.tag ?: languageTag() ?: Locale.getDefault().toLanguageTag()
        viewModelScope.launch {
            // Stimmen: Erzähler (bei einem Ich-Erzähler nach dem Geschlecht der Hauptfigur), Männer und Frauen in wörtlicher Rede: die Standardstimmen aus den Einstellungen
            val firstPerson = withContext(Dispatchers.Default) { BookCast.firstPerson(source.text) }
            var gender: Gender? = null
            if (firstPerson) gender = narratorGender(doc, source.text, askName = false).second
            readNarratorGender = gender
            applyReadVoices(tag, gender)
            val dialogue = config.dialogueVoices && (speechOut.voiceMale.isNotEmpty() || speechOut.voiceFemale.isNotEmpty()) && speechOut.piperFor(speechOut.voice, tag) != null
            val plan = withContext(Dispatchers.Default) { ReadPlan.of(source, dialogue = dialogue) }
            if (plan.size == 0) {
                status = "Es gibt nichts zum Vorlesen."
                return@launch
            }
            val mark = if (fromMark) marks.get(doc.uri) else null
            val start = mark?.let { ReadMarks.restoreIndex(it, plan.size) } ?: 0
            speechOut.installedVoices(listOf(tag)) { installed ->
                if (installed[tag] == true || speechOut.piperFor(speechOut.voice, tag) != null) beginReading(doc, plan, tag, start)
                else voicePrompt = VoicePrompt(tag, languageName(tag)) { beginReading(doc, plan, tag, start) }
            }
            // Ein Ich-Erzähler ohne bekannten Namen oder Geschlecht: im Hintergrund klären und die Stimme ab dem nächsten Abschnitt anpassen
            if (firstPerson && gender == null) {
                val g = narratorGender(doc, source.text, askName = true).second
                if (g != null && readerDoc === doc) { readNarratorGender = g; applyReadVoices(tag, g) }
            }
        }
    }

    /** Geschlecht der Hauptfigur des Buches, das gerade vorgelesen wird (nur bei einem Ich-Erzähler; sonst null). */
    private var readNarratorGender: Gender? = null

    /** Setzt die Stimmen fürs Vorlesen eines Buches in der Sprache [tag]; [narrator] = Geschlecht der Hauptfigur bei einem Ich-Erzähler (null = Erzählerstimme). */
    private fun applyReadVoices(tag: String, narrator: Gender?) {
        speechOut.voice = config.defaultVoice(tag, narrator)
        speechOut.voiceMale = config.defaultVoice(tag, Gender.MALE)
        speechOut.voiceFemale = config.defaultVoice(tag, Gender.FEMALE)
    }

    /** Die mitgelieferte Datei mit dem Kopfbild eines Bildschirms (Write, Read, Play: keine Companions); null, wenn sie fehlt. */
    private fun heroPersona(asset: String): Persona? = runCatching {
        Persona.parse(getApplication<Application>().assets.open(asset).bufferedReader(Charsets.UTF_8).use { it.readText() }, asset).getOrThrow()
    }.getOrNull()

    /** Das Kopfbild eines Bildschirms (Write, Read, Play); null, wenn es fehlt. */
    fun heroImage(asset: String): File? = heroPersona(asset)?.let { storage.avatarFile(it) }

    /** Sprache des geladenen Buches (aus dem Text erkannt), sonst die Sprache des Companions: danach richtet sich die Liste der Stimmen. */
    fun readerLanguageName(): String {
        val doc = pendingDoc ?: return persona.language.ifBlank { "Deutsch" }
        val tag = LanguageDetect.detect(doc.text)?.tag ?: return persona.language.ifBlank { "Deutsch" }
        return Speech.RESPONSE_LANGUAGES.firstOrNull { Speech.languageTag(it)?.startsWith(tag.substringBefore('-')) == true } ?: persona.language.ifBlank { "Deutsch" }
    }

    // --- Hörbuch: jedes Kapitel als MP3-Datei, neben dem Dokument ------------------------------------------------------

    /** Der Export läuft im Hintergrund weiter, auch wenn die Oberfläche geschlossen wird (eine Instanz je Prozess). */
    val audiobook: AudiobookExport = AudiobookExport.shared(getApplication())

    /** Ein Hörbuch wartet auf die Freigabe des Ordners: die Oberfläche öffnet die Ordnerauswahl, möglichst beim Dokument ([initial]). */
    class AudiobookRequest(val meta: BookMeta, val alsoRead: Boolean, val initial: Uri?)

    var audiobookFolderRequest by mutableStateOf<AudiobookRequest?>(null)
        private set

    /** Vorschau für den Dialog: Titel und Autor aus der Datei, Zahl der Kapitel, ungefähre Hörzeit, Stimmen oder der Grund, warum es nicht geht. */
    class AudiobookPreview(val meta: BookMeta, val chapters: List<AudioChapter>, val hours: Double, val voices: String, val problem: String)

    suspend fun audiobookPreview(): AudiobookPreview? {
        val doc = pendingDoc?.takeIf { !it.image } ?: return null
        val source = doc.doc ?: DocText(doc.name, doc.kind, doc.text)
        val meta = source.bookMeta
        val chapters = withContext(Dispatchers.Default) { AudiobookChapters.split(source, meta.title) }
        val tag = LanguageDetect.detect(source.text)?.tag ?: languageTag() ?: Locale.getDefault().toLanguageTag()
        val (voices, dialogue) = audiobookVoices(doc, source, tag)
        val hours = estimatedAudioSeconds(chapters.sumOf { it.chars.toLong() }, config.speechRate.toFloat()) / 3600
        return AudiobookPreview(
            meta, chapters, hours, voices?.describe(dialogue).orEmpty(),
            if (voices == null) tNow(
                "No voice for ${languageName(tag)} (Setup → Settings → Voices).",
                "Keine Stimme für ${languageName(tag)} (Setup → Einstellungen → Stimmen).",
            ) else "",
        )
    }

    /**
     * Die Stimmen fürs Hörbuch, verteilt wie beim Vorlesen: Erzähler (bei einem Ich-Erzähler nach dem Geschlecht der Hauptfigur), Männer und Frauen aus
     * den Standardstimmen. Nur Piper-Stimmen (die Systemstimme kann nicht mitten im Text wechseln); null, wenn es keinen Piper-Erzähler gibt.
     * Zweiter Wert: wörtliche Rede bekommt eigene Stimmen.
     */
    private suspend fun audiobookVoices(doc: PendingDoc, source: DocText, tag: String): Pair<AudiobookVoices?, Boolean> {
        val firstPerson = withContext(Dispatchers.Default) { BookCast.firstPerson(source.text) }
        val gender = if (firstPerson) narratorGender(doc, source.text, askName = false).second else null
        return PiperPick.audiobook(config, tag, gender, storage.piper.list())
    }

    /**
     * Startet das MP3-Hörbuch des geladenen Buches: ein Kapitel je Datei im Unterordner „Autor - Titel“ neben dem Dokument. [alsoRead]: zugleich vorlesen
     * (der Export läuft dann mit niedrigerer Priorität daneben). [tree]: gerade gewählter Ordner (nach [audiobookFolderRequest]).
     */
    fun startAudiobook(meta: BookMeta, alsoRead: Boolean, tree: Uri? = null) {
        val doc = pendingDoc?.takeIf { !it.image } ?: return
        if (audiobook.running) {
            status = tNow("An MP3 export is already running.", "Es läuft schon ein MP3-Export.")
            return
        }
        val app = getApplication<Application>()
        viewModelScope.launch {
            val source = doc.doc ?: DocText(doc.name, doc.kind, doc.text)
            val tag = LanguageDetect.detect(source.text)?.tag ?: languageTag() ?: Locale.getDefault().toLanguageTag()
            val (voices, dialogue) = audiobookVoices(doc, source, tag)
            if (voices == null) {
                status = tNow("No voice for the audiobook (Setup → Settings → Voices).", "Keine Stimme für das Hörbuch (Setup → Einstellungen → Stimmen).")
                return@launch
            }
            if (tree != null) {
                runCatching { app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            }
            val clean = meta.copy(title = meta.title.trim().ifEmpty { doc.name.substringBeforeLast('.') }, author = meta.author.trim())
            val folder = withContext(Dispatchers.IO) { AudiobookExport.folderFor(app, doc.uri, AudiobookNames.folder(clean), tree) }
            if (folder == null) {
                audiobookFolderRequest = AudiobookRequest(clean, alsoRead, doc.uri.takeIf { it.isNotEmpty() }?.let { runCatching { Uri.parse(it) }.getOrNull() })
                return@launch
            }
            val chapters = withContext(Dispatchers.Default) { AudiobookChapters.split(source, clean.title) }
            val job = AudiobookJob(clean, chapters, voices, tag, dialogue, config.speechRate.toFloat())
            val noise = config.piperNoise.toFloat() to config.piperNoiseW.toFloat()
            if (!audiobook.start(job, folder.first, folder.second, storage.piper, config.localThreads, noise, background = alsoRead)) return@launch
            status = tNow("MP3 audiobook is being written to ${folder.second}.", "MP3-Hörbuch entsteht in ${folder.second}.")
            if (alsoRead && !docReading) docRead(fromMark = markFor(doc) != null)
        }
    }

    /** Antwort der Ordnerauswahl; null = abgebrochen. */
    fun audiobookFolderPicked(tree: Uri?) {
        val request = audiobookFolderRequest ?: return
        audiobookFolderRequest = null
        if (tree == null) {
            status = tNow("No folder chosen: no MP3 audiobook.", "Kein Ordner gewählt: kein MP3-Hörbuch.")
            return
        }
        startAudiobook(request.meta, request.alsoRead, tree)
    }

    fun stopAudiobook() = audiobook.cancel()

    // --- Zusammenfassung eines Buches in Stufen -----------------------------------------------------------------------

    private fun summaryChoice(): String = getApplication<Application>().getSharedPreferences("book_models", android.content.Context.MODE_PRIVATE).getString("plan", "").orEmpty()

    /** Fasst das geladene Buch zusammen: 6 Sätze, ausführlich oder Kapitel für Kapitel. Benutzt das Modell für die Planung aus "Modelle für das Buch". */
    val summary = SummaryRunner(
        viewModelScope, storage,
        ask = { prompt, max -> askModel(prompt, max, 0.3, summaryChoice()) },
        budgetChars = { level ->
            val out = if (level == SummaryLevel.DETAILED) 1200 else 400
            ((fallback.state.known(effectiveConfig(configFor(summaryChoice()))).contextTokens - out - 350) * 3).coerceAtLeast(2500)
        },
        keepAlive = { on -> if (on) GenerationService.start(getApplication()) else syncKeepAlive() },
    )

    fun summarize(level: SummaryLevel) {
        val doc = pendingDoc?.takeIf { !it.image } ?: return
        val cfg = configFor(summaryChoice())
        if (cfg.backend == BACKEND_LOCAL && cfg.localModel.isEmpty()) {
            status = "Bitte zuerst in den Einstellungen ein Modell wählen."
            return
        }
        val language = readerLanguageName()
        viewModelScope.launch {
            fallback.resolve(effectiveConfig(cfg)) // erst klären, wer rechnet: danach richtet sich die Größe der Abschnitte
            summary.start(doc.name, doc.text, level, language)
        }
    }

    /**
     * Liest einen Beitrag einer gemeinsamen Geschichte vor: mit der Stimme des Companions [speaker] (seine eigene oder die Standardstimme seines
     * Geschlechts), ohne [speaker] mit der Erzählerstimme. [languageName] ist die Sprache der Geschichte. Unterbricht, was gerade gesprochen wird.
     */
    fun speakStory(text: String, speaker: Persona?, languageName: String) {
        if (docReading) return
        val spoken = Speech.spokenText(text)
        if (spoken.isEmpty()) return
        val tag = Speech.languageTag(languageName) ?: languageTag()
        val voice = if (speaker != null) voiceOf(speaker, tag) else config.defaultVoice(tag, null)
        speechOut.speak(spoken, tag, voice) { status = it }
    }

    /** Hält das Vorlesen an (z. B. in der gemeinsamen Geschichte). */
    fun stopSpeaking() {
        if (!docReading) speechOut.stop()
    }

    /** Liest einen Text (z. B. eine Zusammenfassung) mit der Stimme des Companions vor. */
    fun speakText(text: String) {
        if (docReading) return
        val spoken = Speech.spokenText(text)
        if (spoken.isEmpty()) return
        val tag = Speech.languageTag(readerLanguageName()) ?: languageTag()
        speechOut.speak(spoken, tag, speechOut.voice) { status = it }
    }

    /**
     * Liest eine Übersetzung (Text ohne Markdown) mit dem Vorleser vor: sie wird zum geladenen Dokument, die Sprache erkennt [docRead] am Text.
     * Läuft gerade ein Vorlesen, wird es beendet.
     */
    fun readTranslation(name: String, text: String) {
        if (text.isBlank()) return
        endReading()
        val tokens = (text.length / session.context.charsPerToken).toInt()
        pendingDoc = PendingDoc(name, DocKind.TEXT, text, tokens, session.documentBudgetTokens())
        docRead()
    }

    // --- Vorlesen einer laufenden Übersetzung: Abschnitt für Abschnitt, während noch übersetzt wird -----------------------------

    private var livePlan: ReadPlan? = null
    private var liveSuppressed = false // der Nutzer hat das Vorlesen beendet: weitere Abschnitte starten es nicht von neuem
    private var liveDialogue = false
    private var liveHint: (() -> String)? = null // geschätzte Wartezeit bis zum nächsten übersetzten Abschnitt ("ca. 2 Min."), leer = unbekannt
    private var liveFactor = 1.0 // Faktor auf das Sprechtempo: sinkt, wenn der Vorleser die Übersetzung überholt, und steigt langsam wieder, wenn er genug Vorrat hat

    private fun applyLiveRate() {
        speechOut.rate = (config.speechRate * liveFactor).toFloat()
    }

    /** Eine Übersetzung beginnt (oder das Mitlesen wird eingeschaltet): die Zuordnung beginnt von vorn. */
    fun liveReadReset(waitHint: () -> String = { "" }) {
        livePlan = null
        liveSuppressed = false
        liveFactor = 1.0
        liveHint = waitHint
    }

    /**
     * Ein übersetzter Abschnitt ist fertig: [text] (Klartext) wird an den laufenden Vorlesen-Plan angehängt; der erste Abschnitt startet das Vorlesen.
     * Wie beim normalen Vorlesen sprechen Erzähler, Frauen und Männer mit ihren Standardstimmen der Zielsprache, wenn dafür Piper-Stimmen gewählt sind;
     * die Zuordnung der Reden geschieht je Abschnitt (ohne Kenntnis früherer Abschnitte, ohne KI-Rückfall).
     */
    fun liveReadAppend(name: String, languageCode: String, text: String) {
        if (liveSuppressed || text.isBlank()) return
        val plan = livePlan?.takeIf { it.open }
        if (plan != null) {
            val r = reader?.takeIf { it.plan === plan }
            // Hat der Vorleser bei der Ankunft noch mehr als anderthalb Abschnitte Vorrat, ist er langsamer als die Übersetzung: wieder etwas schneller
            if (r != null && !r.isWaiting && plan.size - (r.index + 1) >= LIVE_AHEAD_ITEMS && liveFactor < 1.0) {
                liveFactor = minOf(1.0, liveFactor * 1.05)
                applyLiveRate()
            }
            plan.append(liveItems(name, text))
            r?.planGrew()
            return
        }
        val tag = PACK_LANGUAGES.firstOrNull { it.first.substringBefore('-').equals(languageCode, ignoreCase = true) }?.first
            ?: Locale.forLanguageTag(languageCode).toLanguageTag()
        applyReadVoices(tag, null)
        liveDialogue = config.dialogueVoices && (speechOut.voiceMale.isNotEmpty() || speechOut.voiceFemale.isNotEmpty()) && speechOut.piperFor(speechOut.voice, tag) != null
        val fresh = ReadPlan.growing()
        fresh.append(liveItems(name, text))
        livePlan = fresh
        val doc = PendingDoc(name, DocKind.TEXT, "", 0, session.documentBudgetTokens())
        pendingDoc = doc
        speechOut.installedVoices(listOf(tag)) { installed ->
            if (livePlan !== fresh || liveSuppressed) return@installedVoices // inzwischen beendet
            if (installed[tag] == true || speechOut.piperFor(speechOut.voice, tag) != null) beginReading(doc, fresh, tag, 0)
            else voicePrompt = VoicePrompt(tag, languageName(tag)) { beginReading(doc, fresh, tag, 0) }
        }
    }

    private fun liveItems(name: String, text: String): List<ReadItem> = ReadPlan.of(DocText(name, DocKind.TEXT, text), dialogue = liveDialogue).items

    /** Die Übersetzung ist zu Ende (fertig, abgebrochen oder Fehler): der Vorleser liest das Vorhandene fertig und hört dann auf. */
    fun liveReadEnd() {
        val plan = livePlan ?: return
        val r = reader?.takeIf { it.plan === plan }
        if (r != null) r.closePlan() else plan.open = false
    }

    fun confirmVoicePrompt() {
        val prompt = voicePrompt ?: return
        voicePrompt = null
        prompt.proceed()
    }

    fun dismissVoicePrompt() {
        voicePrompt = null
    }

    private fun beginReading(doc: PendingDoc, plan: ReadPlan, tag: String, start: Int) {
        endReading()
        applyReadVoices(tag, readNarratorGender) // endReading() hat die Stimmen des Chats wiederhergestellt
        readerDoc = doc
        val describer = DescribedPictures(
            viewModelScope, getApplication(), vision, doc.doc?.readable, { config.localThreads }, IMAGE_PROMPT,
            language = { tag },
            // das Bildmodell beschreibt englisch: das Modell für die Planung (oder der Chat) übersetzt in die Sprache des Buches
            translate = { text, target -> askModel(BookPicture.translatePrompt(text, languageName(target)), 320, 0.2, summaryChoice()) },
        ) { description -> triggerKeywords(description, "Bildbeschreibung") }
        pictures = describer
        val events = object : ReaderEvents {
            override fun onState(state: ReaderState) {
                readerState = state
            }

            override fun onPosition(index: Int, total: Int) {
                readerIndex = index
                readerTotal = total
                reader?.let { readerPage = it.page; readerPages = it.pageCount }
                rememberPosition(doc, index, total)
            }

            override fun onSpoken(text: String, fromImage: Boolean) = triggerKeywords(text, if (fromImage) "Bildbeschreibung" else "Vorlesen")

            override fun onDescribing(active: Boolean) {
                readerNote = if (active) "Beschreibe das Bild…" else ""
            }

            override fun onProblem(message: String) {
                status = message
            }

            override fun onWaiting(waiting: Boolean) {
                if (!waiting) {
                    readerNote = ""
                    return
                }
                // Der Vorleser hat die Übersetzung eingeholt: Hinweis mit geschätzter Wartezeit und ab jetzt etwas langsamer sprechen
                val hint = liveHint?.invoke().orEmpty().let { if (it.isEmpty()) "" else " ($it)" }
                liveFactor = maxOf(MIN_LIVE_FACTOR, liveFactor * 0.88)
                applyLiveRate()
                readerNote = tNow("waiting for the translation$hint…", "warte auf die Übersetzung$hint…")
                status = tNow("The reader caught up with the translation$hint. It reads a little slower from now on to avoid this.", "Der Vorleser hat die Übersetzung eingeholt$hint. Er liest ab jetzt etwas langsamer, damit das nicht wieder passiert.")
            }

            override fun onFinished() {
                status = "Vorlesen beendet."
                livePlan = null
                endReading()
                pendingDoc = null
                speechOut.speak(BookEnd.phrase(tag), tag, speechOut.voice) { } // "Ende des Buches" in der Sprache des Buches
            }
        }
        val r = Reader(plan, SpeechReaderOutput(speechOut) { status = it }, describer, events, tag, "en-US", start)
        reader = r
        startJudge(plan, start)
        speechOut.setItemSink(object : SpeechOutput.ItemSink {
            override fun done(id: String) = r.utteranceDone(id)
            override fun failed(id: String) = r.utteranceFailed(id)
            override fun progress(id: String, start: Int) = r.progress(id, start)
        })
        startPlaying(r)
    }

    private fun startPlaying(r: Reader) {
        when (focus.request()) {
            ReaderFocus.Result.GRANTED -> r.play()
            ReaderFocus.Result.DELAYED -> {
                status = "Der Ton ist gerade belegt (Anruf?); das Vorlesen startet, sobald er frei ist."
                r.waitForFocus()
            }
            ReaderFocus.Result.FAILED -> status = "Der Ton ist gerade belegt (Anruf?). Bitte später noch einmal Play drücken."
        }
    }

    private fun rememberPosition(doc: PendingDoc, index: Int, total: Int) {
        if (doc.uri.isEmpty()) return
        marks.update(doc.uri, doc.name, index, total, System.currentTimeMillis())
        runCatching { storage.saveMarks(marks) }
        markList = marks.all()
    }

    private var judgeJob: Job? = null

    /**
     * KI-Rückfall: ordnet Reden, die die Regeln offen ließen, im Hintergrund über den Server zu (zuerst die ab der aktuellen Lesestelle).
     * Jede Antwort setzt die Rolle der Rede nachträglich; was schon gesprochen wurde, bleibt, wie es war.
     */
    private fun startJudge(plan: ReadPlan, startItem: Int) {
        judgeJob?.cancel()
        val dialogue = plan.dialogue ?: return
        if (!config.dialogueJudge || config.backend != BACKEND_SERVER) return
        val pending = dialogue.unresolvedFrom(plan.items.getOrNull(startItem) as? ReadItem.Speech).take(MAX_JUDGED_SPEECHES)
        if (pending.isEmpty()) return
        val judge = SpeakerJudge(Providers.client(config.baseUrl, config.apiKey, config.caPem), config.model)
        judgeJob = viewModelScope.launch {
            var failures = 0
            var done = 0
            for (i in pending) {
                val (before, quote, after) = dialogue.context(i)
                val gender = try {
                    withTimeout(60_000) { judge.ask(before, quote, after) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (++failures >= 3) {
                        status = "Zuordnung der Reden über den Server nicht möglich: ${e.message ?: "keine Antwort"}"
                        return@launch
                    }
                    null
                }
                if (gender != null) dialogue.assign(i, gender)
                done++
                if (done % 10 == 0) status = "Reden zugeordnet: $done von ${pending.size}"
            }
            status = "Reden zugeordnet: ${pending.size} von ${pending.size}"
        }
    }

    private fun endReading() {
        judgeJob?.cancel()
        reader?.takeIf { it.state != ReaderState.STOPPED }?.stop() // merkt die Stelle
        pictures?.cancel()
        reader = null
        pictures = null
        readerDoc = null
        focus.abandon()
        speechOut.setItemSink(null)
        readerState = ReaderState.STOPPED
        readerNote = ""
        liveFactor = 1.0
        speechOut.rate = config.speechRate.toFloat() // das Tempo aus den Einstellungen (beim Mitlesen kann es gebremst gewesen sein)
        syncVoice() // Chat und Spiel sprechen wieder mit ihren eigenen Stimmen
    }

    fun readerPlay() {
        val r = reader ?: return
        if (r.state != ReaderState.PLAYING) startPlaying(r)
    }

    fun readerPause() {
        val r = reader ?: return
        if (r.state == ReaderState.PLAYING) {
            r.pause()
            focus.abandon() // andere Apps dürfen wieder Ton abspielen
        }
    }

    /** Stop (Rechteck): beendet das Vorlesen, die Stelle bleibt als Marke; die Rückfrage erscheint wieder. */
    fun readerStop() {
        if (livePlan?.open == true) liveSuppressed = true // beim Mitlesen einer Übersetzung: Stopp heißt Stopp, auch für spätere Abschnitte
        endReading()
    }

    fun readerPrevious() = reader?.previous()

    fun readerNext() = reader?.next()

    fun readerJumpBack() = reader?.jumpBack()

    fun readerJumpForward() = reader?.jumpForward()

    /** Die Marke zu einer Datei, die gerade zur Auswahl steht (für "Weiterlesen"). */
    fun markFor(doc: PendingDoc): ReadMark? = if (doc.uri.isEmpty()) null else markList.firstOrNull { it.uri == doc.uri }

    /** Öffnet einen Text anhand seiner Vorlese-Marke und liest ab der gemerkten Stelle weiter. Ist die Datei weg, wird die Marke gelöscht. */
    fun resumeMark(mark: ReadMark) {
        if (streaming || docBusy) return
        docBusy = true
        status = "Öffne ${mark.name}…"
        viewModelScope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) { readFile(Uri.parse(mark.uri), mark.name) }
                val doc = (loaded as? LoadedDoc)?.doc ?: throw DocumentException("Das ist kein Text.")
                endReading()
                pendingImage = null
                showDocument(doc, mark.uri)
                docRead(fromMark = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                marks.remove(mark.uri)
                runCatching { storage.saveMarks(marks) }
                markList = marks.all()
                runCatching { getApplication<Application>().contentResolver.releasePersistableUriPermission(Uri.parse(mark.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                status = "Die Datei „${mark.name}“ ist nicht mehr lesbar. Die Vorlese-Marke wurde gelöscht."
                val reason = (e.message ?: e::class.simpleName).orEmpty().substringBefore(" from pid").take(110) // ohne die langen technischen Angaben
                messages += UiMessage(UiKind.ERROR, "[Vorlesen] Die Datei „${mark.name}“ ist nicht mehr da oder nicht lesbar ($reason). Die Vorlese-Marke wurde gelöscht.")
            } finally {
                docBusy = false
            }
        }
    }

    /** Nimmt einen Text aus der Liste "Weiterlesen": nur die gemerkte Stelle, die Datei selbst bleibt. */
    fun forgetMark(mark: ReadMark) {
        marks.remove(mark.uri)
        runCatching { storage.saveMarks(marks) }
        markList = marks.all()
        // das dauerhafte Leserecht nur zurückgeben, wenn der Text nicht gerade geladen ist
        if (pendingDoc?.uri != mark.uri) runCatching { getApplication<Application>().contentResolver.releasePersistableUriPermission(Uri.parse(mark.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    private fun showDocument(doc: DocText, uri: String) {
        val tokens = (doc.text.length / session.context.charsPerToken).toInt()
        pendingDoc = PendingDoc(doc.name, doc.kind, doc.text, tokens, session.documentBudgetTokens(), uri = uri, doc = doc)
        status = "Datei gelesen: ${doc.name}"
    }

    fun dismissDoc() {
        endReading()
        vision.cancel()
        pendingImage = null
        pendingDoc = null
    }

    // --- Schlüsselwörter: Werkzeuge ohne das Modell auslösen -------------------------------------------------------

    private val keywordThrottle = KeywordThrottle()

    private fun keywordRules() = KeywordRules(session.registry.tools.values, session.toolNames)

    /**
     * Prüft einen Text auf die Schlüsselwörter der Werkzeuge (nur wenn in den Einstellungen eingeschaltet) und führt Treffer aus.
     * Dasselbe Werkzeug löst innerhalb von 30 Sekunden nur einmal aus ([throttled]), damit ein Stichwort in aufeinanderfolgenden
     * Vorleseabschnitten nicht mehrfach schaltet; [skip] sind Werkzeuge, die schon anderweitig liefen.
     */
    private fun triggerKeywords(text: String, source: String, skip: Set<String> = emptySet(), throttled: Boolean = true) {
        if (!config.keywordsEnabled || text.isBlank()) return
        val now = System.currentTimeMillis()
        val hits = keywordRules().match(text).filter { it.alias !in skip && (!throttled || keywordThrottle.allow(it.alias, now)) }
        if (hits.isEmpty()) return
        viewModelScope.launch { hits.forEach { runKeyword(it, source) } }
    }

    private suspend fun runKeyword(hit: KeywordHit, source: String) {
        val call = ToolCall(hit.alias, hit.args, "", 0, 0)
        val spec = session.registry.tools[hit.alias]
        var ask = spec?.confirm ?: config.confirmTools
        if (hit.alias in persona.approvedTools.map { normalizeName(it) }) ask = false // beim Companion vorab genehmigt
        if (ask) {
            if (pendingConfirm != null) {
                status = "Schlüsselwort „${hit.keyword}“ ($source): übersprungen (eine Rückfrage ist noch offen)."
                return
            }
            if (!askUser(call, spec)) {
                status = "Schlüsselwort „${hit.keyword}“ ($source): abgelehnt."
                return
            }
        }
        status = "Schlüsselwort „${hit.keyword}“ ($source): führe ${hit.alias} aus…"
        val outcome = withContext(Dispatchers.IO) {
            try {
                session.registry.run(call, session.toolNames, config.toolResultChars, config.toolTimeout.toDouble(), persona.toolChoices)
            } catch (e: Exception) {
                ToolOutcome(hit.alias, false, "Interner Fehler: ${e.message}")
            }
        }
        if (!outcome.ok) {
            status = "Schlüsselwort „${hit.keyword}“ ($source): ${hit.alias} fehlgeschlagen"
            messages += UiMessage(UiKind.ERROR, "[Schlüsselwort ${hit.alias}] ${outcome.text}")
            return
        }
        status = "Schlüsselwort „${hit.keyword}“ ($source): ${outcome.status}"
        if (outcome.mode == RESULT_SHOW || outcome.mode == RESULT_BOTH) {
            messages += UiMessage(UiKind.SHOWN, outcome.text)
            if (spec?.speak == true) speakAlways(outcome.text)
        }
    }

    // --- Stimmen der Sprachausgabe ------------------------------------------------------------------------

    fun refreshVoices() {
        speechOut.installedVoices(PACK_LANGUAGES.map { it.first }) { installed ->
            voiceRows = PACK_LANGUAGES.map { (tag, name) -> PackRow(tag, name, if (installed[tag] == true) "installed" else "available") }
        }
    }

    /** Spricht einen Beispielsatz, damit sich Stimme und Lautstärke prüfen lassen. */
    fun testVoice(tag: String) {
        voiceNote = ""
        speechOut.speak(VOICE_SAMPLES[tag] ?: "Test", tag, "") { voiceNote = it } // Standardstimme der Sprache
    }

    /** Wählbare Stimmen für die Antwortsprache eines Companions (Name wie im Editor, z. B. "Deutsch"). */
    fun loadVoiceOptions(languageName: String, onResult: (List<SpeechOutput.VoiceOption>) -> Unit) {
        val tag = Speech.languageTag(languageName)
        val piper = storage.piper.list()
            .filter { it.language == null || (tag != null && Speech.voiceFitsLanguage(it.language!!, tag)) }
            .flatMap { v -> v.choices.map { SpeechOutput.VoiceOption(it.id, "Piper: ${it.title} (offline)") } }
        speechOut.voicesFor(tag) { onResult(it + piper) }
    }

    // --- Piper-Stimmen (eigene Modelle) ----------------------------------------------------------------------

    /**
     * Kopiert die Dateien eines Ordners aus dem Auswahldialog ([tree]) mit [write] (relativer Pfad, Inhalt; true = übernommen).
     * [skip] sagt für jede Datei eines Ordners (relativer Ordner, Name, alle Namen dieses Ordners), ob sie ausgelassen wird, und [skipDir]
     * für jeden Unterordner. Liefert die Zahl der übernommenen Dateien. Auf einem Hintergrundfaden aufrufen.
     */
    private fun copyTree(
        tree: Uri, skipDir: (relative: String, name: String) -> Boolean = { _, _ -> false },
        skip: (name: String, all: List<String>) -> Boolean = { _, _ -> false }, write: (String, java.io.InputStream) -> Boolean,
    ): Int {
        val resolver = getApplication<Application>().contentResolver
        var files = 0
        fun walk(documentId: String, relative: String) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
            val columns = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
            // Zuerst alle Einträge lesen, dann kopieren (der Cursor soll nicht während langer Kopien offen bleiben)
            val entries = resolver.query(children, columns, null, null, null)?.use { c ->
                generateSequence { if (c.moveToNext()) Triple(c.getString(0), c.getString(1), c.getString(2)) else null }.toList()
            }.orEmpty()
            val names = entries.map { it.second }
            for ((id, name, mime) in entries) {
                val path = if (relative.isEmpty()) name else "$relative/$name"
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (!skipDir(relative, name)) walk(id, path)
                } else if (!skip(name, names)) {
                    val input = resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id)) ?: continue
                    if (input.use { write(path, it) }) files++
                }
            }
        }
        walk(DocumentsContract.getTreeDocumentId(tree), "")
        return files
    }

    private fun folderNameOf(tree: Uri) = PiperNames.safeName(DocumentsContract.getTreeDocumentId(tree).substringAfterLast(':').substringAfterLast('/'))

    /**
     * Übernimmt einen Stimmenordner aus dem Auswahldialog (Modell `*.onnx`, `tokens.txt`, optional `*.onnx.json`, dazu einmalig
     * `espeak-ng-data`) in den App-Speicher. Der Ordnername wird zum Namen der Stimme.
     */
    var companionNote by mutableStateOf("")

    /**
     * Liest einen ganzen Ordner mit Companions ein (z. B. den Ordner personas der PC-App): jede `.char` im obersten Ordner wird ein Companion,
     * die Bilder aus dem Unterordner `avatars` kommen mit. Bestehende Companions werden nicht überschrieben, Dateien ohne Feld name
     * (andere JSON-Dateien) werden gemeldet und übersprungen. Der Bericht steht in [companionNote].
     */
    fun importPersonaFolder(tree: Uri) {
        companionNote = "Lese den Ordner…"
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val results = mutableListOf<CompanionImport>()
                    val offers = mutableListOf<Pair<String, CardExtras>>()
                    val seen = mutableSetOf<String>() // ein Export besteht aus zwei Dateien (PNG und .aichar) mit demselben Companion
                    var avatars = 0
                    copyTree(
                        tree, skipDir = { relative, name -> !(relative.isEmpty() && name == "avatars") },
                        write = { path, input ->
                            val ext = path.substringAfterLast('.', "").lowercase()
                            if ('/' !in path && ext == COMPANION_EXTENSION) {
                                val text = input.readBytes().toString(Charsets.UTF_8)
                                if (seen.add(Persona.slugify(companionId(path)))) results += storage.personas.importFile(path, text)
                                true
                            } else if ('/' !in path && ext in setOf("png", "json", CARD_FILE_EXTENSION)) {
                                importCardOfFolder(path, input.readBytes(), seen, results, offers)
                                true
                            } else if (path.startsWith("avatars/") && path.count { it == '/' } == 1 && ext in setOf("png", "jpg", "jpeg", "webp", "gif")) {
                                storage.importAvatar(path.substringAfter('/'), input)
                                avatars++
                                true
                            } else false
                        },
                    )
                    Triple(results, avatars, offers)
                }
            }
            outcome.onSuccess { (results, avatars, offers) ->
                refreshPersonas()
                extrasOffer = offers
                avatarVersion++
                companionNote = CompanionImport.report(results, avatars)
            }
            outcome.onFailure { companionNote = "Import fehlgeschlagen: ${it.message}" }
        }
    }

    /** Eine Karte (PNG, .aichar, JSON) aus einem Ordner anlegen; Bilder ohne Figur und anderes JSON werden still übergangen. */
    private fun importCardOfFolder(
        name: String, bytes: ByteArray, seen: MutableSet<String>, results: MutableList<CompanionImport>, offers: MutableList<Pair<String, CardExtras>>,
    ) {
        val base = name.substringBeforeLast('.')
        if (base.endsWith(PICTURE_ONLY_SUFFIX) || !CharacterCard.isCard(bytes, name)) return
        val card = try {
            CharacterCard.read(bytes)
        } catch (e: CardException) {
            if (!CharacterCard.isPng(bytes)) results += CompanionImport.Invalid(name, e.message.orEmpty())
            return
        }
        val id = Persona.slugify(base)
        if (!seen.add(id)) return
        if (id in storage.personas.list()) {
            results += CompanionImport.Exists(id)
            return
        }
        val avatar = card.png?.let { runCatching { AvatarEncoder.encode(it) }.getOrNull() }.orEmpty()
        storage.personas.save(CharacterCard.toPersona(card.data, avatarData = avatar).copy(id = id))
        results += CompanionImport.Imported(id)
        CharacterCard.extras(card.data)?.let { offers += id to it }
    }

    fun importPiperFolder(tree: Uri) {
        if (piperBusy) return
        piperBusy = true
        piperNote = "Kopiere die Stimme…"
        viewModelScope.launch {
            val folder = folderNameOf(tree)
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val skipShared = storage.piper.espeakReady()
                    val files = copyTree(
                        tree, skipDir = { relative, name -> skipShared && name == PiperStore.ESPEAK && relative.isEmpty() },
                        write = { path, input -> storage.piper.importFile(folder, path, input, skipShared) },
                    )
                    storage.piper.problem(folder)?.let { problem ->
                        storage.piper.discardIncomplete(folder)
                        throw IllegalStateException(problem)
                    }
                    files
                }
            }
            outcome.onSuccess { piperNote = "Stimme „$folder“ übernommen. Im Companion-Editor unter „Stimme“ auswählbar." }
            outcome.onFailure { piperNote = "Import fehlgeschlagen: ${it.message}" }
            piperVoices = storage.piper.list()
            piperBusy = false
        }
    }

    // --- Whisper-Modelle (Spracheingabe auf dem Gerät) ------------------------------------------------------

    /**
     * Übernimmt einen Whisper-Ordner aus dem Auswahldialog (Paket `sherpa-onnx-whisper-…`: Encoder, Decoder, `*tokens.txt`). Gibt es
     * von einem Modell eine int8-Fassung, wird die große weggelassen (spart Speicher und Kopierzeit). Der Ordnername wird zum Modellnamen.
     */
    fun importWhisperFolder(tree: Uri) {
        if (whisperBusy) return
        whisperBusy = true
        whisperNote = "Kopiere das Modell (das kann bei großen Modellen etwas dauern)…"
        viewModelScope.launch {
            val folder = folderNameOf(tree)
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    // Nur der oberste Ordner; die große Fassung wird nicht kopiert, wenn die int8-Fassung daneben liegt
                    val files = copyTree(
                        tree, skipDir = { _, _ -> true },
                        skip = { name, all -> name in WhisperNames.redundant(all) },
                        write = { path, input -> storage.whisper.importFile(folder, path, input) },
                    )
                    storage.whisper.problem(folder)?.let { problem ->
                        storage.whisper.delete(folder)
                        throw IllegalStateException(problem)
                    }
                    files
                }
            }
            outcome.onSuccess { whisperNote = "Modell „$folder“ übernommen. Unter „Spracheingabe“ auswählbar." }
            outcome.onFailure { whisperNote = "Import fehlgeschlagen: ${it.message}" }
            whisperModels = storage.whisper.list()
            whisperBusy = false
        }
    }

    fun deleteWhisper(model: WhisperModel) {
        storage.whisper.delete(model.name)
        whisperModels = storage.whisper.list()
        whisperNote = "Modell „${model.name}“ gelöscht."
        whisperIn.release()
    }

    fun deletePiper(voice: PiperVoice) {
        storage.piper.delete(voice.name)
        piperVoices = storage.piper.list()
        piperNote = "Stimme „${voice.name}“ gelöscht."
    }

    /** Beispielsatz mit einer Piper-Stimme (Einstellungen). */
    fun testPiper(voice: PiperVoice, sid: Int? = null) {
        piperNote = ""
        val language = voice.language
        val tag = PACK_LANGUAGES.map { it.first }.firstOrNull { language != null && it.startsWith(language) } ?: language
        speechOut.speak(VOICE_SAMPLES[tag] ?: "Hello, this is how my voice sounds.", tag, if (sid != null) "${voice.id}#$sid" else voice.id) { piperNote = it }
    }

    /** Beispielsatz mit einer bestimmten Stimme (Companion-Editor, noch nicht gespeichert). */
    fun testCompanionVoice(languageName: String, voiceName: String) {
        val tag = Speech.languageTag(languageName)
        speechOut.speak(VOICE_SAMPLES[tag] ?: "Test", tag, voiceName) { status = it }
    }

    /** "Antworten vorlesen" ein- oder ausschalten (gilt auch für den Text im Spiel "Buch spielen"). */
    fun setSpeakReplies(on: Boolean) {
        config = config.copy(speakReplies = on)
        storage.saveConfig(config)
        if (!on) speechOut.stop()
    }

    /** Stellt die Sprechgeschwindigkeit sofort um und speichert sie (Regler auf den Bildschirmen und in den Einstellungen). */
    fun setSpeechRate(rate: Double) {
        config = config.copy(speechRate = rate).sanitize()
        speechOut.rate = config.speechRate.toFloat()
        storage.saveConfig(config)
    }

    // --- Standardstimmen nach Sprache und Geschlecht ----------------------------------------------------------------

    private fun genderPrefs() = getApplication<Application>().getSharedPreferences("genders", android.content.Context.MODE_PRIVATE)

    private fun cachedGender(key: String): Gender? = Genders.parse(genderPrefs().getString(key, "").orEmpty())

    /**
     * Fragt das Modell nach dem Geschlecht von [name] (nur wenn die Regeln in [Genders] nichts ergaben) und merkt sich die Antwort. null = unklar oder kein Modell
     * erreichbar; ein nur auf dem Handy laufendes Modell wird dafür nicht geladen (zu teuer für eine Stimmenwahl).
     */
    private suspend fun askGender(cacheKey: String, name: String, context: String): Gender? {
        if (genderPrefs().contains(cacheKey)) return cachedGender(cacheKey)
        val cfg = effectiveConfig(configFor(summaryChoice()))
        if (cfg.backend == BACKEND_LOCAL && !localLlm.isLoaded(cfg)) return null
        val answer = askModel(GenderGuess.prompt(name, context), 4, 0.0, summaryChoice()) ?: return null
        val gender = GenderGuess.parse(answer)
        runCatching { genderPrefs().edit().putString(cacheKey, if (gender == null) "none" else Genders.key(gender)).apply() }
        return gender
    }

    /** Geschlecht eines Companions: seine Angabe, sonst aus Name und Beschreibung, sonst die gemerkte Antwort des Modells; null = unklar. */
    fun personaGender(p: Persona): Gender? = Genders.parse(p.gender) ?: Genders.ofPersona(p.name, p.description, p.rules) ?: cachedGender("persona:${p.id}")

    /** Wie der Companion automatisch eingeordnet wird (für die Anzeige im Editor): "female", "male" oder "" = unklar. */
    fun detectedGender(p: Persona): String = Genders.key(Genders.ofPersona(p.name, p.description, p.rules) ?: cachedGender("persona:${p.id}"))

    /** Die Stimme eines Companions: seine eigene Wahl, sonst die Standardstimme für sein Geschlecht (Einstellungen > Stimmen). */
    fun voiceOf(p: Persona, tag: String?): String = p.voice.ifEmpty { config.defaultVoice(tag, personaGender(p)) }

    /** Geschlecht der Spielerfigur im laufenden Spiel; null = unklar (dann spricht die Erzählerstimme). */
    private var heroGender: Gender? = null

    /** Ist das Geschlecht eines Companions unklar, fragt das Modell einmal (im Hintergrund) und die Stimme wird danach angepasst. */
    private fun ensurePersonaGender() {
        val p = persona
        if (roleplay != null || p.id.isEmpty() || p.voice.isNotEmpty() || Genders.parse(p.gender) != null) return
        if (Genders.ofPersona(p.name, p.description, p.rules) != null || genderPrefs().contains("persona:${p.id}")) return
        viewModelScope.launch {
            askGender("persona:${p.id}", p.name, p.description + " " + p.rules.joinToString(" "))
            if (persona.id == p.id) syncVoice()
        }
    }

    /** Die Stimmen für Antworten und Vorlesen: im Spiel nach dem Geschlecht der Spielerfigur, sonst die des Companions (eigene Wahl oder Standardstimme nach Geschlecht). */
    private fun syncVoice() {
        val tag = languageTag()
        speechOut.voice = if (roleplay != null) config.defaultVoice(tag, heroGender) else voiceOf(persona, tag)
        speechOut.voiceMale = config.defaultVoice(tag, Gender.MALE)
        speechOut.voiceFemale = config.defaultVoice(tag, Gender.FEMALE)
        android.util.Log.i("AiChat", "Stimmen ($tag, Spielerfigur ${heroGender?.let { Genders.key(it) } ?: "?"}): Erzähler=${speechOut.voice} Mann=${speechOut.voiceMale} Frau=${speechOut.voiceFemale}")
    }

    /**
     * Geschlecht der Hauptfigur eines Buches für die Stimme des Erzählers: nur bei einem Ich-Erzähler (er ist die Hauptfigur). Aus dem Namen und dem Text
     * ([Genders.ofCharacter]), sonst vom Modell erfragt. Der Name des Ich-Erzählers steht im Spielbuch oder im Gedächtnis der App; sonst wird er erfragt.
     */
    private suspend fun narratorGender(doc: PendingDoc, text: String, askName: Boolean): Pair<String, Gender?> {
        val key = Summaries.key(doc.name, doc.text)
        var name = storage.loadGamebook(key)?.narrator?.takeIf { it.isNotBlank() }
            ?: getApplication<Application>().getSharedPreferences("narrators", android.content.Context.MODE_PRIVATE).getString(key, "")?.takeIf { it.isNotBlank() }
            ?: ""
        if (name.isEmpty() && askName) name = narratorFor(doc, withContext(Dispatchers.Default) { BookCast.candidates(doc.text, 12) })
        if (name.isEmpty()) return "" to null
        val gender = withContext(Dispatchers.Default) { Genders.ofCharacter(name, text) } ?: askGender("book:$key:$name", name, GenderGuess.sample(name, text))
        return name to gender
    }

    fun installVoices() {
        voiceNote = if (speechOut.openVoiceInstall()) "Stimmen in der Google-Sprachausgabe laden, danach hier „Status aktualisieren“."
        else "Die Google-Sprachausgabe lässt sich nicht öffnen (Android-Einstellungen → Sprachausgabe)."
    }

    fun downloadPack(tag: String) {
        if (!packs.isSupported) return
        fun set(state: String, progress: Int = 0) {
            packRows = packRows.map { if (it.tag == tag) it.copy(state = state, progress = progress) else it }
        }
        set("downloading")
        packNote = "Lade Sprachpaket $tag…"
        packs.download(
            tag,
            onProgress = { set("downloading", it) },
            onDone = { result ->
                result.onFailure {
                    set("available")
                    packNote = "Download fehlgeschlagen (${it.message})"
                }
                result.onSuccess { if (it == "installiert") packNote = "Sprachpaket $tag: $it" }
                refreshPacks()
            },
        )
        packs.openDownloadDialog(tag)
        pollPack(tag, System.currentTimeMillis() + 5 * 60_000)
    }

    /** Der Dienst meldet den Fortschritt oft nicht: regelmäßig nachsehen, bis das Paket da ist oder die Zeit abläuft. */
    private fun pollPack(tag: String, until: Long) {
        Handler(Looper.getMainLooper()).postDelayed({
            if (packRows.none { it.tag == tag && it.state == "downloading" }) return@postDelayed
            packs.check { result ->
                when {
                    result.getOrNull()?.installed?.contains(tag) == true -> {
                        packNote = "Sprachpaket $tag: installiert"
                        refreshPacks()
                    }
                    System.currentTimeMillis() < until -> pollPack(tag, until)
                    else -> {
                        packRows = packRows.map { if (it.tag == tag) it.copy(state = "available", progress = 0) else it }
                        packNote = "Sprachpaket $tag wurde nicht installiert (Internetverbindung prüfen, dann erneut laden)."
                        refreshPacks()
                    }
                }
            }
        }, 4000)
    }

    /** Womit die letzte Spracherkennung lief (für die Statuszeile). */
    private var speechMode = "offline"

    /** Liest einen Text vor, auch wenn "Antworten vorlesen" aus ist (der Nutzer hat ausdrücklich darum gebeten, z. B. "lies meine Nachrichten vor"). */
    private fun speakAlways(text: String) {
        if (docReading) return
        syncVoice() // das Vorlesen eines Buches kann die Stimmen umgestellt haben
        val spoken = Speech.spokenText(text)
        if (spoken.isNotEmpty()) speechOut.speak(spoken, languageTag()) { status = it }
    }

    private fun speak(reply: String) {
        if (docReading) return // ein Text wird gerade vorgelesen: die Antwort nicht dazwischenreden lassen
        syncVoice() // das Vorlesen eines Buches kann die Stimmen umgestellt haben
        val text = Speech.spokenText(reply)
        if (text.isNotEmpty()) speechOut.speak(text, languageTag()) { status = it }
    }

    private fun handle(event: ChatEvent) {
        when (event) {
            is ChatEvent.Status -> {
                status = event.text
                if (event.text.startsWith("Warte")) live = null
            }
            is ChatEvent.Live -> {
                live = event
                if (modelNotice != null && (event.content.isNotEmpty() || event.reasoning.isNotEmpty())) modelNotice = null // das Modell antwortet: der Hinweis hat sich erledigt
            }
            is ChatEvent.Added -> {
                if (event.message.role == "assistant") {
                    live = null
                    if (config.speakReplies) speak(event.message.content)
                    val segments = splitSegments(event.message.content)
                    triggerKeywords(
                        segments.filter { it.first == "text" }.joinToString(" ") { it.second }, "Antwort",
                        skip = segments.filter { it.first == "call" }.map { normalizeName(it.second.substringBefore(':')) }.toSet(),
                    )
                }
                messages += toUi(event.message)
                // Ergebnisse, die vorgelesen werden sollen (z. B. neue Nachrichten): "speak": true im Alias
                if (event.message.kind == TOOL_SHOWN && session.registry.tools[event.message.tool]?.speak == true) speakAlways(event.message.content)
            }
            is ChatEvent.Notice -> messages += UiMessage(
                when (event.kind) { NoticeKind.ERROR -> UiKind.ERROR; NoticeKind.TOOL -> UiKind.TOOL; NoticeKind.INFO -> UiKind.INFO },
                event.text,
            )
            is ChatEvent.OnPhone -> { // die Hinweiszeile zeigt den Grund; hier nur, wie lange das Laden dauert
                if (!localLlm.isLoaded(session.config)) modelNotice = loadNoticeText()
                updateContext()
            }
            is ChatEvent.RestoreInput -> if (input.isBlank()) input = event.text
            ChatEvent.Finished -> {}
        }
    }

    fun newChat() {
        if (streaming) return
        session.reset()
        storage.deleteChat(persona.id)
        Nudges.forget(getApplication(), persona.id) // ohne Gespräch meldet sich auch niemand
        renderHistory()
        status = "Bereit"
    }

    // --- Chats speichern, laden ---------------------------------------------------------------------------

    private fun saveChat() {
        if (persona.id.isEmpty()) return
        if (session.history.isEmpty()) storage.deleteChat(persona.id)
        else storage.saveChat(persona.id, ChatLog.toJson(session.history, persona.id, config.userName))
    }

    private fun restoreChat() {
        storage.loadChat(persona.id)?.let { input = session.load(it.messages) }
        renderHistory()
        takeNudges()
    }

    // --- Nudge me: der Companion meldet sich von selbst ----------------------------------------------------

    /** Ungelesene Nachrichten je Companion (Zahl in der Übersicht, dieselbe wie am App-Symbol). */
    var nudgeUnread by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    /** Holt die Nachrichten, die der offene Companion inzwischen von selbst geschrieben hat, in den Chat. Während einer Antwort oder im Rollenspiel warten sie. */
    private fun takeNudges() {
        Nudges.openPersona = if (roleplay == null) persona.id else ""
        if (!streaming && roleplay == null && persona.id.isNotEmpty()) {
            val texts = Nudges.take(getApplication(), persona.id)
            for (text in texts) {
                session.addNudge(text)
                messages += UiMessage(UiKind.ASSISTANT, text)
            }
            if (texts.isNotEmpty()) {
                saveChat()
                updateContext()
            }
        }
        nudgesSeen()
    }

    /** Nach jedem Seitenwechsel und jeder neuen Nachricht: Ist der offene Chat zu sehen, sind seine Nachrichten gelesen. */
    fun nudgesSeen() {
        Nudges.markSeen(getApplication())
        nudgeUnread = Nudges.load(getApplication()).unread
    }

    /** Eingeschaltet oder umgestellt: Die Wartezeit beginnt jetzt (sonst käme nach Wochen Pause sofort eine Nachricht), aber nur, wenn schon ein Gespräch läuft. */
    private fun nudgeChanged(id: String, before: Int, now: Int) {
        val context = getApplication<Application>()
        if (now > 0 && now != before) {
            val history = if (id == persona.id) session.history else storage.loadChat(id)?.messages.orEmpty()
            if (Nudge.started(history)) return Nudges.userWrote(context, id)
        }
        if (now != before) Nudges.schedule(context)
    }

    fun exportChat(): String = ChatLog.toJson(session.history, persona.id, config.userName)

    /** Lädt einen Chat aus JSON (auch aus der PC-App). Es wird nichts ausgeführt. Liefert eine Fehlermeldung oder null. */
    fun importChat(text: String): String? {
        if (streaming) return "Während der Antwort nicht möglich."
        val loaded = try {
            ChatLog.fromJson(text)
        } catch (e: ChatFileException) {
            return e.message
        }
        if (loaded.persona.isNotEmpty() && loaded.persona != persona.id && loaded.persona in personaIds) selectPersona(loaded.persona)
        input = session.load(loaded.messages)
        renderHistory()
        saveChat()
        status = "Chat geladen"
        return null
    }

    // --- Einstellungen ------------------------------------------------------------------------------------

    /**
     * Gibt einen Ordner für den Werkzeug-Server "files" frei (Systemdialog, nur Lesezugriff, keine Berechtigung "Zugriff auf alle Dateien").
     * Gilt sofort: Der Server fragt die Liste bei jedem Aufruf ab. Liefert einen Hinweis für den Nutzer.
     */
    fun shareFolder(tree: Uri): String {
        runCatching { getApplication<Application>().contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.onFailure {
            return tNow("Access to this folder cannot be kept: ${it.message}", "Der Zugriff auf diesen Ordner lässt sich nicht behalten: ${it.message}")
        }
        val text = tree.toString()
        if (text !in config.fileRoots) saveConfig(config.copy(fileRoots = config.fileRoots + text))
        return tNow("Shared for file access: ${SafFileNode.location(text)}", "Für den Dateizugriff freigegeben: ${SafFileNode.location(text)}")
    }

    /** Nimmt die Freigabe zurück (der Modellordner behält seinen eigenen Zugriff). */
    fun unshareFolder(tree: String) {
        saveConfig(config.copy(fileRoots = config.fileRoots - tree))
        if (tree != config.modelFolder) {
            runCatching { getApplication<Application>().contentResolver.releasePersistableUriPermission(Uri.parse(tree), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    /** Darf die App den freigegebenen Ordner noch lesen? (Der Nutzer kann den Zugriff in den Systemeinstellungen entziehen.) */
    fun folderAccessible(tree: String): Boolean =
        getApplication<Application>().contentResolver.persistedUriPermissions.any { it.uri.toString() == tree && it.isReadPermission }

    fun saveConfig(newConfig: Config) {
        config = newConfig.sanitize()
        MessageHub.enabled = config.catchMessages
        speechOut.rate = config.speechRate.toFloat()
        speechOut.piperNoise = config.piperNoise.toFloat() to config.piperNoiseW.toFloat()
        storage.saveConfig(config)
        DailyReminder.apply(getApplication(), config)
        session.config = effectiveConfig(config)
        updateContext()
        warmUp()
    }

    /** Zeigt die tägliche Nachricht sofort (Einstellungen: "Jetzt testen"). Liefert einen Hinweis für den Nutzer. */
    fun testReminder(): String =
        if (DailyReminder.show(getApplication())) "Nachricht gesendet." else "Benachrichtigungen sind nicht erlaubt (Berechtigung oder Systemeinstellung)."

    /** Modelldatei für die Ausführung auf dem Gerät übernehmen (URI aus dem Auswahldialog) und umschalten. */
    fun setLocalModel(uri: String, name: String) {
        saveConfig(config.copy(backend = BACKEND_LOCAL, localModel = uri, localModelName = name))
        status = "Modell: $name"
    }

    /** Modelle des Servers abfragen (für die Einstellungen); Fehlertext statt Ausnahme. Die Liste wird je Anbieter auf Chat-Modelle reduziert. */
    suspend fun fetchModels(url: String, key: String, caPem: String = ""): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val provider = Providers.forUrl(url)
            provider.cleanModels(ChatClient(url.trim().trimEnd('/'), key, OwnCa.client(OkHttpClient(), caPem), extraHeaders = provider.extraHeaders(key)).listModels())
        }
    }

    /** Der gemerkte Schlüssel eines Anbieters (jeder Anbieter hat seinen eigenen; er liegt bei den Geheimnissen, nicht in der Konfiguration). */
    fun providerKey(id: String): String = storage.secrets()["key-$id"].orEmpty()

    fun rememberProviderKey(id: String, key: String) {
        val all = storage.secrets()
        storage.saveSecrets(if (key.isBlank()) all - "key-$id" else all + ("key-$id" to key.trim()))
    }

    fun saveHuggingFaceToken(token: String) {
        val all = storage.secrets()
        storage.saveSecrets(if (token.isBlank()) all - "huggingface" else all + ("huggingface" to token.trim()))
    }

    fun hasHuggingFaceToken(): Boolean = storage.secrets()["huggingface"].isNullOrBlank().not()

    // --- Modelle und Ordner -----------------------------------------------------------------------------

    fun refreshModelFiles() {
        downloads.refreshLocal()
        updateFolderLabel()
    }

    private fun updateFolderLabel() {
        modelFolderChosen = folders.usingTree(config.modelFolder)
        modelFolderLabel = folders.modelStore(config.modelFolder).label
    }

    /** Nach einem Download: Listen neu lesen und das Modell nutzbar machen. */
    private fun modelInstalled(entry: app.aichatmcp.core.CatalogEntry?, fileName: String?) {
        refreshModelFiles()
        when (entry?.kind) {
            null, app.aichatmcp.core.ModelKind.CHAT -> {
                val name = fileName ?: entry!!.files.first().name
                val f = modelFiles.firstOrNull { it.name == name }
                if (f != null && (config.localModel.isEmpty() || !config.onboardingDone)) {
                    if (config.fallbackLocal && config.backend == BACKEND_SERVER) useAsFallback(f) else useModelFile(f)
                }
            }
            app.aichatmcp.core.ModelKind.WHISPER -> {
                whisperModels = storage.whisper.list()
                saveConfig(config.copy(speechEngine = app.aichatmcp.core.ENGINE_WHISPER, whisperModel = entry.folder))
            }
            app.aichatmcp.core.ModelKind.VISION -> {
                saveConfig(config.copy(visionModelName = entry.title, visionProjName = "mmproj.gguf"))
                visionVersion++
            }
            app.aichatmcp.core.ModelKind.PIPER -> piperVoices = storage.piper.list()
        }
    }

    fun finishOnboarding() = saveConfig(config.copy(onboardingDone = true))

    /** Eine Datei aus dem Modellordner als Modell auf dem Gerät wählen (ein Pfad oder eine content://-Adresse: llama.cpp liest beides). */
    fun useModelFile(file: StoredFile) = setLocalModel(file.ref, file.name)

    /** Eine Datei als Rückfall-Modell wählen: Der Server bleibt das Hauptmodell. */
    fun useAsFallback(file: StoredFile) = saveConfig(config.copy(localModel = file.ref, localModelName = file.name))

    fun isCurrentModel(file: StoredFile): Boolean = config.localModel == file.ref

    fun deleteModelFile(file: StoredFile) {
        if (isCurrentModel(file)) {
            localLlm.unload()
            saveConfig(config.copy(localModel = "", localModelName = ""))
        }
        downloads.deleteLocal(file.name)
    }

    /**
     * Neuer Modellordner (null = zurück zum app-eigenen Ordner). Der Nutzer hat ihn im Systemdialog gewählt; die App behält den Zugriff
     * (das ist keine Berechtigung "Zugriff auf alle Dateien"). Zeigt das gewählte Modell noch auf einen alten Dateipfad, den die App nicht mehr
     * lesen darf, und der neue Ordner enthält eine Datei gleichen Namens, folgt das Modell dorthin. Liefert einen Hinweis für den Nutzer.
     */
    fun setModelFolder(tree: Uri?): String {
        val resolver = getApplication<Application>().contentResolver
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (tree != null) {
            runCatching { resolver.takePersistableUriPermission(tree, flags) }.onFailure {
                return tNow("Access to this folder cannot be kept: ${it.message}", "Der Zugriff auf diesen Ordner lässt sich nicht behalten: ${it.message}")
            }
        }
        val previous = config.modelFolder
        val next = tree?.toString().orEmpty()
        saveConfig(config.copy(modelFolder = next))
        if (previous.isNotBlank() && previous != next) runCatching { resolver.releasePersistableUriPermission(Uri.parse(previous), flags) }
        updateFolderLabel()
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { downloads.listLocalNow() }
            downloads.setLocal(list)
            val current = config.localModel
            if (current.isNotEmpty() && !current.startsWith("content://") && !java.io.File(current).canRead()) {
                list.firstOrNull { it.name == java.io.File(current).name }?.let { saveConfig(config.copy(localModel = it.ref)); status = "Modell: ${it.name}" }
            }
        }
        return if (tree != null) tNow("Model folder: $modelFolderLabel", "Modellordner: $modelFolderLabel") else tNow("Models are stored in the app folder again.", "Modelle liegen wieder im App-Ordner.")
    }

    /**
     * Sichert alle Companions (Dateien .char im Unterordner companions) und Chats (Dateien .aichat im Unterordner chats) in einen vom Nutzer gewählten Ordner (ohne Berechtigung "Zugriff
     * auf alle Dateien": der Nutzer wählt den Ordner im Systemdialog für diese eine Aktion). Vorhandene Dateien dort werden ersetzt.
     */
    fun backupTo(tree: Uri, done: (String) -> Unit) {
        saveChat()
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) {
                runCatching {
                    val root = TreeStore(getApplication(), tree)
                    val personaTarget = root.sub("companions") ?: error("companions")
                    val chatTarget = root.sub("chats") ?: error("chats")
                    val p = app.aichatmcp.core.StoreCopy.copy(DirStore(storage.personasDir), personaTarget, onlyNewer = false) { isCompanionFile(it) }
                    val c = app.aichatmcp.core.StoreCopy.copy(DirStore(storage.chatsDir), chatTarget, onlyNewer = false) { it.endsWith(ChatLog.EXTENSION) || it.endsWith(".json") }
                    tNow("Saved $p companions and $c chats to ${root.label}.", "$p Companions und $c Chats gesichert nach ${root.label}.")
                }.getOrElse { tNow("Backup failed: ${it.message}", "Sicherung fehlgeschlagen: ${it.message}") }
            }
            done(message)
        }
    }

    /**
     * Holt Companions und Chats aus einem Sicherungsordner zurück (Unterordner `companions` und `chats`, sonst die Dateien im Ordner selbst, auch der
     * frühere Ordner AIChatMCP). Fehlendes wird ergänzt, Vorhandenes nur ersetzt, wenn die Datei im Ordner neuer ist; ungültige Companion-Dateien
     * werden übersprungen.
     */
    fun restoreFrom(tree: Uri, done: (String) -> Unit) {
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) {
                runCatching {
                    val root = TreeStore(getApplication(), tree)
                    val personaSource = root.sub("companions", create = false) ?: root
                    val chatSource = root.sub("chats", create = false)
                    val personaLocal = DirStore(storage.personasDir)
                    val have = personaLocal.list().associateBy { it.name }
                    var p = 0
                    for (f in personaSource.list()) {
                        if (!isCompanionFile(f.name)) continue
                        val old = have[f.name]
                        if (old != null && f.modified <= old.modified) continue
                        val bytes = personaSource.read(f.name)?.use { it.readBytes() } ?: continue
                        if (Persona.parseCompanion(bytes.toString(Charsets.UTF_8), Persona.slugify(companionId(f.name))).isFailure) continue
                        personaLocal.write(f.name).use { it.write(bytes) }
                        p++
                    }
                    val c = app.aichatmcp.core.StoreCopy.copy(chatSource ?: root, DirStore(storage.chatsDir), onlyNewer = true) {
                        it.endsWith(ChatLog.EXTENSION) || (chatSource != null && it.endsWith(".json"))
                    }
                    p to c
                }
            }
            message.onSuccess { (p, c) ->
                refreshPersonas()
                if (!streaming) {
                    val id = config.persona.takeIf { it in personaIds } ?: personaIds.firstOrNull().orEmpty()
                    persona = storage.personas.load(id)
                    syncVoice()
                    session.persona = persona
                    session.reset()
                    restoreChat()
                }
                avatarVersion++
                done(tNow("Restored $p companions and $c chats.", "$p Companions und $c Chats zurückgeholt."))
            }
            message.onFailure { done(tNow("Restore failed: ${it.message}", "Wiederherstellen fehlgeschlagen: ${it.message}")) }
        }
    }

    // --- Companions ---------------------------------------------------------------------------------------

    // --- Rollenspiel mit Buchvorlage ----------------------------------------------------------------------------

    var roleplay by mutableStateOf<RoleplayRun?>(null)
        private set

    private var userStopped = false

    /** Filtert die Namenskandidaten eines Buches mit dem Modell (nur Personennamen); ohne Modell oder bei einem Fehler die häufigsten Kandidaten. */
    suspend fun detectCast(candidates: List<String>): List<String> {
        if (candidates.isEmpty()) return candidates
        val answer = askModel(BookCast.filterPrompt(candidates, persona.isGerman()), 120, 0.2)
        return (answer?.let { BookCast.parseNames(it, candidates) }.orEmpty()).ifEmpty { candidates.take(8) }
    }

    /** Die Einstellungen für eine Modellwahl: "" = wie im Chat, "local" = auf dem Handy, "server" = das externe Modell (gleiche Wahl wie "Modelle für das Buch"). */
    private fun configFor(choice: String) = when (choice) {
        "local" -> config.copy(backend = BACKEND_LOCAL)
        "server" -> config.copy(backend = BACKEND_SERVER)
        else -> config
    }

    /**
     * Eine einzelne Anfrage an das gewählte Modell außerhalb des Chat-Verlaufs (Namen prüfen, Entscheidungen vorschlagen); null bei Fehler oder ohne Modell.
     * Fehlt der Server, antwortet das Handy, sofern [phoneMayHelp] und die Anfrage in dessen Fenster passt.
     */
    private suspend fun askModel(
        prompt: List<WireMessage>, maxTokens: Int, temperature: Double, choice: String = "", cancel: CancelToken = CancelToken(), phoneMayHelp: Boolean = true,
        onError: (String) -> Unit = {},
    ): String? {
        val cfg = effectiveConfig(configFor(choice))
        if (cfg.backend == BACKEND_LOCAL && cfg.localModel.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val backend = if (phoneMayHelp) fallback.state.backend(cfg, fallback::plain) else fallback.plain(cfg)
                val splitter = ThinkSplitter()
                val out = StringBuilder()
                backend.streamChat(cfg.model, prompt, temperature, maxTokens, emptyList(), cancel, emptyMap()).collect { event ->
                    if (event is StreamEvent.Content) splitter.feed(event.text).filter { !it.reasoning }.forEach { out.append(it.text) }
                }
                out.toString()
            }.onFailure { onError(it.message.orEmpty()) }.getOrNull()
        }
    }

    /** Startet das Rollenspiel mit der geladenen Datei; [player] leer = der Ich-Erzähler. Der bisherige Chat des Companions bleibt erhalten. */
    fun startRoleplay(doc: PendingDoc, player: String, firstPerson: Boolean, solo: Boolean = false, characters: List<String> = emptyList()) {
        if (streaming || startingGame) return
        // Ein Ich-Erzähler hat im Buch einen Namen: die Spielerfigur soll so heißen (und nicht wie der Nutzer); er wird einmal erfragt und gemerkt
        if (solo && firstPerson && player.isBlank()) {
            startingGame = true
            viewModelScope.launch {
                try {
                    startRoleplayWith(doc, player, firstPerson, solo, characters, narratorFor(doc, characters))
                } finally {
                    startingGame = false
                }
            }
            return
        }
        startRoleplayWith(doc, player, firstPerson, solo, characters, "")
    }

    private var startingGame = false

    /** Der Name des Ich-Erzählers: aus dem Spielbuch, aus dem Gedächtnis der App oder vom Modell erfragt (nur Namen aus der Liste der Figuren); leer, wenn er nicht bekannt ist. */
    private suspend fun narratorFor(doc: PendingDoc, characters: List<String>): String {
        val key = Summaries.key(doc.name, doc.text)
        storage.loadGamebook(key)?.narrator?.takeIf { it.isNotBlank() }?.let { return it }
        val prefs = getApplication<Application>().getSharedPreferences("narrators", android.content.Context.MODE_PRIVATE)
        prefs.getString(key, "")?.takeIf { it.isNotBlank() }?.let { return it }
        val names = characters.ifEmpty { withContext(Dispatchers.Default) { BookCast.candidates(doc.text, 12) } }
        if (names.isEmpty()) return ""
        status = tNow("Looking for the narrator's name…", "Suche den Namen der Erzählerin oder des Erzählers…")
        val sample = withContext(Dispatchers.Default) { storyScenesOf(doc).take(2).joinToString("\n\n") { it.text } }
        val name = askModel(BookCast.narratorPrompt(sample, names), 16, 0.0, summaryChoice())?.let { BookCast.parseNarrator(it, names) }.orEmpty()
        status = "Bereit"
        if (name.isNotEmpty()) {
            runCatching { prefs.edit().putString(key, name).apply() }
            storage.loadGamebook(key)?.let { runCatching { storage.saveGamebook(it.copy(narrator = name)) } }
        }
        return name
    }

    /** Wie die Spielerfigur im Chat heißt: im Spiel der Name aus dem Buch (der Ich-Erzähler: sein Name oder "Ich"), sonst der Name des Nutzers. */
    val playerLabel: String
        get() = roleplay?.let { run -> run.setup.hero.ifBlank { if (run.setup.german) "Ich" else "I" } } ?: config.userName

    private fun startRoleplayWith(doc: PendingDoc, player: String, firstPerson: Boolean, solo: Boolean, characters: List<String>, narrator: String) {
        if (streaming) return
        // Ein fertig vorbereitetes Spielbuch (auch ein eingelesenes, von Hand geändertes) hat Vorrang: Zusammenfassungen und Entscheidungen sind schon da
        val key = Summaries.key(doc.name, doc.text)
        // ein Spielbuch mit Notlösungen (Karten, bei denen das Modell das Format nicht einhielt) wird nicht benutzt: die Zusammenfassung je Szene beim Spielen ist besser als der Anfang des Buchtextes
        val prepared = if (solo) storage.loadGamebook(key)?.takeIf { Gamebooks.playable(it) && Gamebooks.roughScenes(it) == 0 } else null
        if (prepared != null) {
            dismissDoc()
            // mit dem Buchtext (dieselbe Zerlegung wie bei der Vorbereitung): Auszug im Prompt und Modus "Originaltext" sind möglich
            val text = storyScenesOf(doc).takeIf { Gamebooks.compatible(prepared, it) }
            startGamebook(prepared, player, firstPerson, characters.ifEmpty { prepared.characters }, narrator.ifBlank { prepared.narrator }, text, config.soloText == "book")
            return
        }
        // Ohne Vorbereitung: kurze Szenen wie die Teile der Zusammenfassung (gleiche Zerlegung); sonst Szenen zu etwa 3000 Zeichen
        val scenes = if (solo) Summaries.scenes(doc.text) else BookScenes.split(doc.text)
        if (scenes.isEmpty()) {
            status = tNow("No text found in the file.", "Kein Text in der Datei gefunden.")
            return
        }
        saveChat()
        val returnTo = roleplay?.returnTo ?: persona.id
        val cache = if (solo) storage.loadSummary(key) else null
        val setup = RoleplaySetup(
            doc.name.substringBeforeLast('.'), scenes, player, firstPerson, persona.isGerman(),
            solo = solo, scenesPerDay = config.soloScenesPerDay, known = characters.filter { it != player },
            mode = DecisionMode.parse(config.soloMode), summaryKey = if (solo) key else "",
            plots = cache?.parts?.filterValues { it.isNotBlank() }?.filterKeys { it in scenes.indices }.orEmpty(),
            skip = if (solo) Gamebooks.frontMatter(scenes) else emptySet(), // Titelseite, Copyright, Danksagung gehören nicht zur Geschichte
            narrator = narrator, verbatim = solo && config.soloText == "book", source = true,
        )
        dismissDoc()
        beginGame(setup, returnTo)
    }

    /** Spielt ein vorbereitetes Spielbuch (aus dem Buch erzeugt oder eingelesen): ohne Buchtext, mit fertigen Zusammenfassungen und Entscheidungen. */
    fun startGamebook(
        book: Gamebook, player: String, firstPerson: Boolean, characters: List<String> = book.characters,
        narrator: String = book.narrator,
        /** Der Text der Szenen aus dem Buch (gleiche Zerlegung wie das Spielbuch); null = nur die Zusammenfassungen (ein geladenes Spielbuch ohne Buch). */
        text: List<Scene>? = null, verbatim: Boolean = false,
    ) {
        if (streaming) return
        saveChat()
        val returnTo = roleplay?.returnTo ?: persona.id
        val setup = RoleplaySetup(
            book.title, text ?: book.sceneList(), player, firstPerson, book.language.startsWith("Deu", ignoreCase = true),
            solo = true, scenesPerDay = config.soloScenesPerDay, known = characters.filter { it != player },
            mode = DecisionMode.parse(config.soloMode), plots = book.plots(), threads = book.threads(), book = book,
            narrator = narrator, verbatim = verbatim && text != null, source = text != null,
        )
        loadedGamebook = null
        beginGame(setup, returnTo)
    }

    /** Stimme des Erzählers im Spiel: nach dem Geschlecht der Spielerfigur (Ich-Erzähler oder gewählte Figur); unklar = Erzählerstimme, das Modell klärt es im Hintergrund. */
    private fun startHero(setup: RoleplaySetup) {
        val hero = setup.hero
        val text = setup.scenes.joinToString(" ") { it.text }.take(300_000)
        heroGender = if (hero.isBlank()) null else Genders.ofCharacter(hero, text)
        if (heroGender == null && hero.isNotBlank()) {
            val context = GenderGuess.sample(hero, text)
            viewModelScope.launch {
                val g = askGender("book:${setup.title}:$hero", hero, context)
                if (g != null && roleplay?.setup?.hero == hero) { heroGender = g; syncVoice() }
            }
        }
    }

    /** Beginnt ein Spiel mit [setup] von vorn (auch für "Noch einmal" nach einem Spielende). */
    private fun beginGame(setup: RoleplaySetup, returnTo: String) {
        startHero(setup)
        val start = setup.scenes.indices.firstOrNull { it !in setup.skip } ?: 0
        roleplay = RoleplayRun(setup, start, 0, returnTo, played = setup.skip + start)
        applyRoleplayPersona()
        session.reset()
        storage.deleteChat("roleplay") // ein neues Spiel beginnt immer von vorn
        renderHistory()
        val scenes = setup.scenes
        val total = scenes.size - setup.skip.size
        messages += UiMessage(UiKind.INFO, tNow("Role play: ${scenes[start].title} (scene 1/$total)", "Rollenspiel: ${scenes[start].title} (Szene 1/$total)"))
        if (setup.solo && setup.verbatim) { // Originaltext: keine Anfrage an das Modell, die erste Szene steht im Wortlaut im Chat
            val begin = if (setup.german) "(Das Spiel beginnt.)" else "(The game begins.)"
            session.addUser(begin)
            messages += UiMessage(UiKind.USER, begin)
            showBookScene(start)
            return
        }
        input = if (setup.german) "(Das Spiel beginnt. Beschreibe die erste Szene und was meine Figur gerade sieht und hört.)" else "(The game begins. Describe the first scene and what my character sees and hears.)"
        if (setup.solo) sendWhenPlotReady(start) else send()
    }

    /**
     * Modus "Originaltext": Zeigt den Text der Szene [index] ungekürzt als Antwort des Erzählers, liest ihn vor (nur mit "Antworten vorlesen", wie jede Antwort)
     * und bietet danach die Entscheidungen an. Folgt er auf die kurze Folge einer Abweichung, wird er an diese Antwort angehängt (der Verlauf bleibt abwechselnd Nutzer/Assistent).
     */
    private fun showBookScene(index: Int) {
        val run = roleplay ?: return
        val text = run.setup.scenes.getOrNull(index)?.text?.trim().orEmpty()
        if (text.isNotEmpty()) {
            val last = session.history.lastOrNull()
            if (last != null && last.role == "assistant" && !last.isTool) session.history[session.history.lastIndex] = last.copy(content = last.content + "\n\n" + text)
            else session.addAssistant(text)
            messages += UiMessage(UiKind.ASSISTANT, text)
            speechOut.stop()
            // gelesen wird wie bei jeder Antwort nur mit eingeschaltetem "Antworten vorlesen"; sonst steht der Text nur im Chat
            syncVoice()
            if (config.speakReplies && !docReading) Speech.spokenText(text).takeIf { it.isNotEmpty() }?.let { speechOut.speak(it, languageTag(), speechOut.voice) { status = it } }
        }
        saveChat()
        updateContext()
        applyRoleplayPersona()
        val r = roleplay ?: return
        if (r.solo.end != null) return
        if (Solo.candidates(r.setup.scenes.size, r.played, 1).isEmpty()) finishGame(SoloEnd.WON) else requestDecisions()
    }

    /**
     * Solo-Abenteuer: Die Szene [index] wird nicht im Wortlaut gespielt, sondern aus ihrer Zusammenfassung erzählt. Gibt es sie noch nicht (weder aus dem
     * Vorleser noch von früher), fragt die App das Modell für die Planung (wie bei der Zusammenfassung des Buches) und merkt sie sich im Zwischenspeicher.
     * Schlägt das fehl, gilt der Anfang des Originaltextes.
     */
    private val plotLock = kotlinx.coroutines.sync.Mutex()

    private suspend fun ensurePlot(index: Int) = plotLock.withLock { ensurePlotLocked(index) }

    private suspend fun ensurePlotLocked(index: Int) {
        val setup = roleplay?.setup ?: return
        if (!setup.solo || index !in setup.scenes.indices || setup.hasPlot(index)) return
        val cached = setup.summaryKey.takeIf { it.isNotEmpty() }?.let { storage.loadSummary(it) }
        var plot = cached?.parts?.get(index)?.takeIf { it.isNotBlank() }
        if (plot == null) {
            status = tNow("Summarizing the scene…", "Fasse die Szene zusammen…")
            val scene = setup.scenes[index]
            val answer = askModel(Summaries.partPrompt(BookPart(scene.title, scene.text), if (setup.german) "Deutsch" else "English"), 250, 0.3, summaryChoice())
            plot = answer?.let(Summaries::clean)?.takeIf { it.isNotBlank() }
            if (plot != null && setup.summaryKey.isNotEmpty()) {
                val data = cached ?: storage.loadSummary(setup.summaryKey) ?: SummaryData(key = setup.summaryKey)
                runCatching { storage.saveSummary(data.copy(parts = data.parts + (index to plot))) }
            }
        }
        val current = roleplay ?: return
        if (current.setup.id != setup.id) return // inzwischen beendet oder neu gestartet
        roleplay = current.copy(setup = current.setup.copy(plots = current.setup.plots + (index to plot.orEmpty())))
        applyRoleplayPersona()
    }

    // --- Spielbuch vorbereiten ----------------------------------------------------------------------------------

    var prepBusy by mutableStateOf(false)
        private set
    var prepDone by mutableStateOf(0)
        private set
    var prepTotal by mutableStateOf(0)
        private set
    var prepWhat by mutableStateOf("")
        private set
    var prepError by mutableStateOf("")
        private set

    /** Geschätzte Restzeit der laufenden Vorbereitung in Sekunden; -1 = noch keine Messung. */
    var prepRemainingSec by mutableStateOf(-1L)
        private set
    private var prepJob: Job? = null
    private val prepTimes = mutableListOf<Long>()

    /** Wo das Buch zuletzt geladen wurde (Adresse der Datei): Dort öffnen sich die Dialoge zum Speichern und Laden eines Spielbuchs, damit es neben dem Buch liegt. */
    var bookLocation by mutableStateOf(runCatching { getApplication<Application>().getSharedPreferences("gamebook_timing", android.content.Context.MODE_PRIVATE).getString("book_uri", "").orEmpty() }.getOrDefault(""))
        private set

    private fun rememberBookLocation(uri: String) {
        bookLocation = uri
        runCatching { timingPrefs().edit().putString("book_uri", uri).apply() }
    }

    /** Ein von Hand geladenes Spielbuch (JSON), mit dem ohne Buchtext gespielt werden kann. */
    var loadedGamebook by mutableStateOf<Gamebook?>(null)
        private set

    private fun timingPrefs() = getApplication<Application>().getSharedPreferences("gamebook_timing", android.content.Context.MODE_PRIVATE)

    /** Schlüssel der Zeitmessung: Modell, das für die Vorbereitung verwendet wird. */
    private fun gamebookTimingKey(): String {
        val cfg = effectiveConfig(configFor(summaryChoice()))
        return if (cfg.backend == BACKEND_LOCAL) "local:${cfg.localModel}" else "server:${cfg.model}"
    }

    /** Wie lange die Vorbereitung je Anfrage zuletzt gedauert hat (Wanduhr: mit den gleichzeitigen Anfragen verrechnet, in Sekunden) mit dem gewählten Modell; null = noch nie gemessen. */
    fun gamebookSecondsPerRequest(): Double? = runCatching { timingPrefs().getFloat(gamebookTimingKey() + ":p$gamebookParallel", -1f).toDouble() }.getOrNull()?.takeIf { it > 0 }

    /** Läuft die Vorbereitung auf dem Handy (dann bringen gleichzeitige Anfragen nichts)? */
    fun gamebookIsLocal(): Boolean = effectiveConfig(configFor(summaryChoice())).backend == BACKEND_LOCAL

    /** Wie viele Anfragen die Vorbereitung gleichzeitig stellt (1 bis 4); beim ersten Mal 3 für ein externes Modell, 1 auf dem Handy. */
    var gamebookParallel by mutableStateOf(
        runCatching { getApplication<Application>().getSharedPreferences("gamebook_timing", android.content.Context.MODE_PRIVATE).getInt("parallel", 0) }.getOrDefault(0).let { saved ->
            if (saved in 1..4) saved else 0
        },
    )
        private set

    fun chooseGamebookParallel(n: Int) {
        gamebookParallel = n.coerceIn(1, 4)
        runCatching { timingPrefs().edit().putInt("parallel", gamebookParallel).apply() }
    }

    /** Die gewählte Zahl gleichzeitiger Anfragen; ohne Wahl 1: Beantwortet der Server sie nacheinander (LM Studio), wird es mit mehr nicht schneller. */
    private fun effectiveParallel(): Int = if (gamebookParallel in 1..4) gamebookParallel else 1

    /** Die Szenen der Geschichte je Buch (ohne Vor- und Nachspann), nur einmal berechnet: das Zerlegen eines ganzen Buches ist nicht billig. */
    private val storyCache = HashMap<String, List<Scene>>()

    private fun storyScenesOf(doc: PendingDoc): List<Scene> = synchronized(storyCache) {
        storyCache.getOrPut(Summaries.key(doc.name, doc.text)) { Gamebooks.storyScenes(Summaries.scenes(doc.text)) }
    }

    /** Wie weit die Vorbereitung des Spielbuchs zu [doc] ist (liest den Speicher; nicht im Hauptthread aufrufen: kann bei großen Büchern dauern). */
    fun gamebookState(doc: PendingDoc): GamebookState {
        val key = Summaries.key(doc.name, doc.text)
        val scenes = storyScenesOf(doc)
        val stored = storage.loadGamebook(key)
        // Karten mit erfundenen Personen (Name mit Anrede, der im Text nicht vorkommt) gelten als offen: die nächste Vorbereitung erzeugt sie neu
        val suspects = stored?.let { Gamebooks.suspect(it, scenes) }.orEmpty()
        if (stored != null && Gamebooks.ready(stored) && suspects.isEmpty()) return GamebookState(stored.scenes.size, 0, Gamebooks.threadNames(stored), stored)
        val start = stored?.takeIf { Gamebooks.compatible(it, scenes) }
        val requests = start?.let { Gamebooks.requests(it, scenes) } ?: (scenes.size + Gamebooks.batches(scenes.size))
        return GamebookState(scenes.size, requests, emptyList(), null)
    }

    /**
     * Bereitet das Spielbuch vor: je Szene Zusammenfassung, Ort und die Entscheidungen (Handlung, Risiko, Umweg), dazu die Handlungsstränge, und legt es im Speicher ab
     * (JSON, auch zum Speichern und Einlesen). Das Spiel braucht danach keinen Modellaufruf für Entscheidungen mehr. Läuft im Hintergrund mit dem Modell für die Planung;
     * Abbruch und Fehler kosten nichts, ein neuer Lauf macht dort weiter.
     */
    fun prepareGamebook(doc: PendingDoc) {
        if (prepBusy || streaming) return
        val key = Summaries.key(doc.name, doc.text)
        val language = if (persona.isGerman()) "Deutsch" else "English"
        val parallel = effectiveParallel()
        prepBusy = true
        prepError = ""
        prepDone = 0
        prepTotal = 0
        prepWhat = ""
        prepRemainingSec = -1
        prepTimes.clear()
        syncKeepAlive()
        prepJob = viewModelScope.launch {
            var workStart = 0L
            try {
                // Zerlegen und Namen suchen (bei einem langen Buch ein paar Sekunden) nicht im Hauptthread; die Anzeige sagt dabei, was passiert
                val (scenes, start) = withContext(Dispatchers.Default) {
                    val story = storyScenesOf(doc)
                    val stored = storage.loadGamebook(key)
                    // Ich-Form und Namen werden bei jedem Lauf neu bestimmt (die Erkennung wurde verbessert; ein älteres Spielbuch hatte falsche Werte)
                    val first = BookCast.firstPerson(doc.text)
                    val cast = BookCast.candidates(doc.text, 12)
                    story to (stored?.takeIf { Gamebooks.compatible(it, story) }?.copy(firstPerson = first, characters = cast)
                        ?: Gamebooks.skeleton(story, doc.name.substringBeforeLast('.'), language, key, first, cast))
                }
                if (scenes.isEmpty()) return@launch
                prepTotal = Gamebooks.requests(start, scenes).coerceAtLeast(1)
                workStart = System.nanoTime()
                Gamebooks.prepare(
                    scenes, start,
                    ask = { prompt, max ->
                        val t0 = System.nanoTime()
                        val answer = askModel(prompt, max, 0.3, summaryChoice(), phoneMayHelp = false) // Hunderte Anfragen: nicht unbemerkt auf dem Handy
                        if (answer != null) prepTimes += (System.nanoTime() - t0) / 1_000_000
                        answer
                    },
                    onProgress = { d, t, w ->
                        prepDone = d; prepTotal = t; prepWhat = w
                        // Restzeit nach dem tatsächlichen Tempo (Wanduhr), damit gleichzeitige Anfragen mitzählen
                        prepRemainingSec = if (d <= 0) -1 else ((t - d) * ((System.nanoTime() - workStart) / 1_000_000_000.0) / d).toLong()
                    },
                    onData = { b -> runCatching { storage.saveGamebook(b) } },
                    parallel = parallel,
                )
                // fertig: das Spielbuch liegt als *.game im Ordner Documents/AIChatMCP/books (eine ältere Datei mit demselben Namen wird ersetzt)
                storage.loadGamebook(key)?.takeIf { Gamebooks.ready(it) }?.let { saveGamebookFile(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SummaryException) {
                prepError = e.message.orEmpty()
            } catch (e: Throwable) {
                prepError = e.message ?: e::class.simpleName.orEmpty()
            } finally {
                // gemessen wird die Wanduhr je Anfrage (mit gleichzeitigen Anfragen), getrennt nach Modell und Zahl der gleichzeitigen Anfragen
                if (workStart != 0L && prepDone >= 2) runCatching { timingPrefs().edit().putFloat(gamebookTimingKey() + ":p$parallel", (((System.nanoTime() - workStart) / 1_000_000_000.0) / prepDone).toFloat()).apply() }
                prepBusy = false
                prepWhat = ""
                prepRemainingSec = -1
                syncKeepAlive()
            }
        }
    }

    fun cancelGamebook() {
        prepJob?.cancel()
        prepError = tNow("Stopped. What is done is kept.", "Angehalten. Was fertig ist, bleibt erhalten.")
    }

    /** Das gespeicherte Spielbuch zu [doc] als JSON (zum Speichern in eine Datei); null, wenn es keins gibt. */
    fun gamebookJson(doc: PendingDoc): String? = storage.loadGamebook(Summaries.key(doc.name, doc.text))?.let(Gamebooks::toJson)

    /** Das Spielbuch, das gerade zur Auswahl steht (geladenes oder das zum Buch gespeicherte), als JSON. */
    fun gamebookJson(book: Gamebook): String = Gamebooks.toJson(book)

    /**
     * Liest ein Spielbuch aus einer JSON-Datei (auch von Hand geändert) ein, speichert es unter seinem Schlüssel (ersetzt das gespeicherte zu diesem Buch) und macht es
     * zum geladenen Spielbuch. Gibt die Meldung für den Nutzer zurück.
     */
    fun importGamebook(text: String): String {
        val parsed = Gamebooks.parse(text) ?: return tNow("This is not a game book file.", "Das ist keine Spielbuch-Datei.")
        val book = if (parsed.key.isBlank()) parsed.copy(key = Summaries.key(parsed.title, parsed.scenes.size.toString() + parsed.scenes.first().plot.take(80))) else parsed
        runCatching { storage.saveGamebook(book) }.onFailure { return tNow("Saving failed: ${it.message}", "Speichern fehlgeschlagen: ${it.message}") }
        loadedGamebook = book
        saveGamebookFile(book) // immer in den Ordner books legen und ersetzen
        return tNow("Game book “${book.title}” loaded (${book.scenes.size} scenes).", "Spielbuch „${book.title}“ geladen (${book.scenes.size} Szenen).")
    }

    // --- Spielbücher (*.game) und gespeicherte Spiele (*.savegame) im Ordner Documents/AIChatMCP/books -------------------------------

    private val bookFiles = BookFiles(getApplication())

    /** Wie der Ordner für den Nutzer heißt. */
    val bookFolder: String get() = bookFiles.label

    /** Die Dateien im Ordner (Spielbücher und gespeicherte Spiele, neueste zuerst). */
    var bookEntries by mutableStateOf<List<BookFiles.Entry>>(emptyList())
        private set

    /** Meldung zum letzten Speichern oder Laden einer Datei (für die Anzeige im Bildschirm "Buch spielen"). */
    var fileNote by mutableStateOf("")

    private var gamebooksExported = false

    fun refreshBookFiles() {
        viewModelScope.launch {
            bookEntries = withContext(Dispatchers.IO) {
                // Einmal je Start: vorbereitete Spielbücher aus dem internen Speicher, die noch nicht als *.game im Ordner liegen, dort ablegen (eine vorhandene Datei bleibt, sie kann von Hand geändert sein)
                if (!gamebooksExported) {
                    gamebooksExported = true
                    val have = bookFiles.list().map { it.name.lowercase() }.toSet()
                    for (book in storage.allGamebooks()) {
                        val name = BookFileNames.gameName(book.title)
                        if (Gamebooks.playable(book) && name.lowercase() !in have) bookFiles.save(name, Gamebooks.toJson(book))
                    }
                }
                bookFiles.list()
            }
        }
    }

    /** Legt das Spielbuch als `*.game` im Ordner ab und ersetzt die gleichnamige Datei. Gibt die Meldung für den Nutzer zurück. */
    fun saveGamebookFile(book: Gamebook): String {
        val name = BookFileNames.gameName(book.title)
        val ok = bookFiles.save(name, Gamebooks.toJson(book)) != null
        refreshBookFiles()
        fileNote = if (ok) tNow("Saved: ${bookFiles.label}/$name", "Gespeichert: ${bookFiles.label}/$name") else tNow("Saving the game book failed.", "Das Spielbuch konnte nicht gespeichert werden.")
        return fileNote
    }

    /** "Spielbuch speichern": das Spielbuch zum geladenen Buch (oder das geladene Spielbuch) sofort in den Ordner legen. */
    fun saveGamebookFile(doc: PendingDoc?): String {
        val book = loadedGamebook ?: doc?.let { storage.loadGamebook(Summaries.key(it.name, it.text)) }
            ?: return tNow("There is no game book yet.", "Es gibt noch kein Spielbuch.").also { fileNote = it }
        return saveGamebookFile(book)
    }

    /**
     * Öffnet eine Datei des Spiels: ein gespeichertes Spiel (`*.savegame`) wird fortgesetzt, ein Spielbuch (`*.game`, auch das ältere `*.json`) geladen.
     * Gibt die Meldung zurück; [onStarted] läuft, wenn ein Spiel fortgesetzt wurde (die Oberfläche wechselt dann zum Chat).
     */
    fun openGameFile(text: String, onStarted: () -> Unit = {}): String {
        val message = if (SaveGame.isSaveGame(text)) {
            val save = SaveGame.parse(text) ?: return tNow("This saved game cannot be read.", "Dieses gespeicherte Spiel ist nicht lesbar.").also { fileNote = it }
            restoreSaveGame(save).also { if (roleplay?.setup?.title == save.setup.title) onStarted() }
        } else importGamebook(text)
        fileNote = message
        return message
    }

    fun openBookEntry(entry: BookFiles.Entry, onStarted: () -> Unit = {}): String {
        val text = bookFiles.read(entry.uri) ?: return tNow("The file cannot be read.", "Die Datei lässt sich nicht lesen.").also { fileNote = it }
        return openGameFile(text, onStarted)
    }

    private var lastAutoSave = 0L

    private fun currentSaveGame(): SaveGame? {
        val run = roleplay ?: return null
        return SaveGame(
            title = run.setup.title, savedAt = System.currentTimeMillis(), setup = SavedSetup.of(run.setup),
            run = SavedRun(
                run.sceneIndex, run.turns, run.closing, SavedSolo.of(run.solo), run.decisions.map { SavedDecision.of(it) }, run.played.toList(), run.order,
                run.answered.map { SavedDecision.of(it) }, run.chosen, run.outcome,
            ),
            chat = ChatLog.toJson(session.history, persona.id, config.userName),
        )
    }

    /** Speichert das laufende Spiel als `*.savegame` im Ordner (ersetzt die gleichnamige Datei). Gibt die Meldung zurück. */
    fun saveGame(): String {
        val save = currentSaveGame() ?: return tNow("No game is running.", "Es läuft kein Spiel.").also { fileNote = it }
        val name = SaveGame.fileName(save.title)
        val ok = bookFiles.save(name, SaveGame.toJson(save)) != null
        refreshBookFiles()
        fileNote = if (ok) tNow("Game saved: ${bookFiles.label}/$name", "Spiel gespeichert: ${bookFiles.label}/$name") else tNow("Saving the game failed.", "Das Spiel konnte nicht gespeichert werden.")
        status = fileNote
        return fileNote
    }

    /** Sichert das Spiel zwischendurch (sobald nach einer Szene die Entscheidungen angeboten werden); im Hintergrund, ohne Meldung. */
    private fun autoSaveGame() {
        val save = currentSaveGame() ?: return
        lastAutoSave = System.currentTimeMillis()
        val json = SaveGame.toJson(save)
        viewModelScope.launch(Dispatchers.IO) { bookFiles.save(SaveGame.fileName(save.title), json) }
    }

    /** Setzt ein gespeichertes Spiel fort: Szenen, Spielbuch, Spielstand, Entscheidungen und Chat kommen aus der Datei. */
    private fun restoreSaveGame(save: SaveGame): String {
        if (streaming) return tNow("Not possible while the model is answering.", "Während der Antwort nicht möglich.")
        saveChat()
        val setup = save.setup.toSetup()
        val r = save.run
        val returnTo = roleplay?.returnTo ?: persona.id
        val index = r.sceneIndex.coerceIn(0, setup.scenes.lastIndex)
        startHero(setup)
        roleplay = RoleplayRun(
            setup, index, r.turns, returnTo, r.closing, r.solo.toState(), r.decisions.map { it.toDecision() }, false, r.outcome,
            r.played.toSet().ifEmpty { setOf(index) }, r.order, r.answered.map { it.toDecision() }, r.chosen,
        )
        applyRoleplayPersona()
        session.reset()
        val loaded = runCatching { ChatLog.fromJson(save.chat) }.getOrNull()
        if (loaded != null) session.load(loaded.messages)
        renderHistory()
        saveChat()
        updateContext()
        // wurde mitten in der Wahl gespeichert (keine Entscheidungen, Spiel nicht zu Ende), fragt die App sie noch einmal ab
        val run = roleplay
        if (run != null && run.solo.end == null && run.decisions.isEmpty() && run.setup.solo) requestDecisions()
        return tNow("Game “${setup.title}” continues at scene ${roleplay?.sceneNumber ?: 1}.", "Spiel „${setup.title}“ geht bei Szene ${roleplay?.sceneNumber ?: 1} weiter.")
    }

    fun closeLoadedGamebook() {
        loadedGamebook = null
    }

    /** Erst die Handlung der Szene [index] besorgen, dann die vorbereitete Eingabe senden. */
    private fun sendWhenPlotReady(index: Int) {
        val id = roleplay?.setup?.id ?: return
        viewModelScope.launch {
            ensurePlot(index)
            if (roleplay?.setup?.id == id) send()
        }
    }

    /** Nach einem Spielende (Tod, verlorene Geschichte, Ende des Buches): dasselbe Buch mit derselben Figur noch einmal. */
    fun restartGame() {
        val run = roleplay ?: return
        if (streaming) return
        beginGame(run.setup, run.returnTo)
    }

    private fun applyRoleplayPersona() {
        val run = roleplay ?: return
        // Das Bild des Spielleiters ist das Kopfbild von "Play a book" (mitgelieferte Datei, kein Companion)
        val host = heroPersona(HERO_PLAY)
        // die Szene davor (nur wenn sie zur Geschichte gehört): ihre Zusammenfassung und der Ort der Spielerfigur stehen im Prompt
        val order = run.played.toList()
        val previous = if (order.lastOrNull() == run.sceneIndex) order.getOrNull(order.size - 2)?.takeIf { it !in run.setup.skip } else null
        persona = RoleplayPrompt.persona(run.setup, run.sceneIndex, run.closing, run.solo, run.outcome, previous).let { if (host == null) it else it.copy(avatarData = host.avatarData) }
        session.persona = persona
        syncVoice()
        updateContext()
    }

    /** Weiter zur nächsten Szene: Der Spielleiter bekommt die neue Szene und eröffnet sie. */
    fun nextScene() {
        val run = roleplay ?: return
        if (run.setup.solo) { // im Solo-Abenteuer führt nur eine Entscheidung weiter: "Weiter" fragt sie jetzt ab
            requestDecisions()
            return
        }
        if (streaming || run.sceneIndex + 1 >= run.setup.scenes.size) return
        val next = run.sceneIndex + 1
        roleplay = run.copy(sceneIndex = next, turns = 0, closing = false)
        applyRoleplayPersona()
        messages += UiMessage(UiKind.INFO, tNow("Scene ${next + 1}/${run.setup.scenes.size}: ${run.setup.scenes[next].title}", "Szene ${next + 1}/${run.setup.scenes.size}: ${run.setup.scenes[next].title}"))
        input = if (run.setup.german) "(Weiter: Die nächste Szene beginnt. Führe sie ein.)" else "(Moving on: the next scene begins. Introduce it.)"
        send()
    }

    fun stopRoleplay() {
        val run = roleplay ?: return
        if (streaming) return
        roleplay = null
        val target = run.returnTo.takeIf { it in personaIds } ?: personaIds.firstOrNull().orEmpty()
        selectPersona(target)
    }

    /** Nach jeder Antwort im Rollenspiel: gegen Ende der Szene zum Abschluss führen, danach selbst zur nächsten Szene weiter. */
    private fun afterRoleplayTurn() {
        val run = roleplay ?: return
        if (userStopped) return
        if (run.setup.solo) {
            afterSoloTurn(run)
            return
        }
        val limit = config.roleplayTurns
        val turns = run.turns + 1
        roleplay = run.copy(turns = turns)
        if (limit <= 0) return
        if (turns >= limit && run.sceneIndex + 1 < run.setup.scenes.size) nextScene()
        else if (turns == limit - 1 && !run.closing) {
            roleplay = roleplay?.copy(closing = true)
            applyRoleplayPersona()
        }
    }

    // --- Solo-Abenteuer: Entscheidungen nach jeder Szene -------------------------------------------------------------

    /** Nach einer Antwort im Solo-Abenteuer: Folge der letzten Entscheidung ist erzählt; am Szenenende die Entscheidungen abfragen, nach der letzten Szene ist das Buch zu Ende. */
    private fun afterSoloTurn(run: RoleplayRun) {
        val limit = 1 // wie im Spielbuch: ein erzählter Abschnitt je Szene, danach die Entscheidung (die Zahl der Antworten je Szene gilt nur für das freie Rollenspiel)
        val turns = run.turns + 1
        roleplay = run.copy(turns = turns, outcome = "") // die Folge galt nur für diese Antwort
        val r = roleplay ?: return
        if (r.setup.verbatim) { // die Folge der Abweichung ist erzählt: weiter mit dem Originaltext der nächsten Szene
            if (r.solo.end != null || r.asking || r.decisions.isNotEmpty()) applyRoleplayPersona() else showBookScene(r.sceneIndex)
            return
        }
        if (r.solo.end != null || r.asking || r.decisions.isNotEmpty()) {
            applyRoleplayPersona()
            return
        }
        val last = Solo.candidates(r.setup.scenes.size, r.played, 1).isEmpty()
        when {
            limit > 0 && turns >= limit -> {
                applyRoleplayPersona()
                if (last) finishGame(SoloEnd.WON) else requestDecisions()
            }
            limit > 0 && turns == limit - 1 && !r.closing -> {
                roleplay = r.copy(closing = true)
                applyRoleplayPersona()
            }
            else -> applyRoleplayPersona()
        }
    }

    private fun finishGame(end: SoloEnd) {
        val run = roleplay ?: return
        roleplay = run.copy(solo = run.solo.copy(end = end), decisions = emptyList(), asking = false)
    }

    /**
     * Die Entscheidungen zum Ende der Szene: Mit Spielbuch sind sie fertig (kein Modellaufruf); sonst fragt das Modell (1 bis 3: Handlung, Risiko, Umweg, oder Stränge mit
     * bekannten Handlungssträngen); ohne brauchbare Antwort bleibt "Weiter".
     */
    fun requestDecisions() {
        val run = roleplay ?: return
        if (!run.setup.solo || streaming || run.asking || run.solo.end != null) return
        val book = run.setup.book
        if (book != null) {
            val options = Gamebooks.options(book, run.sceneIndex, run.played, run.setup.mode, run.solo.scenesPlayed, run.setup.german)
            if (options.isEmpty()) {
                finishGame(SoloEnd.WON)
                return
            }
            roleplay = run.copy(decisions = options, order = options.indices.shuffled(), answered = emptyList(), chosen = -1, asking = false)
            autoSaveGame() // stabiler Zeitpunkt: Szene gelesen, Entscheidungen angeboten
            return
        }
        val candidates = Solo.candidates(run.setup.scenes.size, run.played, if (run.setup.threads.isEmpty()) 1 else Solo.MAX_STRANDS, run.setup.threads)
        if (candidates.isEmpty()) { // alle Szenen gespielt: das Buch ist zu Ende gespielt
            finishGame(SoloEnd.WON)
            return
        }
        roleplay = run.copy(asking = true, decisions = emptyList(), answered = emptyList(), chosen = -1)
        viewModelScope.launch {
            val lastReply = session.history.lastOrNull { it.role == "assistant" }?.content.orEmpty()
            val strands = Solo.useStrands(run.setup.mode, run.solo.scenesPlayed, candidates.size)
            // Stränge: Die Handlung aller Kandidaten wird für die Formulierung gebraucht; bei Handlung/Risiko/Umweg genügt der Textanfang der nächsten Szene (die Zusammenfassung kommt danach)
            if (strands && !run.setup.verbatim) for (c in candidates) ensurePlot(c)
            val setup = roleplay?.setup ?: return@launch
            val parsed = if (strands) {
                val raw = askModel(RoleplayPrompt.strandDecisions(setup, run.sceneIndex, lastReply, candidates), 300, 0.7)
                Solo.parseStrands(raw.orEmpty(), candidates, candidates.map { setup.scenes[it].title }, setup.german)
            } else {
                val raw = askModel(RoleplayPrompt.decisions(setup, run.sceneIndex, lastReply, run.solo, run.played), 350, 0.7)
                Solo.withStory(Solo.parseDecisions(raw.orEmpty(), setup.known), setup.german)
            }
            val current = roleplay ?: return@launch
            if (current.sceneIndex != run.sceneIndex || current.setup.id != run.setup.id) return@launch // inzwischen beendet oder neu gestartet
            roleplay = current.copy(asking = false, decisions = parsed, order = parsed.indices.shuffled())
            status = "Bereit"
            autoSaveGame()
            // während der Spieler überlegt, ist die Handlung der nächsten Szene schon zu besorgen
            if (!strands && !run.setup.verbatim) ensurePlot(candidates.first())
        }
    }

    /** Der Spieler wählt eine der angebotenen Entscheidungen: Die App legt die Folge fest (Würfel, Verwundungen, Nacht, Beziehungen), das Modell erzählt sie und führt weiter. */
    fun chooseDecision(index: Int) {
        val run = roleplay ?: return
        if (streaming) return
        val decision = run.decisions.getOrNull(index) ?: return
        val res = Solo.resolve(run.solo, decision, (0..99).random(), run.setup.scenesPerDay)
        val german = run.setup.german
        val over = res.state.end != null
        // ein Strang bestimmt die nächste Szene selbst, sonst folgt die erste noch nicht gespielte in der Reihenfolge des Buches
        val next = when {
            over -> run.sceneIndex
            decision.kind == DecisionKind.STRAND && decision.scene in run.setup.scenes.indices && decision.scene !in run.played -> decision.scene
            else -> Solo.candidates(run.setup.scenes.size, run.played, 1).firstOrNull() ?: run.sceneIndex
        }
        roleplay = run.copy(
            sceneIndex = next, turns = 0, closing = false, decisions = emptyList(), asking = false, solo = res.state, outcome = Solo.outcomeNote(decision, res, german),
            played = run.played + next,
            answered = run.decisions, chosen = index, // die Karte mit den Möglichkeiten bleibt stehen, die gewählte ist markiert
        )
        applyRoleplayPersona()
        val line = Solo.resultLine(decision, res, german)
        if (line.isNotEmpty()) messages += UiMessage(UiKind.INFO, line)
        if (!over) {
            val total = run.setup.scenes.size - run.setup.skip.size
            val number = run.played.count { it !in run.setup.skip } + 1
            messages += UiMessage(UiKind.INFO, tNow("Scene $number/$total: ${run.setup.scenes[next].title}", "Szene $number/$total: ${run.setup.scenes[next].title}"))
        }
        if (run.setup.verbatim && !over && (decision.kind == DecisionKind.STORY || decision.kind == DecisionKind.STRAND)) {
            // dem Buch folgen: der Originaltext der nächsten Szene, ohne Anfrage an das Modell
            speechOut.stop()
            session.addUser(decision.text)
            messages += UiMessage(UiKind.USER, decision.text)
            showBookScene(next)
            return
        }
        input = decision.text
        decisionSend = true
        // Abweichung (Risiko, Umweg) oder Ende: das Modell erzählt die vorgegebene Folge; im Originalmodus braucht es dafür keine Zusammenfassung
        if (over || run.setup.verbatim) send() else sendWhenPlotReady(next)
    }

    fun selectPersona(id: String) {
        if (streaming || id == persona.id || id !in personaIds) return
        roleplay = null // wer den Companion wechselt, verlässt das Rollenspiel
        saveChat() // der laufende Chat bleibt beim bisherigen Companion erhalten
        persona = storage.personas.load(id)
        syncVoice()
        ensurePersonaGender()
        session.persona = persona
        session.reset()
        saveConfig(config.copy(persona = id))
        restoreChat()
        showDailyUpdate()
        status = "Bereit"
    }

    /**
     * Tagesupdate: Hat der Companion `daily_update` und wurde heute noch keines gezeigt, erscheint eine Nachricht mit den offenen Todos.
     * Sie wird von der App zusammengestellt (ohne Modell, sofort, auch ohne Server) und als angezeigtes Ergebnis in den Verlauf
     * gelegt, damit das Modell sie mit der nächsten Nutzernachricht als Kontext bekommt. Einmal pro Tag insgesamt: Hat heute schon ein
     * Companion das Update gezeigt, zeigen es die anderen nicht noch einmal.
     */
    private fun showDailyUpdate(today: java.time.LocalDate = java.time.LocalDate.now()) {
        if (!persona.dailyUpdate || persona.id.isEmpty() || streaming) return
        if (DailyUpdate.alreadyShown(config.briefingDays, today)) return // heute schon von einem Companion gezeigt
        val events = if (deviceCalendar.canRead()) runCatching { deviceCalendar.events(today, 1) }.getOrNull() else null // ohne Berechtigung: keine Termine im Update
        val text = DailyUpdate.text(storage.todos.open(), today, persona.isGerman(), events)
        session.addToolShown("daily-update", text)
        messages += UiMessage(UiKind.SHOWN, text)
        saveChat()
        config = config.copy(briefingDays = mapOf(persona.id to today.toString())) // nur der letzte Tag zählt; der Name zeigt, wer es gezeigt hat
        storage.saveConfig(config)
        updateContext()
    }

    fun savePersona(edited: Persona): String {
        val nudgeBefore = if (edited.id.isNotEmpty() && edited.id in personaIds) storage.personas.load(edited.id).nudgeHours else 0
        val id = storage.personas.save(edited)
        refreshPersonas()
        if (id == persona.id) {
            persona = edited.copy(id = id)
            syncVoice()
            session.persona = persona
            renderHistory()
        }
        nudgeChanged(id, nudgeBefore, edited.nudgeHours)
        return id
    }

    fun deletePersona(id: String) {
        if (personaIds.size <= 1) return // einer muss übrig bleiben
        storage.personas.delete(id)
        storage.deleteChat(id)
        Nudges.forget(getApplication(), id)
        refreshPersonas()
        if (id == persona.id) selectPersona(personaIds.first())
    }

    fun loadPersona(id: String): Persona = storage.personas.load(id)

    // --- Exportieren ------------------------------------------------------------------------------------------

    private val cardFiles by lazy { CardFiles(getApplication()) }

    /** Der sichtbare Ordner für exportierte Companions. */
    val exportFolder: String get() = cardFiles.label

    /** Dateiname ohne Endung; tragen zwei Companions denselben Namen, kommt die Kennung dazu (sonst ersetzte einer die Datei des anderen). */
    fun exportName(id: String): String =
        exportBaseName(personaLabel(id)).let { base -> if (personaIds.count { exportBaseName(personaLabel(it)).equals(base, ignoreCase = true) } > 1) "$base ($id)" else base }

    /**
     * Exportiert einen Companion immer als Paar: die PNG-Karte (Bild plus Figur, für SillyTavern, Chub und diese App) und dieselbe Karte als lesbares JSON
     * (.aichar). Mit [pictureOnly] stattdessen nur das Bild ohne Figur, erkennbar am Namen (…_nochar.png). Ziel ist [tree] oder der Ordner [exportFolder].
     */
    fun exportCompanion(id: String, pictureOnly: Boolean, tree: Uri?, done: (String) -> Unit) {
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) {
                runCatching {
                    val p = storage.personas.load(id)
                    val picture = storage.avatarFile(p)
                    val png = AvatarEncoder.cardPng(p.avatarData, picture)
                    val base = exportName(id)
                    val files = if (pictureOnly) {
                        if (picture == null) error(tNow("This companion has no picture.", "Dieser Companion hat kein Bild."))
                        listOf("$base${PICTURE_ONLY_SUFFIX}.png" to png)
                    } else {
                        // Das Bild kann noch als Datei neben dem Companion liegen (älteres Format): im Export steht es immer in der Karte
                        val whole = if (p.avatarData.isEmpty() && picture != null) p.copy(avatarData = AvatarEncoder.encode(picture.readBytes()).orEmpty()) else p
                        listOf("$base.png" to CharacterCard.writePng(png, CharacterCard.fromPersona(whole)), "$base.${CARD_FILE_EXTENSION}" to CharacterCard.toFile(whole).toByteArray(Charsets.UTF_8))
                    }
                    val folder = if (tree == null) {
                        for ((name, bytes) in files) if (!cardFiles.save(name, bytes)) error(name)
                        cardFiles.label
                    } else {
                        val store = TreeStore(getApplication(), tree)
                        for ((name, bytes) in files) store.write(name).use { it.write(bytes) }
                        store.label
                    }
                    tNow("Saved in $folder: ", "Gespeichert in $folder: ") + files.joinToString(", ") { it.first }
                }.getOrElse { tNow("Export failed: ${it.message}", "Export fehlgeschlagen: ${it.message}") }
            }
            companionNote = message
            done(message)
        }
    }

    /** Legt eine Kopie unter neuem Namen an (ohne den Chat) und macht sie aktiv; liefert ihre Kennung. */
    fun copyPersona(id: String, newName: String): String {
        val copy = Persona.copyAs(storage.personas.load(id), newName)
        val newId = savePersona(copy)
        avatarVersion++
        selectPersona(newId)
        return newId
    }

    // --- Zufalls-Charakter ------------------------------------------------------------------------------------

    var randomBusy by mutableStateOf(false)
        private set
    var randomDraft by mutableStateOf<Persona?>(null)
    var randomError by mutableStateOf("")
        private set
    private var randomCancel: CancelToken? = null

    /** Würfelt eine Figur aus und lässt das Modell sie ausarbeiten; das Ergebnis steht in [randomDraft] und wird erst mit [addFigure] angelegt. */
    fun inventCharacter(wishes: RandomWishes) {
        if (randomBusy) return
        val cfg = effectiveConfig(config)
        if (if (cfg.backend == BACKEND_LOCAL) cfg.localModel.isEmpty() else cfg.model.isEmpty()) {
            randomError = tNow("Choose a model in the setup first.", "Bitte zuerst im Setup ein Modell wählen.")
            return
        }
        randomBusy = true
        randomError = ""
        val cancel = CancelToken().also { randomCancel = it }
        syncKeepAlive()
        viewModelScope.launch {
            try {
                val taken = personaIds.map { personaLabel(it) }
                var problem = ""
                var found: Persona? = null
                for (attempt in 1..2) { // kleine Modelle halten sich nicht immer an die Form: neu würfeln
                    val dice = RandomCharacter.roll(wishes)
                    val answer = askModel(
                        RandomCharacter.messages(wishes, dice, taken), RandomCharacter.MAX_TOKENS, RandomCharacter.TEMPERATURE,
                        cancel = cancel, onError = { problem = it },
                    )
                    if (cancel.stopped) return@launch
                    // In der falschen Sprache? Beim ersten Mal neu würfeln, beim zweiten ist die Figur besser als keine
                    found = answer?.let { RandomCharacter.parse(it, wishes, dice) } ?: found
                    if (answer == null || found?.let { !RandomCharacter.wrongLanguage(it, wishes) } == true) break
                }
                if (found != null) randomDraft = found
                else randomError = problem.ifEmpty { tNow("The model did not deliver a usable character. Try again.", "Das Modell hat keine brauchbare Figur geliefert. Bitte noch einmal würfeln.") }
            } finally {
                randomBusy = false
                randomCancel = null
                syncKeepAlive()
            }
        }
    }

    fun stopInventing() {
        randomCancel?.cancel()
    }

    fun avatarFile(persona: Persona): File? = storage.avatarFile(persona)

    /** Ein Bild als Avatar eines gespeicherten Companions übernehmen. */
    suspend fun setAvatar(personaId: String, uri: Uri, displayName: String): Boolean = withContext(Dispatchers.IO) {
        // Das Bild kommt verkleinert in die Companion-Datei (avatar_data): Companion und Bild bleiben beisammen, ein neues ersetzt das alte.
        val data = try {
            AvatarEncoder.encode(getApplication<Application>().contentResolver, uri)
        } catch (_: Exception) {
            null
        } ?: return@withContext false
        savePersona(storage.personas.load(personaId).copy(avatar = "", avatarData = data))
        avatarVersion++
        true
    }

    fun removeAvatar(personaId: String) {
        savePersona(storage.personas.load(personaId).copy(avatar = "", avatarData = ""))
        avatarVersion++
    }

    /** Kennung eines eben importierten Companions, dessen Figur sehr lang ist: die Companion-Seite bietet dann Kürzen an. */
    var shortenOffer by mutableStateOf("")

    /** Kontextgröße des Chat-Modells (für die Längenwarnung der Figur). */
    val contextTokens: Int get() = session.config.contextTokens

    /**
     * Importiert eine Datei: Charakterkarte (PNG/JSON von SillyTavern, Chub, …) oder Companion (.char). Der neue Companion wird aktiv,
     * seine Werkzeuge sind aus. null bei Erfolg, sonst der Fehlertext (es wird dann nichts angelegt).
     */
    fun importPersonaBytes(bytes: ByteArray, fileName: String): String? {
        if (!CharacterCard.isCard(bytes, fileName)) return importPersona(String(bytes, Charsets.UTF_8), fileName)
        val card = try {
            CharacterCard.read(bytes)
        } catch (e: CardException) {
            return e.message
        }
        addCard(card, fromFile = true)
        return null
    }

    /** Lädt gerade eine Karte von einer Adresse. */
    var cardLoading by mutableStateOf(false)

    /**
     * Lädt eine Charakterkarte per Adresse (Chub, aicharactercards.com, RisuRealm, Pygmalion oder Link auf PNG/JSON) und legt den Companion an
     * (wie beim Datei-Import). [onDone] bekommt null bei Erfolg, sonst den Fehlertext.
     */
    fun importPersonaUrl(url: String, onDone: (String?) -> Unit) {
        if (cardLoading) return
        cardLoading = true
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    Result.success(CardSources.fetch(url, cardHttp()))
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            cardLoading = false
            result.onSuccess { addCard(it); onDone(null) }
                .onFailure { onDone(if (it is CardException) it.message else "Fehler: ${it.message}") }
        }
    }

    // --- Zugangsdaten und Chub-Suche ---------------------------------------------------------------------------

    private val credentials by lazy { CredentialStore(File(getApplication<Application>().filesDir, "credentials.bin")) }

    /** Ist ein Chub-API-Schlüssel gespeichert? (Der Wert selbst wird nie angezeigt.) */
    var hasChubKey by mutableStateOf(false)
        private set

    fun refreshCredentials() {
        viewModelScope.launch { hasChubKey = withContext(Dispatchers.IO) { credentials.get(CredentialStore.CHUB_API_KEY).isNotEmpty() } }
    }

    /** Speichert (leer = löscht) den Chub-API-Schlüssel verschlüsselt; er geht nur an api.chub.ai. */
    fun setChubKey(value: String) {
        viewModelScope.launch {
            hasChubKey = withContext(Dispatchers.IO) {
                credentials.put(CredentialStore.CHUB_API_KEY, value)
                credentials.get(CredentialStore.CHUB_API_KEY).isNotEmpty()
            }
        }
    }

    /** Abruf für Karten und Suche, mit dem gespeicherten Chub-Schlüssel (nur im Hintergrund aufrufen: Keystore). */
    private fun cardHttp() = CardSources.OkHttp(chubKey = credentials.get(CredentialStore.CHUB_API_KEY))

    var chubResults by mutableStateOf<CardSources.ChubResults?>(null)
        private set
    var chubPage by mutableStateOf(1)
        private set
    var chubSearching by mutableStateOf(false)
        private set
    var chubError by mutableStateOf("")
        private set

    /** Vorschaubilder der Suchtreffer (Pfad der Figur -> Datei im Zwischenspeicher). */
    val chubPictures = androidx.compose.runtime.mutableStateMapOf<String, File>()
    private var chubPicturesJob: kotlinx.coroutines.Job? = null

    /** Lädt die Bilder der Treffer vor, höchstens vier zugleich; was fehlt oder nicht lädt, zeigt den Anfangsbuchstaben. */
    private fun preloadChubPictures(hits: List<CardSources.ChubHit>) {
        chubPicturesJob?.cancel()
        val dir = File(getApplication<Application>().cacheDir, "chub_pictures").apply { mkdirs() }
        chubPicturesJob = viewModelScope.launch {
            val http = CardSources.OkHttp() // ohne Schlüssel: Der geht nur an die Schnittstelle, nicht an den Bildserver
            withContext(Dispatchers.IO) {
                dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(MAX_CHUB_PICTURES).forEach { it.delete() }
            }
            val gate = kotlinx.coroutines.sync.Semaphore(4)
            for (hit in hits) if (hit.avatarUrl.startsWith("https://") && hit.fullPath !in chubPictures) launch {
                gate.acquire()
                try {
                    val file = File(dir, Integer.toHexString(hit.avatarUrl.hashCode()) + ".img")
                    val ok = withContext(Dispatchers.IO) {
                        file.isFile || runCatching {
                            val temp = File(dir, file.name + ".part")
                            temp.writeBytes(http.get(hit.avatarUrl))
                            temp.renameTo(file)
                        }.getOrDefault(false)
                    }
                    if (ok) chubPictures[hit.fullPath] = file
                } finally {
                    gate.release()
                }
            }
        }
    }

    /** Sucht bei Chub (Inhaltsfilter: [allowNsfw] = false, Standard). */
    fun searchChub(query: String, page: Int, allowNsfw: Boolean, sort: String) {
        if (chubSearching || page < 1) return
        chubSearching = true
        chubError = ""
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    Result.success(CardSources.search(query, cardHttp(), page, allowNsfw, sort))
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            chubSearching = false
            result.onSuccess { chubResults = it; chubPage = page; preloadChubPictures(it.hits) }
                .onFailure { chubError = if (it is CardException) it.message.orEmpty() else "Fehler: ${it.message}" }
        }
    }

    /** Legt aus einer gelesenen Karte einen Companion an (Werkzeuge aus), macht ihn aktiv und merkt sich ein Kürzungsangebot. */
    private fun addCard(card: CardRead, fromFile: Boolean = false) {
        // Das Bild kann PNG, JPEG oder WebP sein; ist es unlesbar, kommt die Figur ohne Avatar
        val avatar = card.png?.let { runCatching { AvatarEncoder.encode(it) }.getOrNull() }.orEmpty()
        val imported = CharacterCard.toPersona(card.data, avatarData = avatar)
        val id = storage.personas.uniqueId(imported.name)
        savePersona(imported.copy(id = id))
        avatarVersion++
        selectPersona(id)
        if (fromFile) CharacterCard.extras(card.data)?.let { extrasOffer = listOf(id to it) }
        if (CharacterCard.tooLong(imported, contextTokens)) shortenOffer = id
    }

    /**
     * Werkzeuge, Tagesupdate und Nudge aus eben importierten Karten-Dateien (Kennung und Inhalt): gelten erst, wenn der Nutzer zustimmt, denn eine
     * Karte kann von irgendwem stammen. Bei Karten aus dem Netz wird gar nicht erst gefragt.
     */
    var extrasOffer by mutableStateOf<List<Pair<String, CardExtras>>>(emptyList())
        private set

    /** Zählt hoch, wenn ein gespeicherter Companion außerhalb des Formulars geändert wurde und es neu lesen muss. */
    var personaVersion by mutableStateOf(0)
        private set

    fun answerExtras(accept: Boolean) {
        val offer = extrasOffer
        extrasOffer = emptyList()
        if (accept) for ((id, extras) in offer) if (id in personaIds) savePersona(extras.applyTo(storage.personas.load(id)))
        if (accept) personaVersion++ // das Formular liest neu
    }

    /** Legt einen geprüften Companion aus einer Buch-, Film- oder Manga-Figur an und macht ihn aktiv (Werkzeuge aus, Bild ist schon eingebettet). */
    fun addFigure(figure: Persona) {
        val id = storage.personas.uniqueId(figure.name)
        savePersona(figure.copy(id = id))
        avatarVersion++
        selectPersona(id)
    }

    /** Lässt das Chat-Modell die Figur kürzen bzw. verbessern ([CharacterCard.SHORTEN]/[CharacterCard.IMPROVE]); Ergebnis ungespeichert, null bei Fehler. */
    fun optimizePersona(p: Persona, mode: String, onResult: (Persona?) -> Unit) {
        viewModelScope.launch {
            val answer = askModel(CharacterCard.optimizeMessages(p, mode), maxTokens = 1200, temperature = 0.4)
            val result = answer?.let(CharacterCard::parseOptimized).orEmpty()
            onResult(if (result["description"].isNullOrEmpty()) null else CharacterCard.applyOptimized(p, result))
        }
    }

    /** Importiert einen Companion aus einer JSON-Datei und macht ihn zum aktiven Companion; null bei Erfolg, sonst der Fehlertext (es wird dann nichts angelegt). */
    fun importPersona(text: String, fileName: String): String? {
        val id = storage.personas.uniqueId(companionId(fileName).ifEmpty { "companion" })
        val persona = Persona.parseCompanion(text, id).getOrElse { return "Kein gültiger Companion (JSON): ${it.message?.lineSequence()?.firstOrNull() ?: "unlesbar"}" }
        savePersona(persona)
        selectPersona(id) // der neue Companion wird gleich aktiv (sonst bliebe der alte gewählt, und der Import wirkt wirkungslos)
        return null
    }

    // --- Werkzeuge ----------------------------------------------------------------------------------------

    fun reloadTools() {
        tools = tools.copy(loading = true)
        viewModelScope.launch {
            val fresh = ToolRegistry()
            withContext(Dispatchers.IO) {
                try {
                    fresh.startFromConfig(storage.mcpJson(), DefaultServerFactory(
                        secret = { storage.secrets()[it] },
                        certificate = { storage.certPem(it) },
                        todos = storage.todos,
                        calendar = deviceCalendar,
                        clock = deviceClock,
                        messages = MessageHub.inbox,
                        messagesState = { MessageHub.state(getApplication()) },
                        german = { persona.isGerman() },
                        fileRoots = { SafFileNode.roots(getApplication(), config.fileRoots) },
                    ))
                } catch (e: Exception) {
                    fresh.errors += "Werkzeuge konnten nicht geladen werden: ${e.message}"
                }
            }
            val old = registry
            registry = fresh
            session.registry = fresh
            withContext(Dispatchers.IO) { old.shutdown() }
            tools = ToolsState(
                fresh.available(), fresh.errors.toList(), false, fresh.selectable(),
                fresh.tools.filterValues { it.buttons.isNotEmpty() }.mapValues { it.value.buttons },
            )
            status = if (fresh.errors.isNotEmpty()) "Werkzeuge: " + fresh.errors.joinToString(" | ")
            else "Werkzeuge bereit: ${fresh.available().joinToString(", ").ifEmpty { "keine" }}"
            updateContext()
            warmUp()
        }
    }

    /**
     * Wie [warmUp], aber für einen eigenen Server im Heimnetz (LM Studio lädt das Modell erst bei der ersten Anfrage): sobald ein
     * Companion offen ist, eine Anfrage mit einem Token Antwort. Das lädt das Modell und lässt den Prompt-Anfang zwischenspeichern.
     * Nur bei [isLocalServer], bei Anbietern im Internet kostete es Geld. Fehler zeigt erst die erste echte Anfrage.
     */
    private fun warmUpServer() {
        if (warming || streaming || config.model.isEmpty() || !isLocalServer(config.baseUrl)) return
        val cfg = config
        val messages = warmUpMessages(session.requestMessages())
        val stop = session.stopSequences
        warming = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    Providers.client(cfg.baseUrl, cfg.apiKey, cfg.caPem).streamChat(cfg.model, messages, cfg.temperature, 1, stop, CancelToken(), cfg.samplingParams()).collect { }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            } finally {
                warming = false
            }
        }
    }

    /** Hinweis, solange eine Antwort auf das Laden des lokalen Modells warten muss (mit der gemessenen Dauer des letzten Ladens). */
    var modelNotice by mutableStateOf<String?>(null)
        private set

    /** Meldet eine Antwort des Companions (Melden unter der Antwort): öffnet das Mailprogramm mit fertigem Text. */
    fun reportReply(answer: String) {
        val german = config.uiLanguage == app.aichatmcp.core.LANGUAGE_DE
        val body = ReportText.body(answer, reportModelName(), BuildConfig.VERSION_NAME, german)
        reportNotice = ReportAction.send(getApplication(), ReportText.subject(german), body)
    }

    /** Allgemeine Meldung aus den Einstellungen; liefert einen Hinweis für den Nutzer oder null. */
    fun reportProblem(): String? {
        val german = config.uiLanguage == app.aichatmcp.core.LANGUAGE_DE
        return ReportAction.send(getApplication(), ReportText.subject(german), ReportText.general(reportModelName(), BuildConfig.VERSION_NAME, german))
    }

    private fun reportModelName() = if (session.config.backend == BACKEND_LOCAL) timingKey() else config.model

    /** Hinweis nach dem Melden (z. B. "Text kopiert"); die Oberfläche zeigt ihn kurz und leert ihn. */
    var reportNotice by mutableStateOf<String?>(null)

    /** Hat der Nutzer den Benachrichtigungszugriff erlaubt (Einstellungen > Organizer > Nachrichten)? */
    fun messagesAccess(): Boolean = MessageHub.accessGranted(getApplication())

    fun dismissNotice() {
        modelNotice = null
    }

    private var timings: Map<String, app.aichatmcp.core.ModelTimings> = storage.loadTimings()

    private fun timingKey() = config.localModelName.ifEmpty { config.localModel.substringAfterLast('/') }

    /** Ein Messwert vom Modell: Laden samt Prompt-Berechnung ("bereit") oder eine Antwort im geladenen Zustand. */
    private fun record(m: app.aichatmcp.local.Measure) {
        val key = timingKey().ifEmpty { return }
        val ready = m.loadMs > 0 || m.newTokens >= READY_MIN_TOKENS
        var t = timings[key] ?: app.aichatmcp.core.ModelTimings()
        if (ready) t = t.withReady(m.loadMs + m.promptMs)
        else if (m.generated >= 3) t = t.withAnswer(m.promptMs + m.genMs)
        timings = timings + (key to t)
        runCatching { storage.saveTimings(timings) }
    }

    /** Text des Hinweises vor dem Laden: gemessene Wartezeit (m:ss) und die Antwortzeit im geladenen Zustand. */
    private fun loadNoticeText(): String? {
        val t = timings[timingKey()]
        val ready = t?.readyMs ?: 0
        if (ready in 1 until NOTICE_MIN_MS) return null // lädt in Sekunden (gesicherter Cache): kein Hinweis nötig
        val wait = if (ready > 0) tNow("about ${app.aichatmcp.core.ModelTimings.clock(ready)} (min:sec)", "etwa ${app.aichatmcp.core.ModelTimings.clock(ready)} (Min:Sek)")
        else tNow("a few minutes (it is measured and shown exactly next time)", "einige Minuten (wird gemessen und beim nächsten Mal genau angezeigt)")
        val answer = t?.answerSeconds()?.let { tNow("about $it seconds", "ca. $it Sekunden") } ?: tNow("seconds", "Sekunden")
        return tNow(
            "The model has to be loaded first. The first wait can take $wait. Once loaded, replies take $answer.",
            "Das Modell muss erst geladen werden. Die Wartezeit für das erste Laden kann $wait dauern. Im geladenen Zustand liegen die Antwortzeiten bei $answer.",
        )
    }

    /** Das lokale Modell wird gerade geladen und der Prompt vorab berechnet (Bildschirm bleibt an, Dienst hält die CPU wach). */
    var warming by mutableStateOf(false)
        private set

    /** Solange das Modell rechnet (Antwort oder Vorbereitung): Vordergrunddienst mit Wake-Lock, sonst schläft die CPU bei gesperrtem Bildschirm ein. */
    private fun syncKeepAlive() {
        if (streaming || warming || summary.busy || prepBusy || randomBusy) GenerationService.start(getApplication()) else GenerationService.stop(getApplication())
    }

    /**
     * Lädt das lokale Modell und berechnet den bisherigen Verlauf vorab, solange noch nichts gefragt wurde: Die erste Antwort
     * nach einem App-Start braucht sonst mehrere Minuten, weil der ganze Prompt (Persona, Werkzeuge, Verlauf) neu verarbeitet
     * wird. Die spätere Anfrage nutzt den Zwischenspeicher für den gemeinsamen Anfang. Auch bei leerem Verlauf (neuer Chat,
     * eben gewähltes Modell): dann zählt der System-Prompt mit den Werkzeugen, der den größten Teil der Wartezeit ausmacht.
     */
    private fun warmUp() {
        if (config.backend == BACKEND_LOCAL) return warmUpLocal(effectiveConfig(config))
        if (!app.aichatmcp.core.ServerFallback.available(config)) return warmUpServer()
        if (warming || streaming) return
        val asked = config
        viewModelScope.launch { // ist der Server weg, wird gleich das Handy-Modell vorbereitet
            val cfg = fallback.resolve(effectiveConfig(asked))
            if (config != asked || streaming) return@launch
            session.config = cfg
            updateContext()
            if (cfg.backend == BACKEND_LOCAL) warmUpLocal(cfg) else warmUpServer()
        }
    }

    private fun warmUpLocal(cfg: Config) {
        if (warming || streaming || cfg.localModel.isEmpty()) return
        // Stürzt der native Code beim Laden ab (zu großes Modell, Speicher voll), beendet Android den ganzen Prozess. Die Marke zählt, wie oft das
        // Vorwärmen in Folge nicht zu Ende kam (auch ein App-Update oder Wegwischen beendet es): ab dem zweiten Mal wird dieses Modell nicht mehr
        // vorab geladen, sonst käme man nie mehr in die App, um ein anderes zu wählen.
        val marker = java.io.File(getApplication<Application>().filesDir, "warmup_crash.txt")
        val aborted = runCatching { marker.takeIf { it.isFile }?.readText()?.split(NL) }.getOrNull()
            ?.takeIf { it.firstOrNull() == config.localModel }?.getOrNull(1)?.toIntOrNull() ?: 0
        if (aborted >= 2) return
        val messages = session.requestMessages()
        val stop = session.stopSequences
        warming = true
        syncKeepAlive()
        status = "Modell wird vorbereitet…"
        runCatching { marker.writeText(config.localModel + NL + (aborted + 1)) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    localLlm.backend(cfg).streamChat(cfg.model, messages, cfg.temperature, 1, stop, CancelToken(), cfg.samplingParams()).collect { }
                    localLlm.saveCacheIfWorthwhile() // der berechnete Anfang überlebt so den nächsten App-Start
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) { // Vorwärmen ist nur eine Beschleunigung; Fehler zeigt die erste echte Anfrage
            } finally {
                runCatching { marker.delete() }
                warming = false
                syncKeepAlive()
                if (status == "Modell wird vorbereitet…") status = "Bereit"
            }
        }
    }

    /** Speichert mcp_servers.json (muss gültiges JSON sein) und lädt die Werkzeuge neu. Liefert eine Fehlermeldung oder null. */
    fun saveMcpJson(text: String): String? {
        try {
            if (AppJson.parseToJsonElement(text) !is JsonObject) return "Das Wurzelelement muss ein Objekt sein."
        } catch (e: Exception) {
            return "Kein gültiges JSON: ${e.message}"
        }
        storage.saveMcpJson(text)
        mcpText = text
        reloadTools()
        return null
    }

    /** Namen der gestarteten Server (für "Werkzeuge von einem Server lesen"). */
    val serverNames: List<String> get() = registry.servers.keys.toList()

    /**
     * Liest Werkzeuge und Tasten eines laufenden Servers und fügt sie als Aliase in [currentText] ein (vorhandene bleiben).
     * Liefert (neuer Text oder null, Meldung). Gespeichert wird nicht: der Nutzer prüft den Text und speichert selbst.
     */
    suspend fun importServerTools(server: String, prefix: String, currentText: String): Pair<String?, String> = withContext(Dispatchers.IO) {
        val client = registry.servers[server] ?: return@withContext null to "Der Server '$server' läuft nicht (Konfiguration erst speichern)."
        val config = try {
            AppJson.parseToJsonElement(currentText) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return@withContext null to "Die Konfiguration im Feld ist kein gültiges JSON."
        try {
            val (found, buttons) = ServerImport.read(client)
            val merged = ServerImport.merge(config, server, found, buttons, prefix)
            val note = "${merged.added.size} neue Aliase eingefügt (noch nicht gespeichert): ${merged.added.joinToString(", ").ifEmpty { "-" }}." +
                if (merged.skipped.isNotEmpty()) " Schon vorhanden, nicht geändert: ${merged.skipped.joinToString(", ")}." else ""
            AppJson.encodeToString(JsonObject.serializer(), merged.config) to note
        } catch (e: Exception) {
            null to "Lesen fehlgeschlagen: ${e.message}"
        }
    }

    /** Liest eine Liste `Wort;Werkzeug;Parameter…` (CSV oder Excel) und zeigt vor dem Übernehmen, was sich in mcp_servers.json ändert. */
    fun previewKeywordImport(uri: Uri) {
        keywordImportError = ""
        viewModelScope.launch {
            try {
                keywordImport = withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Liste"
                    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw DocumentException("Die Datei lässt sich nicht öffnen.")
                    if (bytes.size > 20_000_000) throw DocumentException("Die Datei ist zu groß für eine Schlüsselwortliste.")
                    KeywordImportPreview(name, KeywordImport.fromFile(name, bytes, storage.mcpJson()))
                }
            } catch (e: DocumentException) {
                keywordImportError = e.message.orEmpty()
            } catch (e: Exception) {
                keywordImportError = "Die Liste lässt sich nicht lesen: ${e.message}"
            }
        }
    }

    fun applyKeywordImport() {
        val preview = keywordImport ?: return
        keywordImport = null
        keywordImportError = saveMcpJson(preview.result.json).orEmpty()
        if (keywordImportError.isEmpty()) {
            status = "Schlüsselwörter übernommen: ${preview.result.parsed.wordCount} Wörter für ${preview.result.parsed.tools.joinToString(", ")}."
        }
    }

    fun cancelKeywordImport() {
        keywordImport = null
    }

    fun resetMcpJson() {
        mcpText = storage.defaultMcpJson()
    }

    fun setSecret(name: String, value: String) {
        val clean = name.trim()
        val token = value.trim() // beim Einfügen kommen oft Leerzeichen oder ein Zeilenumbruch mit
        if (clean.isEmpty() || token.isEmpty()) return
        storage.saveSecrets(storage.secrets() + (clean to token))
        secretNames = storage.secrets().keys.sorted()
        reloadTools() // der Server, der das Geheimnis braucht, startet jetzt
    }

    fun deleteSecret(name: String) {
        storage.saveSecrets(storage.secrets() - name)
        secretNames = storage.secrets().keys.sorted()
    }

    fun saveCert(name: String, pem: String) {
        storage.saveCert(name, pem)
        certNames = storage.certNames()
    }

    fun deleteCert(name: String) {
        storage.deleteCert(name)
        certNames = storage.certNames()
    }

    suspend fun fetchCert(host: String, port: Int): Result<FetchedCert> = withContext(Dispatchers.IO) {
        runCatching { fetchServerCertificate(host.trim(), port) }
    }

    override fun onCleared() {
        android.util.Log.w("AiChat", "ViewModel onCleared")
        if (downloads.onInstalled === installedCallback) downloads.onInstalled = null // der Download läuft im Dienst weiter; ein neues ViewModel setzt den Rückruf wieder
        speechIn.stop()
        whisperIn.release()
        speechOut.shutdown()
        localLlm.unload()
        registry.shutdown()
        GenerationService.stop(getApplication())
    }

    // Muss am Ende der Klasse stehen: Eigenschaften werden in der Reihenfolge des Quelltextes angelegt, und renderHistory() und die
    // Werkzeuge greifen auf Eigenschaften weiter unten zu (Vorleser, Tonfokus, Marken). Steht init oben, sind sie dann noch null.
    init {
        storage.ensureDefaults()
        config = storage.loadConfig()
        // Die früheren Hilfs-Companions (Aurelia, Vorleser, Story-Game) sind weg; die Stimmen des Vorlesers werden zu Standardstimmen
        storage.retireHelperPersonas()?.let { v ->
            val tag = Speech.languageTag(v.language) ?: "de-DE"
            var c = config
            if (v.narrator.isNotEmpty() && c.defaultVoice(tag, null).isEmpty()) c = c.withDefaultVoice(tag, "narrator", v.narrator)
            if (v.male.isNotEmpty() && c.defaultVoices["${tag.substringBefore('-').lowercase()}/male"].isNullOrEmpty()) c = c.withDefaultVoice(tag, "male", v.male)
            if (v.female.isNotEmpty() && c.defaultVoices["${tag.substringBefore('-').lowercase()}/female"].isNullOrEmpty()) c = c.withDefaultVoice(tag, "female", v.female)
            if (c != config) { config = c; storage.saveConfig(c) }
        }
        // Einmalig: die deutschen Stimmen sprechen langsam, 1.2 ist jetzt der Standard (eine bisher unverändert gelassene 1.0 wird angehoben)
        getApplication<Application>().getSharedPreferences("migrations", android.content.Context.MODE_PRIVATE).let { prefs ->
            if (!prefs.getBoolean("speech_rate_1_2", false)) {
                if (config.speechRate == 1.0) { config = config.copy(speechRate = 1.2); storage.saveConfig(config) }
                prefs.edit().putBoolean("speech_rate_1_2", true).apply()
            }
        }
        MessageHub.enabled = config.catchMessages
        refreshModelFiles()
        localLlm.onMeasured = { m -> viewModelScope.launch { record(m) } }
        speechOut.rate = config.speechRate.toFloat()
        speechOut.piperStore = storage.piper
        speechOut.piperThreads = { config.localThreads }
        speechOut.piperNoise = config.piperNoise.toFloat() to config.piperNoiseW.toFloat()
        piperVoices = storage.piper.list()
        whisperModels = storage.whisper.list()
        refreshPersonas()
        val id = config.persona.takeIf { it in personaIds } ?: personaIds.firstOrNull().orEmpty()
        persona = storage.personas.load(id)
        syncVoice()
        ensurePersonaGender()
        session = ChatSession(effectiveConfig(config), persona, registry)
        engine = ChatEngine(
            session,
            fallback::plain, fallback.state,
        ) { call, spec -> askUser(call, spec) }
        restoreChat()
        showDailyUpdate()
        DailyReminder.apply(getApplication(), config)
        Nudges.schedule(getApplication())
        viewModelScope.launch { Nudges.arrived.collect { takeNudges() } }
        mcpText = storage.mcpJson()
        secretNames = storage.secrets().keys.sorted()
        certNames = storage.certNames()
        reloadTools()
    }
}
