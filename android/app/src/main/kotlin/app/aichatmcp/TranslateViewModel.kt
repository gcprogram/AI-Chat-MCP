package app.aichatmcp

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.aichatmcp.core.BACKEND_LOCAL
import app.aichatmcp.core.LANGUAGE_DE
import app.aichatmcp.core.OwnCa
import app.aichatmcp.core.StoredFile
import app.aichatmcp.core.translate.CONNECTION_RETRY_DELAYS_MS
import app.aichatmcp.core.translate.Chunk
import app.aichatmcp.core.translate.Context as PreviousContext
import app.aichatmcp.core.translate.DEFAULT_CHUNK_CHARS
import app.aichatmcp.core.translate.AlreadyTargetLanguageException
import app.aichatmcp.core.translate.ImageCollector
import app.aichatmcp.core.translate.LanguageDetector
import app.aichatmcp.core.translate.NoTextException
import app.aichatmcp.core.translate.Languages
import app.aichatmcp.core.translate.SESSION_FILE_SUFFIX
import app.aichatmcp.core.translate.SessionFileData
import app.aichatmcp.core.translate.SessionSection
import app.aichatmcp.core.translate.readSessionFile
import app.aichatmcp.core.translate.writeSessionFile
import app.aichatmcp.core.translate.LmStudioBackend
import app.aichatmcp.core.translate.TranslateBackend
import app.aichatmcp.core.translate.TranslateConfig
import app.aichatmcp.core.translate.ADDRESS_AUTO
import app.aichatmcp.core.translate.normalizeAddress
import app.aichatmcp.core.translate.TranslationException
import app.aichatmcp.core.translate.TranslationPipeline
import app.aichatmcp.core.translate.Batch
import app.aichatmcp.core.translate.runBatch
import app.aichatmcp.translate.TreeFiles
import app.aichatmcp.core.translate.buildContext
import app.aichatmcp.core.translate.dropLegacyNotes
import app.aichatmcp.core.translate.isOpenNote
import app.aichatmcp.core.translate.translationProblems
import app.aichatmcp.core.translate.etaText
import app.aichatmcp.core.translate.formatDuration
import app.aichatmcp.core.translate.parseBlocks
import app.aichatmcp.core.translate.parseGlossary
import app.aichatmcp.core.translate.toPlainText
import app.aichatmcp.core.translate.splitIntoChunks
import app.aichatmcp.local.LocalLlm
import app.aichatmcp.translate.DocumentReader
import app.aichatmcp.core.translate.OcrLanguages
import app.aichatmcp.core.translate.OcrLayout
import app.aichatmcp.core.translate.OcrProblem
import app.aichatmcp.core.translate.OcrWordLists
import app.aichatmcp.core.translate.PageLine
import app.aichatmcp.core.translate.PageView
import app.aichatmcp.core.translate.WordChecker
import app.aichatmcp.core.translate.imageIds
import app.aichatmcp.core.Downloader
import app.aichatmcp.core.RemoteFile
import app.aichatmcp.translate.OcrCancelled
import app.aichatmcp.translate.OcrDocuments
import app.aichatmcp.translate.OcrEngine
import app.aichatmcp.translate.OcrResult
import app.aichatmcp.translate.PdfPages
import android.provider.DocumentsContract
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.isActive
import app.aichatmcp.translate.ExportFormat
import app.aichatmcp.translate.Exporters
import app.aichatmcp.translate.ImageStore
import app.aichatmcp.translate.SavedSection
import app.aichatmcp.translate.SavedSession
import app.aichatmcp.translate.TranslateSessionStore
import app.aichatmcp.ui.tNow
import app.aichatmcp.work.GenerationService
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Ein Abschnitt in der Oberfläche. [live] = wird gerade übersetzt. */
data class TranslateSection(
    val index: Int, val source: String, val translation: String, val warnings: List<String> = emptyList(), val live: Boolean = false,
)

/** Wohin fertige Abschnitte zum Mitlesen gehen (der Vorleser des Chats); gesetzt von der Oberfläche. */
interface LiveReadHook {
    fun start()
    fun text(name: String, language: String, text: String)
    fun end()
}

/** Das gewählte Dokument: entweder eine Datei ([uri]) oder ein schon eingelesener Text (aus der Dokumentkarte im Chat). */
data class TranslateInput(val name: String, val uri: String = "", val text: String = "", val ocr: Boolean = false)

/**
 * Übersetzt Dokumente Abschnitt für Abschnitt (der Algorithmus des AI-Translators: Absätze bleiben zusammen, der Vorgänger dient als
 * Kontext, Glossar, Überschriften und Bilder bleiben erhalten). Läuft im Vordergrunddienst weiter; nach jedem Abschnitt wird gesichert,
 * nach einem Abbruch, Fehler oder Neustart geht es mit "Fortsetzen" beim ersten offenen Abschnitt weiter.
 * Die Einstellungen liegen bewusst in eigenen SharedPreferences, nicht in der Config (ChatViewModel hält eine eigene Kopie davon).
 */
class TranslateViewModel(app: Application) : AndroidViewModel(app) {
    private val storage = openStorage(app)
    private val prefs = app.getSharedPreferences("translate", Context.MODE_PRIVATE)
    private val localLlm = LocalLlm.shared(app)
    private val images = ImageStore(File(app.filesDir, "translate_images"))
    private val sessionStore = TranslateSessionStore(File(app.filesDir, "translate_session.json"))

    // --- Einstellungen ---------------------------------------------------------------------------

    var langSource by mutableStateOf(prefs.getString("source", "en").orEmpty().ifEmpty { "en" })
        private set
    // Vorgabe: Englisch nach Deutsch (die Oberflächensprache sagt nichts darüber, was man übersetzen will)
    var langTarget by mutableStateOf(prefs.getString("target", "de").orEmpty().ifEmpty { "de" })
        private set

    /** true = Modell auf dem Handy, false = Server (LM Studio usw. aus den Einstellungen). Vorgabe: wie im Chat. */
    var onDevice by mutableStateOf(prefs.getBoolean("on_device", storage.loadConfig().backend == BACKEND_LOCAL))
        private set
    var serverModel by mutableStateOf(prefs.getString("server_model", "").orEmpty())
        private set
    var localRef by mutableStateOf(prefs.getString("local_ref", "").orEmpty())
        private set
    var localName by mutableStateOf(prefs.getString("local_name", "").orEmpty())
        private set
    var useContext by mutableStateOf(prefs.getBoolean("use_context", true))
        private set
    /** Englisch → Deutsch: „she“ nie als „er“ (Hinweis im Prompt, sonst Ersetzung). */
    var checkPronouns by mutableStateOf(prefs.getBoolean("check_pronouns", true))
    /** Anrede im Deutschen: „auto“, „du“ oder „sie“. */
    var address by mutableStateOf(normalizeAddress(prefs.getString("address", ADDRESS_AUTO)))
        private set
    var detectLanguage by mutableStateOf(prefs.getBoolean("detect_language", true))
        private set
    /** Fertige Abschnitte gleich vorlesen, während die nächsten übersetzt werden. */
    var readLive by mutableStateOf(prefs.getBoolean("read_when_done", false))
        private set

    /** Stellen mit offenem Hinweis im Export als „[PRÜFEN …]“ markieren. */
    var markSuspect by mutableStateOf(prefs.getBoolean("mark_suspect", true))
        private set

    fun changeMarkSuspect(value: Boolean) {
        markSuspect = value
        prefs.edit().putBoolean("mark_suspect", value).apply()
    }

    var liveHook: LiveReadHook? = null
    var glossary by mutableStateOf(prefs.getString("glossary", "").orEmpty())
        private set

    fun setLanguages(source: String, target: String) {
        langSource = source
        langTarget = target
        prefs.edit().putString("source", source).putString("target", target).apply()
    }

    fun swapLanguages() = setLanguages(langTarget, langSource)

    fun chooseOnDevice(value: Boolean) {
        onDevice = value
        prefs.edit().putBoolean("on_device", value).apply()
    }

    fun chooseServerModel(name: String) {
        serverModel = name
        prefs.edit().putString("server_model", name).apply()
    }

    fun setLocalModel(file: StoredFile) {
        localRef = file.ref
        localName = file.name
        prefs.edit().putString("local_ref", file.ref).putString("local_name", file.name).apply()
    }

    fun changeUseContext(value: Boolean) {
        useContext = value
        prefs.edit().putBoolean("use_context", value).apply()
    }

    fun changeCheckPronouns(value: Boolean) {
        checkPronouns = value
        prefs.edit().putBoolean("check_pronouns", value).apply()
    }

    fun changeAddress(value: String) {
        address = normalizeAddress(value)
        prefs.edit().putString("address", address).apply()
    }

    fun changeDetectLanguage(value: Boolean) {
        detectLanguage = value
        prefs.edit().putBoolean("detect_language", value).apply()
    }

    /**
     * Mitlesen ein- oder ausschalten, auch mitten in einer Übersetzung. Aus: der Vorleser liest das schon Übergebene fertig und wartet nicht mehr;
     * die Übersetzung läuft weiter. Wieder an: er macht mit den Abschnitten weiter, die inzwischen fertig wurden.
     */
    fun changeReadLive(value: Boolean) {
        readLive = value
        prefs.edit().putBoolean("read_when_done", value).apply()
        if (value) {
            liveHook?.start()
            sections.filter { !it.live && it.index > liveSent }.sortedBy { it.index }.forEach { sendToReader(it) }
        } else {
            liveHook?.end()
        }
    }

    private fun sendToReader(section: TranslateSection) {
        liveSent = section.index
        liveHook?.text(documentName, targetLanguage(), toPlainText(parseBlocks(section.translation)))
    }

    /**
     * Geschätzte Wartezeit bis zum nächsten übersetzten Abschnitt ("ca. 3 Min."), nach dem bisherigen Tempo dieses Laufs abzüglich der Zeit seit dem
     * letzten fertigen Abschnitt; leer, solange es keine Grundlage gibt.
     */
    fun waitHint(): String {
        if (!running || etaDoneChars <= 0) return ""
        val next = pending.firstOrNull()?.text?.length ?: return ""
        val nowNs = System.nanoTime()
        val perChar = (nowNs - etaStartNanos) / 1_000_000.0 / etaDoneChars
        val sinceMs = (nowNs - lastSectionNanos) / 1_000_000.0
        val remainingMs = maxOf(30_000.0, perChar * next - sinceMs).toLong()
        val text = formatDuration(remainingMs)
        return if (text.startsWith("unter")) text else "ca. $text"
    }

    fun changeGlossary(text: String) {
        glossary = text
        prefs.edit().putString("glossary", text).apply()
    }

    /** Die Modelle des Servers aus den Einstellungen (zuletzt geladene Liste), TranslateGemma zuerst. */
    fun serverModels(): List<String> {
        val models = storage.loadConfig().models.ifEmpty { listOfNotNull(storage.loadConfig().model.takeIf { it.isNotBlank() }) }
        return models.sortedBy { if ("translategemma" in it.lowercase()) 0 else 1 }
    }

    /** Die Modelldateien auf dem Handy (Modellordner), TranslateGemma zuerst. */
    suspend fun localFiles(): List<StoredFile> = withContext(Dispatchers.IO) {
        runCatching { ModelManager.shared(getApplication()).listLocalNow() }.getOrDefault(emptyList())
            .sortedBy { if ("translategemma" in it.name.lowercase()) 0 else 1 }
    }

    // --- Zustand ----------------------------------------------------------------------------------

    var input by mutableStateOf<TranslateInput?>(null)
        private set
    var documentName by mutableStateOf("")
        private set
    var sections by mutableStateOf<List<TranslateSection>>(emptyList())
        private set
    var total by mutableStateOf(0)
        private set
    var running by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var progress by mutableStateOf(0f)
        private set
    var error by mutableStateOf("")
        private set
    var pending by mutableStateOf<List<Chunk>>(emptyList())
        private set

    /** Einmalige Meldung für die Oberfläche (Toast); die Oberfläche setzt sie mit [consumeMessage] zurück. */
    var message by mutableStateOf("")
        private set

    private var job: Job? = null
    private var saveJob: Job? = null
    private var runConfig = TranslateConfig()
    private var liveSent = 0 // der letzte Abschnitt, der zum Mitlesen weitergegeben wurde (beim Wiedereinschalten wird dahinter weitergemacht)
    private var lastSectionNanos = 0L

    // Restzeit: bisheriges Tempo (Zeichen pro Zeit) auf den Rest hochgerechnet
    private var etaStartNanos = 0L
    private var etaTotalChars = 0L
    private var etaDoneChars = 0L

    @Volatile
    private var etaSuffix = ""

    init {
        sessionStore.load()?.takeIf { it.sections.isNotEmpty() || it.pending.isNotEmpty() }?.let { s ->
            documentName = s.documentName
            sections = s.sections.map { TranslateSection(it.index, it.source, it.translation, it.warnings) }
            pending = s.pending
            total = s.total.takeIf { it > 0 } ?: (s.sections.size + s.pending.size)
            progress = s.sections.size.toFloat() / total.coerceAtLeast(1)
            error = s.error
            runConfig = runConfig.copy(langSource = s.langSource, langTarget = s.langTarget)
            status = tNow("Last translation restored.", "Letzte Übersetzung wiederhergestellt.")
        }
    }

    fun consumeMessage() {
        message = ""
    }

    // --- Dokument wählen ---------------------------------------------------------------------------

    fun selectFile(uri: Uri) {
        val resolver = getApplication<Application>().contentResolver
        runCatching { resolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: uri.lastPathSegment.orEmpty()
        input = TranslateInput(name, uri = uri.toString())
    }

    /** Ein Dokument aus der Dokumentkarte im Chat: die Datei, wenn bekannt und lesbar, sonst der eingelesene Text. */
    fun selectDocument(name: String, uri: String, text: String) {
        val supported = DocumentReader.extensionOf(name) in DocumentReader.SUPPORTED_EXTENSIONS
        input = if (uri.isNotEmpty() && supported) TranslateInput(name, uri = uri, text = text) else TranslateInput(name, text = text)
    }

    fun clearInput() {
        input = null
    }

    // --- Übersetzung -------------------------------------------------------------------------------

    private fun currentConfig(): TranslateConfig {
        val model = if (onDevice) localName else serverModel
        return TranslateConfig(model = model, langSource = langSource, langTarget = langTarget, maxChunkChars = DEFAULT_CHUNK_CHARS, useContext = useContext, checkPronouns = checkPronouns, address = address, detectLanguage = detectLanguage).sanitized()
    }

    /** Fehlt etwas Nötiges, die Meldung dazu; sonst null. */
    private fun problem(): String? = when {
        onDevice && localRef.isEmpty() -> tNow("Please choose a model on this phone first (TranslateGemma 4B: Setup → Models).", "Bitte zuerst ein Modell auf dem Handy wählen (TranslateGemma 4B: Setup → Modelle).")
        !onDevice && serverModel.isEmpty() -> tNow("Please choose a server model first (load the list in Setup).", "Bitte zuerst ein Server-Modell wählen (Liste in den Einstellungen laden).")
        else -> null
    }

    private fun backend(): TranslateBackend =
        if (onDevice) localLlm.translateBackend(localRef, storage.loadConfig().localThreads)
        else storage.loadConfig().let { LmStudioBackend(it.baseUrl, it.apiKey, OwnCa.apply(okhttp3.OkHttpClient.Builder().connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS), it.caPem).build()) }

    /** Eine Pipeline; bei einer Verbindungsstörung wird der halb angezeigte Text des Abschnitts zurückgesetzt. */
    private fun newPipeline(config: TranslateConfig) = TranslationPipeline(backend(), config, onRetry = { attempt, reason ->
        status = tNow("Connection lost (retry $attempt/${CONNECTION_RETRY_DELAYS_MS.size}): $reason", "Verbindung gestört (Wiederholung $attempt/${CONNECTION_RETRY_DELAYS_MS.size}): $reason")
        sections = sections.map { if (it.live) it.copy(translation = "") else it }
    })

    /** Übersetzt das gewählte Dokument von vorn. */
    fun start() {
        val doc = input ?: return
        if (running) return
        problem()?.let { message = it; return }
        val config = currentConfig().also { runConfig = it }
        job = viewModelScope.launch { runDocument(doc, config) }
    }

    fun cancel() {
        job?.cancel()
    }

    /** Setzt eine unterbrochene Übersetzung beim ersten noch offenen Abschnitt fort. */
    fun resume() {
        if (running || pending.isEmpty()) return
        problem()?.let { message = it; return }
        val config = runConfig.copy(model = currentConfig().model, useContext = useContext, checkPronouns = checkPronouns, address = address)
        runConfig = config
        val chunks = pending
        job = viewModelScope.launch {
            guarded(tNow("Resuming translation…", "Setze Übersetzung fort…")) {
                val previous = sections.lastOrNull { it.index < chunks.first().index }
                val context = if (config.useContext && previous != null) buildContext(previous.source, previous.translation) else null
                translateChunks(newPipeline(config), chunks, parseGlossary(glossary), context)
            }
        }
    }

    /**
     * Die offenen Hinweise eines Abschnitts: gespeicherte (ohne den früheren Fehlalarm beim Satzende) plus das, was die
     * Prüfung jetzt am Text findet. Reparaturmeldungen zählen nicht.
     */
    fun notesFor(section: TranslateSection): List<String> =
        if (section.live) emptyList()
        else (dropLegacyNotes(section.warnings, section.source, section.translation).filter(::isOpenNote) +
            translationProblems(section.source, section.translation)).distinct()

    /** Abschnitte mit offenen Hinweisen (Nummer, Hinweise); nicht während eines Laufs aufrufen, die Prüfung kostet etwas. */
    fun noteList(): List<Pair<Int, List<String>>> = sections.mapNotNull { s -> notesFor(s).takeIf { it.isNotEmpty() }?.let { s.index to it } }

    /**
     * Prüfen und reparieren: Abschnitte, bei denen Absatzzahl, Länge oder Satzende nicht zum Original passen, werden in
     * kleinen Absatzgruppen neu übersetzt (mit dem Vorgänger als Kontext). Was dann noch nicht stimmt, bleibt als Hinweis stehen.
     */
    fun repair() {
        if (running || sections.isEmpty()) return
        problem()?.let { message = it; return }
        val config = runConfig.copy(model = currentConfig().model, useContext = useContext, checkPronouns = checkPronouns, address = address)
        runConfig = config
        job = viewModelScope.launch {
            var fixed = 0
            var open = 0
            var checked = 0
            guarded(tNow("Checking the translation…", "Prüfe die Übersetzung…"), doneStatus = {
                if (checked == 0) tNow("Nothing suspicious found.", "Nichts Auffälliges gefunden.")
                else tNow("Checked $checked sections: $fixed repaired, $open still need a look.", "$checked Abschnitte geprüft: $fixed repariert, $open brauchen noch einen Blick.")
            }, live = false) {
                sections = sections.map { it.copy(warnings = dropLegacyNotes(it.warnings, it.source, it.translation)) }
                val todo = sections.filter { translationProblems(it.source, it.translation).isNotEmpty() }.map { it.index }
                val terms = parseGlossary(glossary)
                val pipeline = newPipeline(config)
                checked = todo.size
                try {
                    todo.forEachIndexed { n, index ->
                        val section = sections.firstOrNull { it.index == index } ?: return@forEachIndexed
                        progress = n.toFloat() / todo.size // der Balken zeigt hier die Reparatur, nicht die Übersetzung
                        status = tNow("Repairing section $index (${n + 1}/${todo.size})…", "Repariere Abschnitt $index (${n + 1}/${todo.size})…")
                        val previous = sections.lastOrNull { it.index < index }
                        val context = if (config.useContext && previous != null) buildContext(previous.source, previous.translation) else null
                        val result = pipeline.repairChunk(Chunk(index, section.source), terms, context)
                        val repaired = TranslateSection(index, section.source, result.translation, result.warnings)
                        sections = sections.map { if (it.index == index) repaired else it }
                        if (repaired.warnings.any(::isOpenNote)) open++ else fixed++
                        scheduleSave()
                    }
                } finally {
                    progress = sections.size.toFloat() / total.coerceAtLeast(1) // danach wieder der Stand der Übersetzung
                }
            }
        }
    }

    /** Führt einen Lauf aus und sorgt für Statusanzeige, Fehlertext, Sicherung und Aufräumen (Modell freigeben). */
    private suspend fun guarded(startStatus: String, doneStatus: (() -> String)? = null, live: Boolean = true, block: suspend () -> Unit) {
        running = true
        status = startStatus
        error = ""
        if (live && readLive) liveHook?.start()
        GenerationService.start(getApplication())
        try {
            block()
            status = doneStatus?.invoke() ?: (tNow("Translation finished.", "Übersetzung abgeschlossen.") + imageNote)
            imageNote = ""
        } catch (e: CancellationException) {
            markLiveIncomplete(tNow("incomplete (cancelled)", "unvollständig (abgebrochen)"))
            status = tNow("Cancelled.", "Abgebrochen.")
            throw e
        } catch (e: OcrReviewRequested) {
            status = tNow("Text recognition finished – please check it, then “Translate this text”.",
                "Texterkennung fertig – bitte prüfen, dann „Diesen Text übersetzen“.")
            ocrReview++
        } catch (e: Exception) {
            val section = pending.firstOrNull()?.index
            val detail = (if (section != null) tNow("Section $section: ", "Abschnitt $section: ") else "") + (e.message ?: e.toString())
            markLiveIncomplete(tNow("incomplete (error)", "unvollständig (Fehler)"))
            status = tNow("Error", "Fehler")
            error = detail
            message = detail
        } finally {
            running = false
            if (live) liveHook?.end() // der Vorleser liest das Vorhandene fertig und hört dann auf
            GenerationService.stop(getApplication())
            withContext(NonCancellable) {
                saveNow()
                if (onDevice) localLlm.unload() // der Arbeitsspeicher gehört wieder dem Chat
            }
        }
    }

    private suspend fun translateChunks(pipeline: TranslationPipeline, chunks: List<Chunk>, glossary: Map<String, String>, initialContext: PreviousContext?) {
        etaStartNanos = System.nanoTime()
        etaTotalChars = chunks.sumOf { it.text.length.toLong() }
        etaDoneChars = 0
        etaSuffix = ""
        lastSectionNanos = etaStartNanos
        pipeline.translate(chunks, glossary, initialContext) { chunk, delta -> appendDelta(chunk, delta) }.collect { result ->
            etaDoneChars += result.source.length
            val elapsedMs = (System.nanoTime() - etaStartNanos) / 1_000_000
            etaSuffix = etaText(elapsedMs, etaDoneChars, etaTotalChars)?.let { " · $it" }.orEmpty()
            val section = TranslateSection(result.index, result.source, result.translation, result.warnings)
            val position = sections.indexOfFirst { it.index == result.index }
            sections = if (position < 0) sections + section else sections.toMutableList().also { it[position] = section }
            pending = pending.filter { it.index != result.index }
            progress = sections.size.toFloat() / total.coerceAtLeast(1)
            status = tNow("Section ${result.index}/$total translated$etaSuffix", "Abschnitt ${result.index}/$total übersetzt$etaSuffix")
            lastSectionNanos = System.nanoTime()
            if (readLive) sendToReader(section)
            scheduleSave()
        }
    }

    /** Hinweis für das Ende des Laufs: verlinkte oder eingebettete Bilder, die nicht zu holen waren. */
    private var imageNote = ""

    private suspend fun runDocument(doc: TranslateInput, chosen: TranslateConfig) = guarded(tNow("Reading the file…", "Lese die Datei…")) {
        val (name, text, collected) = readWithOcr(doc, chosen)
        imageNote = if (collected.failed.isEmpty()) "" else tNow(
            " ${collected.failed.size} image(s) from the original could not be loaded and are missing.",
            " ${collected.failed.size} Bild(er) aus dem Original waren nicht ladbar und fehlen.",
        )
        if (text.isEmpty()) throw IllegalStateException(tNow("The file could not be read or is empty.", "Die Datei konnte nicht gelesen werden oder ist leer."))
        val source = try {
            LanguageDetector.checkHasText(text)
            // Die Sprache steht im Dokument, nicht in der Auswahl: eine französische Datei bei „Englisch“ wurde sonst falsch übersetzt
            LanguageDetector.resolveSource(text, chosen.langSource, chosen.langTarget, chosen.detectLanguage)
        } catch (e: NoTextException) {
            throw IllegalStateException(
                if (e.images > 0) {
                    tNow(
                        "The document has no readable text, only ${e.images} image(s): probably scanned pages or a picture book. That needs text recognition (OCR): section “Text recognition” below.",
                        "Das Dokument enthält keinen lesbaren Text, nur ${e.images} Bild(er): vermutlich gescannte Seiten oder ein Bilderbuch. Dafür ist eine Texterkennung (OCR) nötig: Abschnitt „Texterkennung“ unten.",
                    )
                } else {
                    tNow("The document has no readable text.", "Das Dokument enthält keinen lesbaren Text.")
                },
            )
        } catch (e: AlreadyTargetLanguageException) {
            val shown = Languages.displayName(e.language)
            throw IllegalStateException(
                tNow(
                    "The document seems to be in the target language already ($shown). Choose another target language (or switch off automatic detection).",
                    "Das Dokument ist anscheinend schon in der Zielsprache ($shown). Bitte eine andere Zielsprache wählen (oder die automatische Erkennung ausschalten).",
                ),
            )
        }
        val config = if (source == chosen.langSource) chosen else chosen.copy(langSource = source)
        if (config !== chosen) {
            setLanguages(source, config.langTarget)
            runConfig = runConfig.copy(langSource = source)
        }
        val chunks = splitIntoChunks(text, config.maxChunkChars)
        // Erst jetzt ist sicher, dass es etwas Neues gibt: die bisherige Übersetzung wird ersetzt
        liveSent = 0
        documentName = name
        total = chunks.size
        sections = emptyList()
        pending = chunks
        progress = 0f
        withContext(Dispatchers.IO) { images.replaceAll(collected.images) }
        val terms = parseGlossary(glossary)
        status = tNow("${chunks.size} sections, ${terms.size} glossary terms", "${chunks.size} Abschnitte, ${terms.size} Glossarbegriffe")
        translateChunks(newPipeline(config), chunks, terms, initialContext = null)
    }

    private fun readInput(doc: TranslateInput): Triple<String, String, ImageCollector> {
        val app = getApplication<Application>()
        PDFBoxResourceLoader.init(app)
        if (doc.ocr) return Triple(doc.name, doc.text, ocrImages) // Ergebnis der Texterkennung samt ausgeschnittenen Abbildungen
        val collector = ImageCollector()
        val fromFile = doc.uri.isNotEmpty() && DocumentReader.extensionOf(doc.name) in DocumentReader.SUPPORTED_EXTENSIONS
        if (fromFile) {
            val bytes = runCatching { app.contentResolver.openInputStream(Uri.parse(doc.uri))?.use { it.readBytes() } }.getOrNull()
            if (bytes != null) return Triple(doc.name, DocumentReader.read(doc.name, bytes, collector), collector)
            if (doc.text.isEmpty()) throw IllegalStateException(tNow("The file can no longer be opened.", "Die Datei lässt sich nicht mehr öffnen."))
        }
        // Eingelesener Text (z. B. HTML): als Markdown-artiger Text, Absätze durch Leerzeilen
        return Triple(doc.name, DocumentReader.read("text.txt", doc.text.toByteArray(Charsets.UTF_8), collector), collector)
    }

    // --- Stapelübersetzung: eine Auswahl von Dateien oder ein ganzer Ordner, ohne Eingriff je Datei ----------------------------

    /** Gewählter Quellordner (OpenDocumentTree) oder gewählte Dateien (OpenMultipleDocuments); nur eins von beiden. */
    var batchFolder by mutableStateOf<Uri?>(null)
        private set
    var batchFolderName by mutableStateOf("")
        private set
    var batchFiles by mutableStateOf<List<Uri>>(emptyList())
        private set
    /** Zielordner; ohne Wahl bei einem Quellordner der Unterordner „Ordner (de)“ darin, bei Dateien nötig. */
    var batchTarget by mutableStateOf<Uri?>(null)
        private set
    var batchTargetName by mutableStateOf("")
        private set
    var batchFormat by mutableStateOf(runCatching { ExportFormat.valueOf(prefs.getString("batch_format", "DOCX").orEmpty()) }.getOrDefault(ExportFormat.DOCX))
        private set
    var batchRecursive by mutableStateOf(prefs.getBoolean("batch_recursive", true))
        private set
    var batchOverwrite by mutableStateOf(false)
        private set
    /** Bericht des letzten Stapels (übersetzt, übersprungen, Fehler, Hinweise je Datei). */
    var batchReport by mutableStateOf("")
        private set

    fun chooseBatchFolder(uri: Uri) {
        batchFolder = uri
        batchFiles = emptyList()
        batchFolderName = runCatching { TreeFiles(getApplication<Application>().contentResolver, uri).rootName() }.getOrDefault("")
        batchReport = ""
    }

    fun chooseBatchFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        batchFiles = uris
        batchFolder = null
        batchFolderName = ""
        batchReport = ""
    }

    fun chooseBatchTarget(uri: Uri?) {
        batchTarget = uri
        batchTargetName = uri?.let { runCatching { TreeFiles(getApplication<Application>().contentResolver, it).rootName() }.getOrDefault("") }.orEmpty()
    }

    fun changeBatchFormat(format: ExportFormat) {
        batchFormat = format
        prefs.edit().putString("batch_format", format.name).apply()
    }

    fun changeBatchRecursive(value: Boolean) {
        batchRecursive = value
        prefs.edit().putBoolean("batch_recursive", value).apply()
    }

    fun changeBatchOverwrite(value: Boolean) {
        batchOverwrite = value
    }

    /** Wohin die Übersetzungen kommen (für die Anzeige). */
    fun batchTargetText(): String {
        val language = Languages.normalizeCode(langTarget)
        return when {
            batchTarget != null -> tNow("Target: folder “$batchTargetName”", "Ziel: Ordner „$batchTargetName“")
            batchFolder != null -> tNow("Target: subfolder “${Batch.defaultFolderName(batchFolderName, language)}” in the chosen folder",
                "Ziel: Unterordner „${Batch.defaultFolderName(batchFolderName, language)}“ im gewählten Ordner")
            batchFiles.isNotEmpty() -> tNow("Please choose a target folder.", "Bitte einen Zielordner wählen.")
            else -> ""
        }
    }

    fun startBatch() {
        if (running) return
        val folder = batchFolder
        val files = batchFiles
        if (folder == null && files.isEmpty()) return
        problem()?.let { message = it; return }
        val targetTree = batchTarget
        if (folder == null && targetTree == null) {
            message = tNow("Please choose a target folder.", "Bitte einen Zielordner wählen.")
            return
        }
        val config = currentConfig()
        val language = Languages.normalizeCode(config.langTarget)
        val format = batchFormat
        val recursive = batchRecursive
        val overwrite = batchOverwrite
        val terms = parseGlossary(glossary)
        val app = getApplication<Application>()
        val resolver = app.contentResolver
        batchReport = ""
        job = viewModelScope.launch {
            var summary = ""
            guarded(tNow("Batch translation: looking for documents…", "Stapelübersetzung: suche Dokumente…"), doneStatus = { summary }, live = false) {
                withContext(Dispatchers.IO) { PDFBoxResourceLoader.init(app) }
                val target: TreeFiles
                val base: String // Unterordner im Ziel ("" = direkt hinein)
                val plan: List<Pair<String, String>>
                val read: suspend (String) -> Pair<String, ImageCollector>
                if (folder != null) {
                    val source = TreeFiles(resolver, folder)
                    target = if (targetTree != null) TreeFiles(resolver, targetTree) else source
                    base = if (targetTree != null) "" else Batch.defaultFolderName(source.rootName(), language)
                    val all = withContext(Dispatchers.IO) { source.listFiles(recursive) }
                    // Liegt das Ziel im Quellordner, wird es beim Suchen ausgelassen (ein zweiter Lauf läse sonst die Ergebnisse)
                    val docs = Batch.findDocuments(all.keys.toList(), DocumentReader.SUPPORTED_EXTENSIONS, recursive, exclude = base.ifEmpty { null })
                    plan = Batch.planTargets(docs, format.extension, language)
                    read = { path ->
                        withContext(Dispatchers.IO) {
                            val collector = ImageCollector()
                            DocumentReader.read(path.substringAfterLast('/'), source.read(all.getValue(path)), collector) to collector
                        }
                    }
                } else {
                    target = TreeFiles(resolver, targetTree!!)
                    base = ""
                    val named = withContext(Dispatchers.IO) {
                        files.map { uri ->
                            (resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                                ?: uri.lastPathSegment.orEmpty()) to uri
                        }
                    }.toMap()
                    plan = Batch.planTargets(named.keys.filter { DocumentReader.extensionOf(it) in DocumentReader.SUPPORTED_EXTENSIONS }, format.extension, language)
                    read = { name ->
                        withContext(Dispatchers.IO) {
                            val collector = ImageCollector()
                            DocumentReader.read(name, readBytes(named.getValue(name)).second, collector) to collector
                        }
                    }
                }
                fun where(path: String) = if (base.isEmpty()) path else "$base/$path"
                var current = ""
                try {
                    val result = runBatch(
                        plan, config, terms, ::newPipeline, read,
                        write = { path, doc ->
                            val title = path.substringAfterLast('/').substringBeforeLast('.').removeSuffix(Batch.languageSuffix(language))
                            withContext(Dispatchers.IO) {
                                target.write(where(path), format.mimeType) { out -> Exporters.export(format, doc.text, title, language, out) { doc.images.images[it] } }
                            }
                        },
                        targetExists = { path -> withContext(Dispatchers.IO) { target.find(where(path)) != null } },
                        fromFolder = folder != null, overwrite = overwrite,
                        onProgress = { index, count, path ->
                            progress = index.toFloat() / count.coerceAtLeast(1)
                            current = if (index < count) tNow("File ${index + 1}/$count: $path", "Datei ${index + 1}/$count: $path") else ""
                            if (current.isNotEmpty()) status = current
                        },
                        onChunk = { done, count -> status = tNow("$current – section $done/$count", "$current – Abschnitt $done/$count") },
                    )
                    batchReport = result.report()
                    summary = result.report().lineSequence().first()
                } finally {
                    progress = sections.size.toFloat() / total.coerceAtLeast(1) // danach wieder der Stand der Einzelübersetzung
                }
            }
        }
    }

    // --- Texterkennung (OCR) -------------------------------------------------------------------------

    /** Sprachen der Vorlagen (die passende wird an der ersten Seite erkannt). */
    var ocrLanguages by mutableStateOf(prefs.getString("ocr_languages", "de,en").orEmpty().split(',').filter { it.isNotBlank() })
        private set
    /** PDF Seite für Seite prüfen (Seiten mit und ohne Text); sonst gilt: ganzes Dokument Text oder Bild. */
    var ocrMixed by mutableStateOf(prefs.getBoolean("ocr_mixed", false))
        private set
    /** Abbildungen aus Scans ausschneiden (höchstens 100 dpi). */
    var ocrKeepImages by mutableStateOf(prefs.getBoolean("ocr_keep_images", true))
        private set
    /** Zählt hoch, wenn sich die Sprachdateien ändern. */
    var ocrVersion by mutableStateOf(0)
        private set
    /** Laufender Download einer Sprachdatei: Anzeige und Anteil (0..1). */
    var ocrDownload by mutableStateOf<String?>(null)
        private set
    var ocrDownloadProgress by mutableStateOf(0f)
        private set
    /** Rückfrage während des Übersetzens: Dokument ohne Text mit Texterkennung lesen? */
    var ocrQuestion by mutableStateOf<String?>(null)
        private set
    /** Ergebnis der Texterkennung (korrigierbar), Name der Vorlage, Zusammenfassung, erkannte Sprache. */
    var ocrText by mutableStateOf("")
        private set
    var ocrName by mutableStateOf("")
        private set
    var ocrInfo by mutableStateOf("")
        private set
    var ocrLanguage by mutableStateOf<String?>(null)
        private set
    private var ocrImages = ImageCollector()
    /** Prüfschritt: unbekannte Wörter, geschätzte Qualität, gezeigte Seite und die umrahmte Zeile darauf. */
    var ocrProblems by mutableStateOf<List<OcrProblem>>(emptyList())
        private set
    var ocrQuality by mutableStateOf("")
    /** Für die erkannte Sprache gibt es eine Wörterliste, sie ist aber nicht geladen (Knopf „Wörterliste laden“). */
    var ocrWordsMissing by mutableStateOf(false)
        private set
    var ocrPage by mutableStateOf(0)
        private set
    var ocrMark by mutableStateOf<PageLine?>(null)
        private set
    var ocrPageCount by mutableStateOf(0)
        private set
    /** Zählt hoch, wenn ein Übersetzungslauf nach der Texterkennung zum Prüfen in den Abschnitt „Texterkennung“ wechseln soll. */
    var ocrReview by mutableStateOf(0)
        private set
    private var ocrViews: List<PageView> = emptyList()
    private var checker = WordChecker(emptyList())
    private var checkJob: Job? = null
    private var ocrReply: CompletableDeferred<Boolean>? = null
    private var ocrDownloadJob: Job? = null

    fun toggleOcrLanguage(code: String, on: Boolean) {
        ocrLanguages = if (on) (ocrLanguages + code).distinct() else ocrLanguages - code
        prefs.edit().putString("ocr_languages", ocrLanguages.joinToString(",")).apply()
    }

    fun changeOcrMixed(value: Boolean) {
        ocrMixed = value
        prefs.edit().putBoolean("ocr_mixed", value).apply()
    }

    fun changeOcrKeepImages(value: Boolean) {
        ocrKeepImages = value
        prefs.edit().putBoolean("ocr_keep_images", value).apply()
    }

    /** Ordner mit den Sprachdateien (enthält `tessdata/`). */
    private fun ocrDataDir(): File = File(getApplication<Application>().filesDir, "tesseract")

    fun installedOcrLanguages(): Set<String> =
        OcrLanguages.ALL.filter { File(ocrDataDir(), "tessdata/${it.fileName}").isFile }.map { it.code }.toSet()

    /** Lädt die gewählten, noch fehlenden Sprachdateien nacheinander. */
    fun downloadOcrLanguages() {
        if (ocrDownload != null || running) return
        val missing = ocrLanguages.filter { it !in installedOcrLanguages() }.mapNotNull { OcrLanguages.byCode(it) }
        // auch die Liste der gerade erkannten Sprache, falls sie nicht (mehr) gewählt ist
        val lists = (ocrLanguages + listOfNotNull(ocrLanguage).filter { ocrText.isNotBlank() }).distinct()
            .filter { OcrWordLists.has(it) && !wordListFile(it).isFile }
        if (missing.isEmpty() && lists.isEmpty()) {
            message = tNow("All chosen languages and word lists are there.", "Alle gewählten Sprachen und Wörterlisten sind vorhanden.")
            return
        }
        ocrDownloadJob = viewModelScope.launch {
            try {
                for (lang in missing) {
                    val title = Languages.name(lang.code)
                    ocrDownload = tNow("Loading $title (${lang.sizeText})…", "Lade $title (${lang.sizeText})…")
                    ocrDownloadProgress = 0f
                    withContext(Dispatchers.IO) {
                        val context = coroutineContext
                        Downloader().download(listOf(RemoteFile(lang.url, lang.fileName, lang.sizeBytes)), File(ocrDataDir(), "tessdata"),
                            isCancelled = { !context.isActive }) { p -> ocrDownloadProgress = p.doneBytes.toFloat() / p.totalBytes }
                    }
                }
                for (code in lists) { // Wörterliste für den Prüfschritt (unbekannte Wörter markieren)
                    val title = Languages.name(code)
                    ocrDownload = tNow("Loading the word list $title…", "Lade die Wörterliste $title…")
                    ocrDownloadProgress = 0f
                    withContext(Dispatchers.IO) {
                        val context = coroutineContext
                        val raw = "words_$code.raw"
                        Downloader().download(listOf(RemoteFile(OcrWordLists.url(code), raw, OcrWordLists.SIZES.getValue(code))), ocrDataDir(),
                            isCancelled = { !context.isActive }) { p -> ocrDownloadProgress = p.doneBytes.toFloat() / p.totalBytes }
                        val file = File(ocrDataDir(), raw)
                        val words = file.bufferedReader().useLines { OcrWordLists.filter(it) }
                        wordListFile(code).writeText(words.joinToString("\n"))
                        file.delete()
                    }
                }
                message = tNow("${missing.size} language(s), ${lists.size} word list(s) loaded.", "${missing.size} Sprache(n), ${lists.size} Wörterliste(n) geladen.")
            } catch (e: CancellationException) {
                message = tNow("Download cancelled.", "Download abgebrochen.")
                throw e
            } catch (e: Exception) {
                message = e.message ?: e.toString()
            } finally {
                ocrDownload = null
                ocrVersion++
                if (ocrText.isNotBlank()) reloadOcrChecker() // neue Liste gleich im Prüfschritt verwenden
            }
        }
    }

    fun cancelOcrDownload() {
        ocrDownloadJob?.cancel()
    }

    fun deleteOcrLanguage(code: String) {
        val lang = OcrLanguages.byCode(code) ?: return
        File(ocrDataDir(), "tessdata/${lang.fileName}").delete()
        ocrVersion++
    }

    fun answerOcr(yes: Boolean) {
        ocrReply?.complete(yes)
    }

    private suspend fun askOcr(question: String): Boolean {
        val reply = CompletableDeferred<Boolean>()
        ocrReply = reply
        ocrQuestion = question
        return try {
            reply.await()
        } finally {
            ocrReply = null
            ocrQuestion = null
        }
    }

    /** Erkennung mit Fortschritt in der Statuszeile; Abbrechen = Coroutine abbrechen. */
    private suspend fun recognize(collector: ImageCollector, work: (OcrEngine, (Int, Int, String) -> Unit) -> OcrResult): OcrResult =
        withContext(Dispatchers.IO) {
            val languages = OcrLanguages.ordered(ocrLanguages, installedOcrLanguages(), langSource)
            val context = coroutineContext
            try {
                OcrEngine(ocrDataDir(), languages, collector, ocrKeepImages, isCancelled = { !context.isActive }).use { engine ->
                    // Live: Seitenbild sofort, erkannte Zeilen je fertiger Seite (Rohtext; Absätze, Trennungen und Kopfzeilen erst am Ende)
                    val done = mutableListOf<PageView>()
                    engine.onPageStart = { view -> showLive(done + view, done.size) }
                    engine.onPageDone = { view -> done += view; showLive(done.toList(), done.size - 1) }
                    work(engine) { done, total, _ ->
                        status = if (done >= total) tNow("Text recognition finished.", "Texterkennung abgeschlossen.")
                        else tNow("Text recognition: page ${done + 1}/$total…", "Texterkennung: Seite ${done + 1}/$total…")
                        progress = if (total > 0) done.toFloat() / total else 0f
                    }
                }
            } catch (e: OcrCancelled) {
                throw CancellationException("cancelled")
            }
        }

    /** Zwischenstand der Erkennung zeigen: Seitenbilder bis zur laufenden Seite und der Text der fertigen Seiten. */
    private fun showLive(views: List<PageView>, page: Int) {
        ocrViews = views
        ocrMark = null
        ocrProblems = emptyList()
        ocrQuality = ""
        ocrInfo = ""
        ocrText = views.filter { it.lines.isNotEmpty() }.joinToString("\n\n") { v -> v.lines.joinToString("\n") { it.text } }
        ocrPageCount = views.size
        ocrPage = page.coerceAtLeast(0)
    }

    private fun readBytes(uri: Uri): Pair<String, ByteArray> {
        val resolver = getApplication<Application>().contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: uri.lastPathSegment.orEmpty()
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException(tNow("The file can no longer be opened.", "Die Datei lässt sich nicht mehr öffnen."))
        return name to bytes
    }

    /** Erkennt das Dokument und beendet den Lauf mit dem Prüfschritt: übersetzt wird danach mit „Diesen Text übersetzen“. */
    private suspend fun reviewAfterOcr(name: String, bytes: ByteArray): Nothing {
        val (collector, result) = recognizeBytes(name, bytes)
        showOcrResult(name, collector, result)
        throw OcrReviewRequested()
    }

    private suspend fun recognizeBytes(name: String, bytes: ByteArray): Pair<ImageCollector, OcrResult> {
        PDFBoxResourceLoader.init(getApplication())
        val collector = ImageCollector()
        val result = recognize(collector) { engine, progress ->
            OcrDocuments.recognize(name, bytes, engine, getApplication<Application>().cacheDir, collector, ocrMixed, progress)
        }
        return collector to result
    }

    /** Dokument lesen; gescannte Seiten nach Rückfrage mit Texterkennung, Bilder (JPG/PNG) direkt. */
    private suspend fun readWithOcr(doc: TranslateInput, config: TranslateConfig): Triple<String, String, ImageCollector> {
        val ext = DocumentReader.extensionOf(doc.name)
        if (doc.ocr || doc.uri.isEmpty() || ext !in OcrDocuments.OCR_EXTENSIONS) return withContext(Dispatchers.IO) { readInput(doc) }
        val (name, bytes) = withContext(Dispatchers.IO) { readBytes(Uri.parse(doc.uri)) }
        val ask = installedOcrLanguages().isNotEmpty()
        if (OcrDocuments.isImage(name)) {
            if (!ask) throw IllegalStateException(tNow("For images, text recognition needs a language file: section “Text recognition” below.", "Für Bilder braucht die Texterkennung eine Sprachdatei: Abschnitt „Texterkennung“ unten."))
            reviewAfterOcr(name, bytes)
        }
        if (ask && ext == "pdf" && ocrMixed) {
            PDFBoxResourceLoader.init(getApplication())
            val empty = withContext(Dispatchers.IO) {
                PdfPages(bytes, getApplication<Application>().cacheDir).use { OcrDocuments.pdfPagesNeedingOcr(bytes, it.pageCount, mixed = true) }
            }
            if (empty > 0 && askOcr(tNow("$empty page(s) of the PDF have no text (scanned?). Read them with text recognition?", "$empty Seite(n) des PDFs enthalten keinen Text (gescannt?). Mit Texterkennung lesen?"))) {
                reviewAfterOcr(name, bytes)
            }
        }
        val read = withContext(Dispatchers.IO) { readInput(doc) }
        if (ask && runCatching { LanguageDetector.checkHasText(read.second) }.isFailure &&
            askOcr(tNow("The document has no readable text, probably scanned pages. Start text recognition?", "Das Dokument enthält keinen lesbaren Text, vermutlich gescannte Seiten. Texterkennung starten?"))
        ) reviewAfterOcr(name, bytes)
        return read
    }

    /** Abschnitt „Texterkennung“: eine Datei erkennen, ohne gleich zu übersetzen. */
    fun recognizeFile(uri: Uri) = startOcr {
        val (name, bytes) = withContext(Dispatchers.IO) { readBytes(uri) }
        if (DocumentReader.extensionOf(name) !in OcrDocuments.OCR_EXTENSIONS) {
            throw IllegalArgumentException(tNow("Please choose a PDF, EPUB, DOCX or JPG/PNG file.", "Bitte ein PDF, EPUB, DOCX oder JPG/PNG wählen."))
        }
        name to recognizeBytes(name, bytes)
    }

    /** Abschnitt „Texterkennung“: alle JPG/PNG eines Ordners in natürlicher Reihenfolge. */
    fun recognizeFolder(tree: Uri) = startOcr {
        val resolver = getApplication<Application>().contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val found = mutableMapOf<String, String>()
        withContext(Dispatchers.IO) {
            resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    if (OcrDocuments.isImage(name)) found[name] = c.getString(0)
                }
            }
        }
        val names = OcrDocuments.naturalOrder(found.keys.toList())
        val collector = ImageCollector()
        val folder = DocumentsContract.getTreeDocumentId(tree).substringAfterLast('/').substringAfterLast(':').ifEmpty { tNow("Images", "Bilder") }
        folder to (collector to recognize(collector) { engine, progress ->
            OcrDocuments.recognizeImages(names, { i ->
                resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, found.getValue(names[i])))?.use { it.readBytes() }
                    ?: throw IllegalStateException(names[i])
            }, engine, progress)
        })
    }

    private fun wordListFile(code: String): File = File(ocrDataDir(), OcrWordLists.fileName(code))

    private fun userWordsFile(): File = File(ocrDataDir(), "eigene_woerter.txt")

    /** Ergebnis der Erkennung in den Prüfschritt: Text, Seitenbilder, Wörterbuch (Liste, Glossar, eigene Wörter), Markierungen. */
    private suspend fun showOcrResult(name: String, collector: ImageCollector, result: OcrResult) {
        ocrImages = collector
        ocrViews = result.views
        ocrPageCount = result.views.size
        ocrPage = 0
        ocrMark = null
        ocrName = name
        ocrText = result.text
        ocrLanguage = result.language
        checker = buildChecker(result.language)
        ocrWordsMissing = wordsMissing(result.language)
        val figures = imageIds(result.text).size
        val language = result.language?.let { " (${Languages.name(it)})" }.orEmpty()
        ocrInfo = if (result.text.isBlank()) tNow("No text was recognized.", "Es wurde kein Text erkannt.")
        else tNow("$name$language: ${result.pages} page(s), ${result.text.length} characters, $figures image(s). Marked words are unknown to the dictionary.",
            "$name$language: ${result.pages} Seite(n), ${result.text.length} Zeichen, $figures Abbildung(en). Markierte Wörter kennt das Wörterbuch nicht.")
        refreshOcrCheck()
    }

    /** Fehlt eine Wörterliste zu den gewählten Sprachen (der Knopf „Fehlende Sprachen laden“ lädt auch sie)? */
    fun ocrWordListsMissing(): Boolean = ocrLanguages.any { OcrWordLists.has(it) && !wordListFile(it).isFile }

    private fun wordsMissing(language: String?): Boolean =
        (language?.let { listOf(it) } ?: ocrLanguages).any { OcrWordLists.has(it) && !wordListFile(it).isFile }

    /** Wörterbuch für den Prüfschritt: Liste der erkannten Sprache (sonst der gewählten), Glossar, eigene Wörter. */
    private suspend fun buildChecker(language: String?): WordChecker = withContext(Dispatchers.IO) {
        val codes = language?.let { listOf(it) } ?: ocrLanguages
        val words = codes.flatMap { code -> wordListFile(code).takeIf { it.isFile }?.readLines().orEmpty() }
        val extra = (runCatching { userWordsFile().readLines() }.getOrDefault(emptyList()) +
            parseGlossary(glossary).keys.flatMap { term -> WordChecker.TOKEN.findAll(term).map { it.value }.toList() })
            .map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toMutableSet()
        WordChecker(words, extra, compounds = "de" in codes)
    }

    /** Nach dem Laden einer Wörterliste: Prüfschritt mit der neuen Liste wiederholen. */
    private fun reloadOcrChecker() {
        viewModelScope.launch {
            checker = buildChecker(ocrLanguage)
            ocrWordsMissing = wordsMissing(ocrLanguage)
            refreshOcrCheck()
        }
    }

    /** Markierungen und Qualität neu berechnen (nach Änderungen am Text, verzögert). */
    private fun refreshOcrCheck(delayMs: Long = 0) {
        checkJob?.cancel()
        checkJob = viewModelScope.launch {
            if (delayMs > 0) delay(delayMs)
            val text = ocrText
            val page = ocrPage
            val (problems, quality) = withContext(Dispatchers.Default) {
                if (!checker.available) return@withContext emptyList<OcrProblem>() to (
                    if (ocrWordsMissing) tNow("Word list missing: without it nothing is marked and no quality is estimated.",
                        "Wörterliste fehlt: ohne sie wird nichts markiert und keine Qualität geschätzt.")
                    else tNow("There is no word list for this language: nothing is marked.", "Für diese Sprache gibt es keine Wörterliste: es wird nichts markiert."))
                val (known, total) = checker.quality(text)
                var line = if (total == 0) tNow("Quality: cannot be estimated", "Qualität: nicht schätzbar")
                else tNow("Quality: ${Math.round(100.0 * known / total)} % ($known of $total words known)",
                    "Qualität: ${Math.round(100.0 * known / total)} % ($known von $total Wörtern bekannt)")
                ocrViews.getOrNull(page)?.let { view ->
                    val (pk, pt) = checker.quality(view.lines.joinToString(" ") { it.text })
                    if (pt > 0) line += tNow(" · page ${page + 1}: ", " · Seite ${page + 1}: ") + "${Math.round(100.0 * pk / pt)} %"
                }
                val found = checker.problems(text)
                found to line + tNow(" · ${found.size} marked", " · ${found.size} markiert")
            }
            if (ocrText == text) {
                ocrProblems = problems
                ocrQuality = quality
            }
        }
    }

    fun ocrPreview(index: Int): ByteArray? = ocrViews.getOrNull(index)?.image

    fun ocrView(index: Int): PageView? = ocrViews.getOrNull(index)

    fun ocrShowPage(index: Int) {
        val page = index.coerceIn(0, maxOf(ocrViews.size - 1, 0))
        if (page != ocrPage) ocrMark = null
        ocrPage = page
        refreshOcrCheck()
    }

    private fun locateInImage(start: Int, end: Int) {
        val text = ocrText
        val found = WordChecker.locate(ocrViews, text.substring(start, end), text.substring(maxOf(0, start - 40), minOf(text.length, end + 40)), ocrPage)
            ?: return
        ocrPage = found.first
        ocrMark = ocrViews[found.first].lines[found.second]
    }

    /** Nächstes (1) oder voriges (−1) markiertes Wort nach [from]; zeigt es im Seitenbild. */
    fun ocrJump(direction: Int, from: Int): OcrProblem? {
        val problems = ocrProblems
        if (problems.isEmpty()) return null
        val target = if (direction > 0) problems.firstOrNull { it.start > from } ?: problems.first()
        else problems.lastOrNull { it.start < from } ?: problems.last()
        locateInImage(target.start, target.end)
        return target
    }

    /** Wort (unbekannte Teile) ins eigene Wörterbuch: gilt künftig als bekannt. */
    fun addOcrWord(word: String) {
        val parts = word.split('-', '‐', ' ').filter { it.isNotBlank() && !checker.isKnown(it) }
        if (parts.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val file = userWordsFile()
            val words = (runCatching { file.readLines() }.getOrDefault(emptyList()) + parts.map { it.lowercase() }).map { it.trim() }.filter { it.isNotEmpty() }.toSortedSet()
            file.parentFile?.mkdirs()
            file.writeText(words.joinToString("\n"))
        }
        parts.forEach { checker.extra += it.lowercase() }
        val known = word.lowercase()
        ocrProblems = ocrProblems.filter { it.word.lowercase() != known }
        refreshOcrCheck()
    }

    /** Ersetzt genau eine Stelle (das geprüfte Wort), wenn dort noch [expected] steht. */
    fun replaceOcrRange(start: Int, end: Int, expected: String, replacement: String) {
        val text = ocrText
        if (end > text.length || text.substring(start, end) != expected) return
        val shift = replacement.length - (end - start)
        ocrText = text.substring(0, start) + replacement + text.substring(end)
        ocrProblems = ocrProblems.filter { it.start != start }.map { if (it.start > start) it.copy(start = it.start + shift, end = it.end + shift) else it }
        refreshOcrCheck()
    }

    /** Ersetzt ein Wort (nur ganze Wörter) im ganzen Text; liefert die Zahl der Stellen. */
    fun replaceOcrWord(old: String, new: String): Int {
        if (old.isBlank()) return 0
        val pattern = Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(old) + "(?![\\p{L}\\p{N}_])")
        val count = pattern.findAll(ocrText).count()
        if (count > 0) {
            ocrText = pattern.replace(ocrText, Regex.escapeReplacement(new))
            refreshOcrCheck()
        }
        return count
    }

    private fun startOcr(work: suspend () -> Pair<String, Pair<ImageCollector, OcrResult>>) {
        if (running) return
        if (installedOcrLanguages().isEmpty()) {
            message = tNow("Load a language for text recognition first.", "Zuerst eine Sprache für die Texterkennung laden.")
            return
        }
        job = viewModelScope.launch {
            running = true
            ocrRunning = true
            status = tNow("Text recognition starts…", "Texterkennung startet…")
            progress = 0f
            GenerationService.start(getApplication())
            try {
                val (name, outcome) = work()
                val (collector, result) = outcome
                showOcrResult(name, collector, result)
                status = tNow("Text recognition finished.", "Texterkennung abgeschlossen.")
                progress = 1f
            } catch (e: CancellationException) {
                status = tNow("Cancelled.", "Abgebrochen.")
                throw e
            } catch (e: Exception) {
                android.util.Log.w("AiChatOcr", "Texterkennung fehlgeschlagen", e)
                val text = e.message ?: e.toString()
                status = tNow("Error: $text", "Fehler: $text") // bleibt auf der Karte OCR stehen (die Meldung unten verschwindet nach Sekunden)
                message = text
            } finally {
                running = false
                ocrRunning = false
                GenerationService.stop(getApplication())
            }
        }
    }

    /** Läuft gerade eine Texterkennung (nicht eine Übersetzung)? Für Fortschritt und „Abbrechen“ auf der Karte OCR. */
    var ocrRunning by mutableStateOf(false)
        private set

    fun editOcrText(text: String) {
        if (text == ocrText) return
        ocrText = text
        refreshOcrCheck(delayMs = 600)
    }

    fun stripOcrImages() {
        val count = imageIds(ocrText).size
        ocrText = OcrLayout.stripImages(ocrText)
        ocrInfo = tNow("$count image(s) removed.", "$count Bild(er) entfernt.")
        refreshOcrCheck()
    }

    fun suggestedOcrFileName(format: ExportFormat): String =
        "${ocrName.substringBeforeLast('.').ifEmpty { tNow("Text recognition", "Texterkennung") }}.${format.extension}"

    fun exportOcr(format: ExportFormat, uri: Uri) {
        val content = ocrText.trim()
        if (content.isEmpty()) return
        val lookup = ocrImages.images
        val title = ocrName.substringBeforeLast('.').ifEmpty { tNow("Text recognition", "Texterkennung") }
        val language = ocrLanguage ?: langSource
        viewModelScope.launch {
            message = withContext(Dispatchers.IO) {
                try {
                    PDFBoxResourceLoader.init(getApplication())
                    val out = getApplication<Application>().contentResolver.openOutputStream(uri, "w")
                        ?: throw IllegalStateException(tNow("The target cannot be written.", "Ziel kann nicht geschrieben werden."))
                    out.use { Exporters.export(format, content, title, language, it) { id -> lookup[id] } }
                    tNow("Saved.", "Gespeichert.")
                } catch (e: Exception) {
                    tNow("Saving failed: ", "Speichern fehlgeschlagen: ") + (e.message ?: e.toString())
                }
            }
        }
    }

    /** Erkannten Text als Dokument wählen und übersetzen (die erkannte Sprache wird die Originalsprache). */
    fun translateOcr() {
        if (running || ocrText.isBlank()) return
        ocrLanguage?.let { if (it != langSource && it != langTarget) setLanguages(it, langTarget) }
        input = TranslateInput(ocrName, text = ocrText, ocr = true)
        start()
    }

    /** Neues Textstück der laufenden Übersetzung ans Ende des Abschnitts hängen (der Abschnitt entsteht beim ersten Stück). */
    private fun appendDelta(chunk: Chunk, delta: String) {
        val position = sections.indexOfFirst { it.index == chunk.index }
        if (position < 0) {
            sections = sections + TranslateSection(chunk.index, chunk.text, delta, live = true)
            status = tNow("Section ${chunk.index}/$total is being translated…$etaSuffix", "Abschnitt ${chunk.index}/$total wird übersetzt…$etaSuffix")
        } else {
            sections = sections.toMutableList().also { it[position] = it[position].copy(translation = it[position].translation + delta) }
        }
    }

    /** Ein unterbrochener Abschnitt bleibt stehen, wird aber in den Hinweisen markiert; beim Fortsetzen wird er neu übersetzt. */
    private fun markLiveIncomplete(reason: String) {
        sections = sections.map { if (it.live) it.copy(live = false, warnings = it.warnings + reason) else it }
    }

    // --- Ergebnis ----------------------------------------------------------------------------------

    /** Die Übersetzung als ein Text (Absätze durch Leerzeilen, Überschriften als Markdown, Bilder als Platzhalter). */
    fun translationText(): String = sections.joinToString("\n\n") { it.translation }.trim()

    /** Wie [translationText], mit „[PRÜFEN …]“ vor Abschnitten mit offenen Hinweisen (wenn [markSuspect] gilt); nur für den Export. */
    private fun exportContent(): String {
        if (!markSuspect) return translationText()
        return sections.joinToString("\n\n") { s ->
            val notes = notesFor(s)
            if (notes.isEmpty()) s.translation
            else "[${tNow("CHECK", "PRÜFEN")} – ${tNow("section", "Abschnitt")} ${s.index}: ${notes.joinToString("; ")}]\n\n${s.translation}"
        }.trim()
    }

    /** Der Text zum Vorlesen: ohne Markdown-Zeichen und ohne Bildplatzhalter. */
    fun readableText(): String = toPlainText(parseBlocks(translationText()))

    fun thumbnail(id: Int): ByteArray? = images.load(id)?.bytes

    fun suggestedFileName(format: ExportFormat): String {
        val base = documentName.substringBeforeLast('.').ifEmpty { tNow("Translation", "Übersetzung") }
        return "$base (${Languages.normalizeCode(runConfig.langTarget)}).${format.extension}"
    }

    fun export(format: ExportFormat, uri: Uri) {
        val content = exportContent()
        if (content.isEmpty()) {
            message = tNow("There is no translation yet.", "Es gibt noch keine Übersetzung.")
            return
        }
        val title = documentName.substringBeforeLast('.').ifEmpty { tNow("Translation", "Übersetzung") }
        val language = runConfig.langTarget
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    PDFBoxResourceLoader.init(getApplication())
                    val out = getApplication<Application>().contentResolver.openOutputStream(uri, "w")
                        ?: throw IllegalStateException(tNow("The target cannot be written.", "Ziel kann nicht geschrieben werden."))
                    out.use { Exporters.export(format, content, title, language, it, images::load) }
                    tNow("Saved.", "Gespeichert.")
                } catch (e: Exception) {
                    tNow("Saving failed: ", "Speichern fehlgeschlagen: ") + (e.message ?: e.toString())
                }
            }
            message = result
        }
    }

    // --- Sicherungsdatei: Übersetzung auf einem anderen Gerät fortsetzen -------------------------------

    fun suggestedSessionName(): String {
        val base = documentName.substringBeforeLast('.').ifEmpty { tNow("Translation", "Übersetzung") }
        return "$base (${Languages.normalizeCode(runConfig.langSource)}-${Languages.normalizeCode(runConfig.langTarget)})$SESSION_FILE_SUFFIX"
    }

    /** Speichert die fertigen und die offenen Abschnitte samt Glossar und Bildern in eine Datei (auch während des Laufs möglich). */
    fun saveSessionFile(uri: Uri) {
        val data = SessionFileData(
            documentName = documentName, langSource = runConfig.langSource, langTarget = runConfig.langTarget, total = total, glossary = glossary,
            sections = sections.filter { !it.live }.map { SessionSection(it.index, it.source, it.translation, it.warnings) },
            pending = pending,
        )
        if (data.sections.isEmpty() && data.pending.isEmpty()) {
            message = tNow("There is nothing to save yet.", "Es gibt noch nichts zu speichern.")
            return
        }
        viewModelScope.launch {
            message = withContext(Dispatchers.IO) {
                try {
                    val out = getApplication<Application>().contentResolver.openOutputStream(uri, "w")
                        ?: throw IllegalStateException(tNow("The target cannot be written.", "Ziel kann nicht geschrieben werden."))
                    out.use { writeSessionFile(data.copy(images = images.all()), it) }
                    tNow("Session saved: ${data.sections.size} sections done, ${data.pending.size} open.", "Sitzung gespeichert: ${data.sections.size} Abschnitte fertig, ${data.pending.size} offen.")
                } catch (e: Exception) {
                    tNow("Saving failed: ", "Speichern fehlgeschlagen: ") + (e.message ?: e.toString())
                }
            }
        }
    }

    /** Lädt eine Sicherungsdatei (von diesem oder einem anderen Gerät, auch vom PC); danach geht es mit „Fortsetzen“ weiter. */
    fun loadSessionFile(uri: Uri) {
        if (running) return
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalArgumentException(tNow("The file cannot be opened.", "Die Datei lässt sich nicht öffnen."))
                    readSessionFile(bytes)
                }
            }
            val data = loaded.getOrElse { message = it.message ?: it.toString(); return@launch }
            if (data.sections.isEmpty() && data.pending.isEmpty()) {
                message = tNow("The file contains no translation.", "Die Datei enthält keine Übersetzung.")
                return@launch
            }
            withContext(Dispatchers.IO) { images.replaceAll(data.images) }
            documentName = data.documentName
            sections = data.sections.map { TranslateSection(it.index, it.source, it.translation, it.warnings) }
            pending = data.pending
            total = data.total.takeIf { it > 0 } ?: (data.sections.size + data.pending.size)
            progress = data.sections.size.toFloat() / total.coerceAtLeast(1)
            error = ""
            liveSent = 0
            input = null
            setLanguages(data.langSource, data.langTarget)
            runConfig = runConfig.copy(langSource = data.langSource, langTarget = data.langTarget)
            if (data.glossary.isNotBlank()) changeGlossary(data.glossary)
            status = tNow("Session loaded.", "Sitzung geladen.")
            message = tNow(
                "Session loaded: ${data.sections.size} sections done, ${data.pending.size} open. “Continue” goes on where it stopped.",
                "Sitzung geladen: ${data.sections.size} Abschnitte fertig, ${data.pending.size} offen. „Fortsetzen“ macht dort weiter.",
            )
            saveNow()
        }
    }

    /** Sprachcode der Übersetzung (für die Stimme beim Vorlesen). */
    fun targetLanguage(): String = Languages.normalizeCode(runConfig.langTarget.ifEmpty { langTarget })

    fun discard() {
        if (running) return
        sections = emptyList()
        pending = emptyList()
        total = 0
        progress = 0f
        error = ""
        documentName = ""
        status = ""
        viewModelScope.launch { withContext(Dispatchers.IO) { sessionStore.clear(); images.clear() } }
    }

    // --- Sitzung sichern ---------------------------------------------------------------------------

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DELAY_MS)
            saveNow()
        }
    }

    private suspend fun saveNow() = withContext(Dispatchers.IO) {
        if (sections.isEmpty() && pending.isEmpty()) {
            sessionStore.clear()
        } else {
            sessionStore.save(
                SavedSession(
                    documentName = documentName, langSource = runConfig.langSource, langTarget = runConfig.langTarget,
                    sections = sections.map { SavedSection(it.index, it.source, it.translation, it.warnings) },
                    pending = pending, total = total, error = error,
                ),
            )
        }
    }

    private companion object {
        const val SAVE_DELAY_MS = 600L
    }
}

/** Die Texterkennung im Übersetzungslauf ist fertig: der Lauf endet, das Ergebnis wartet im Abschnitt „Texterkennung“ auf die Prüfung. */
class OcrReviewRequested : Exception("text recognition finished")
