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
import app.aichatmcp.core.AppJson
import app.aichatmcp.core.BACKEND_LOCAL
import app.aichatmcp.core.BACKEND_SERVER
import app.aichatmcp.core.BookCast
import app.aichatmcp.core.Config
import app.aichatmcp.core.ContextProbe
import app.aichatmcp.core.FigureAnalyst
import app.aichatmcp.core.FigureHit
import app.aichatmcp.core.FigureProfile
import app.aichatmcp.core.FigureText
import app.aichatmcp.core.FigureWeb
import app.aichatmcp.core.LANGUAGE_DE
import app.aichatmcp.core.OkHttpFetcher
import app.aichatmcp.core.OwnCa
import app.aichatmcp.core.ServerFallback
import app.aichatmcp.core.Persona
import app.aichatmcp.core.Providers
import app.aichatmcp.core.StepModel
import app.aichatmcp.core.ToolError
import app.aichatmcp.core.WebFigure
import app.aichatmcp.core.WebsearchServer
import app.aichatmcp.core.translate.ImageAsset
import app.aichatmcp.core.translate.ImageCollector
import app.aichatmcp.core.translate.extensionForMime
import app.aichatmcp.core.translate.removeImageTokens
import app.aichatmcp.core.translate.sniffImageSize
import app.aichatmcp.core.translate.sniffMime
import app.aichatmcp.local.ModelFallback
import app.aichatmcp.local.effectiveConfig
import app.aichatmcp.translate.DocumentReader
import app.aichatmcp.ui.tNow
import app.aichatmcp.work.GenerationService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import java.io.File

/** Wie viel Text der Figur das Modell liest (Zeichen). Mehr = genauer, aber je 12000 Zeichen eine Anfrage mehr. */
enum class FigureDepth(val chars: Int) { QUICK(9_000), NORMAL(30_000), THOROUGH(80_000) }

/** Companion aus einer Buch-, Film- oder Manga-Figur: aus einem Buch (Datei) oder aus dem Netz. Der Companion entsteht erst, wenn der Nutzer das Blatt geprüft hat. */
class FigureViewModel(app: Application) : AndroidViewModel(app) {
    private val storage = openStorage(app)
    private val fallback = ModelFallback.shared(app)

    /** Beim Start des Arbeitsgangs war der Server nicht erreichbar: Das Modell auf dem Handy wertet aus. */
    var onPhone by mutableStateOf(false)
        private set
    private val prefs = app.getSharedPreferences("figures", Context.MODE_PRIVATE)
    private val imageDir = File(app.cacheDir, "figure_images")

    var running by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var error by mutableStateOf("")
        private set
    var live by mutableStateOf("")
        private set

    // Eingaben: hier statt im Bildschirm, weil der Fortschritt das Formular ersetzt und es danach wieder so dastehen soll
    var webTab by mutableStateOf(false)
    var otherName by mutableStateOf("")
    var webNameInput by mutableStateOf("")
    var webWorkInput by mutableStateOf("")
    var webEngine by mutableStateOf(false)

    // --- Buch ---
    var bookName by mutableStateOf("")
        private set
    var hits by mutableStateOf<List<FigureHit>>(emptyList())
        private set
    private var bookText = ""
    private var bookWithImages = ""
    private var bookImages = emptyMap<Int, File>()

    // --- Netz ---
    var webHits by mutableStateOf<List<WebFigure>>(emptyList())
        private set
    var webChosen by mutableStateOf<Set<Int>>(emptySet())
        private set
    var webNotes by mutableStateOf<List<String>>(emptyList())
        private set
    private var webName = ""
    private var webWork = ""

    // --- Ergebnis ---
    var profile by mutableStateOf<FigureProfile?>(null)
    var images by mutableStateOf<List<File>>(emptyList())
        private set
    var image by mutableStateOf<File?>(null)
    private var source = ""

    var depth by mutableStateOf(FigureDepth.NORMAL)
    var modelChoice by mutableStateOf(prefs.getString("model", "").orEmpty())
        private set

    private var analyst: FigureAnalyst? = null

    fun setModel(choice: String) {
        modelChoice = choice
        prefs.edit().putString("model", choice).apply()
    }

    fun externalLabel(): String {
        val c = storage.loadConfig()
        val host = runCatching { java.net.URI(c.baseUrl).host }.getOrNull().orEmpty()
        return listOf(c.model, host).filter { it.isNotBlank() }.joinToString(" @ ")
    }

    fun localLabel(): String = storage.loadConfig().let { it.localModelName.ifEmpty { it.localModel.substringAfterLast('/') } }

    private fun language(): String = if (storage.loadConfig().uiLanguage == LANGUAGE_DE) "Deutsch" else "English"

    private fun chosenConfig(): Config {
        val base = storage.loadConfig()
        return effectiveConfig(
            when (modelChoice) {
                "local" -> base.copy(backend = BACKEND_LOCAL)
                "server" -> base.copy(backend = BACKEND_SERVER)
                else -> base
            },
        ).let { if (onPhone && ServerFallback.available(it)) ServerFallback.local(it) else it }
    }

    private fun modelProblem(): String? {
        val cfg = chosenConfig()
        return when {
            cfg.backend == BACKEND_LOCAL && cfg.localModel.isEmpty() ->
                tNow("Please choose a model on this phone in the settings first.", "Bitte zuerst in den Einstellungen ein Modell auf dem Handy wählen.")
            cfg.backend != BACKEND_LOCAL && cfg.baseUrl.isBlank() ->
                tNow("Please enter the external model (URL) in the settings first.", "Bitte zuerst in den Einstellungen das externe Modell (URL) eintragen.")
            else -> null
        }
    }

    private fun newAnalyst() = FigureAnalyst {
        val cfg = chosenConfig()
        StepModel(fallback.plain(cfg), cfg, cfg.model)
    }.also { analyst = it }

    private suspend fun contextTokens(): Int = withContext(Dispatchers.IO) {
        val cfg = chosenConfig()
        if (cfg.backend == BACKEND_LOCAL) cfg.contextTokens
        else runCatching { ContextProbe.probe(cfg.baseUrl, cfg.apiKey, cfg.model, OwnCa.client(OkHttpClient(), cfg.caPem)) }.getOrNull() ?: cfg.contextTokens
    }

    /** Ein Arbeitsgang: Zustand setzen, Dienst starten, Fehler anzeigen. [block] liefert die Statuszeile am Ende. */
    private fun work(first: String, block: suspend () -> String) {
        if (running) return
        running = true
        error = ""
        live = ""
        status = first
        GenerationService.start(getApplication())
        viewModelScope.launch {
            try {
                onPhone = false
                val cfg = chosenConfig()
                onPhone = fallback.resolve(cfg).backend != cfg.backend
                status = block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: e::class.simpleName.orEmpty()
                status = ""
            } finally {
                running = false
                live = ""
                analyst = null
                GenerationService.stop(getApplication())
            }
        }
    }

    fun stop() {
        status = tNow("Stopping…", "Halte an…")
        analyst?.cancel()
    }

    private fun stopped() = tNow("Stopped.", "Angehalten.")

    // --- Buch -----------------------------------------------------------------------------------------------

    fun openBook(uri: Uri) = work(tNow("Reading the book…", "Lese das Buch…")) {
        val resolver = getApplication<Application>().contentResolver
        hits = emptyList()
        profile = null
        val (name, raw) = withContext(Dispatchers.IO) {
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Buch.txt"
            val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw ToolError(tNow("The file cannot be read.", "Die Datei ist nicht lesbar."))
            val collector = ImageCollector(download = false)
            val text = DocumentReader.read(name, bytes, collector)
            bookImages = saveImages(collector.images)
            name to text
        }
        bookName = name
        bookWithImages = raw
        bookText = withContext(Dispatchers.Default) { removeImageTokens(raw) }
        if (bookText.count { it.isLetter() } < 500) {
            throw ToolError(tNow("The file contains hardly any text (a scan?). Run it through text recognition first and load the result here.",
                "Die Datei enthält kaum Text (ein Scan?). Lass sie zuerst durch die Texterkennung laufen und lade das Ergebnis hier."))
        }
        status = tNow("Looking for characters…", "Suche Figuren…")
        val candidates = withContext(Dispatchers.Default) { FigureText.candidates(bookText) }
        var names = candidates
        var note = ""
        if (candidates.isNotEmpty()) {
            // Ohne Modell bleibt die Liste stehen (mit Orten und anderen Hauptwörtern darin): auswählen kann der Nutzer trotzdem
            val problem = modelProblem()
            val filtered = if (problem != null) null else try {
                newAnalyst().ask(BookCast.filterPrompt(candidates, language() == "Deutsch"), 250, 0.2)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note = " " + tNow("The model could not check the names", "Das Modell konnte die Namen nicht prüfen") + " (${e.message})."
                null
            }
            BookCast.parseNames(filtered.orEmpty(), candidates).takeIf { it.isNotEmpty() }?.let { names = it }
            if (problem != null) note = " $problem"
        }
        hits = withContext(Dispatchers.Default) { FigureText.merge(bookText, names) }
        if (hits.isEmpty()) tNow("No names found. Enter a name below.", "Keine Namen gefunden. Gib unten einen Namen ein.") + note
        else tNow("${hits.size} characters found. Tap one.", "${hits.size} Figuren gefunden. Tippe eine an.") + note
    }

    /** Bilder als Dateien; winzige (Zierleisten) und Formate, die Android nicht anzeigt, fallen weg. */
    private fun saveImages(all: Map<Int, ImageAsset>): Map<Int, File> {
        imageDir.deleteRecursively()
        imageDir.mkdirs()
        return all.filterValues { it.mime != "image/svg+xml" && (sniffImageSize(it.bytes)?.let { (w, h) -> w >= 120 && h >= 120 } ?: false) }
            .mapValues { (id, asset) -> File(imageDir, "$id.${extensionForMime(asset.mime)}").also { it.writeBytes(asset.bytes) } }
    }

    fun analyzeHit(hit: FigureHit) {
        modelProblem()?.let { error = it; return }
        work(tNow("Collecting passages about ${hit.name}…", "Suche Stellen zu ${hit.name}…")) {
            val passages = withContext(Dispatchers.Default) { FigureText.passages(bookText, hit.aliases, depth.chars) }
            if (passages.isEmpty()) throw ToolError(tNow("“${hit.name}” does not occur in the book.", "„${hit.name}“ kommt im Buch nicht vor."))
            val near = withContext(Dispatchers.Default) { FigureText.imagesFor(bookWithImages, hit.aliases) }
            val work = bookName.substringBeforeLast('.')
            source = tNow("Character from the book", "Figur aus dem Buch") + " „$work“"
            finish(hit.name, hit.aliases, work, passages, near.mapNotNull { bookImages[it] }.take(MAX_IMAGES), web = false)
        }
    }

    /** Eine Figur, die nicht in der Liste steht (z. B. nur mit Spitznamen genannt); mehrere Namen mit Komma. */
    fun analyzeName(text: String) {
        val names = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (names.isEmpty()) return
        analyzeHit(FigureHit(names.first(), (names + if (names.size == 1) names.first().split(' ').filter { it.length > 2 } else emptyList()).distinct(), 0))
    }

    private suspend fun finish(name: String, aliases: List<String>, work: String, passages: List<String>, pictures: List<File>, web: Boolean): String {
        val batches = FigureText.batches(passages, FigureText.batchChars(contextTokens()))
        val result = newAnalyst().analyze(
            name, aliases, work, batches, language(), fromArticles = web,
            onStep = { step, total ->
                live = ""
                status = if (step < total) tNow("$name: reading passages, step $step of $total…", "$name: lese Textstellen, Schritt $step von $total…")
                else tNow("$name: writing the character sheet, step $step of $total…", "$name: schreibe das Figurenblatt, Schritt $step von $total…")
            },
            onText = { live = it.takeLast(500) },
        ) ?: return stopped()
        images = pictures
        image = if (web) pictures.firstOrNull() else null
        profile = result
        return tNow("Check the sheet, then create the companion.", "Prüfe das Blatt, dann lege den Companion an.")
    }

    // --- Netz -----------------------------------------------------------------------------------------------

    fun searchWeb(name: String, work: String, alsoWeb: Boolean) = work(tNow("Searching…", "Suche…")) {
        profile = null
        webHits = emptyList()
        webName = name.trim()
        webWork = work.trim()
        val german = language() == "Deutsch"
        val found = withContext(Dispatchers.IO) { FigureWeb.online(webSearch = if (alsoWeb) ::searchEngine else null).search(webName, webWork, german) }
        webHits = found.hits
        webNotes = found.notes
        // vorgewählt: Treffer, deren Titel die Figur nennt (AniList und der Artikel über sie), höchstens zwei
        val named = found.hits.indices.filter { i -> webName.split(' ').filter { it.length > 2 }.all { found.hits[i].title.contains(it, ignoreCase = true) } }
        webChosen = named.distinctBy { found.hits[it].source.substringBefore(" ·") }.take(2).ifEmpty { found.hits.indices.take(1) }.toSet()
        if (found.hits.isEmpty()) tNow("Nothing found. Check the spelling or add the work.", "Nichts gefunden. Prüfe die Schreibweise oder gib das Werk an.")
        else tNow("Choose the matching sources, then analyze.", "Wähle die passenden Quellen, dann auswerten.")
    }

    /** Die Websuche der App (SearXNG aus der Werkzeug-Einstellung, sonst DuckDuckGo). Verlangt sie eine Bestätigung, wird das gemeldet und nichts umgangen. */
    private fun searchEngine(query: String): String {
        val servers = runCatching { (AppJson.parseToJsonElement(storage.mcpJson()) as JsonObject)["mcpServers"] as? JsonObject }.getOrNull()
        val searxng = servers?.values?.mapNotNull { it as? JsonObject }?.firstOrNull { (it["builtin"] as? JsonPrimitive)?.contentOrNull == "websearch" }
            ?.let { (it["searxng"] as? JsonPrimitive)?.contentOrNull }
        val (text, failed) = WebsearchServer("websearch", searxng, OkHttpFetcher()).callTool("search", mapOf("query" to query), 30.0)
        if (failed) {
            throw ToolError(
                if ("human check" in text) tNow("blocked right now (the search engine asks for a human check). The other sources still work.",
                    "gerade blockiert (die Suchmaschine verlangt eine Bestätigung, dass ein Mensch sucht). Die anderen Quellen gehen trotzdem.")
                else text,
            )
        }
        return text
    }

    fun toggleWeb(index: Int) {
        webChosen = if (index in webChosen) webChosen - index else webChosen + index
    }

    fun analyzeWeb() {
        val chosen = webChosen.sorted().mapNotNull { webHits.getOrNull(it) }
        if (chosen.isEmpty()) return
        modelProblem()?.let { error = it; return }
        work(tNow("Loading the sources…", "Lade die Quellen…")) {
            val problems = mutableListOf<String>()
            val (texts, pictures) = withContext(Dispatchers.IO) {
                val web = FigureWeb.online()
                val each = depth.chars / chosen.size
                val texts = chosen.mapNotNull { hit ->
                    runCatching { web.load(hit, webName, each) }.onFailure { problems += "${hit.source}: ${it.message}" }.getOrNull()?.takeIf { it.isNotBlank() }
                }
                imageDir.deleteRecursively()
                imageDir.mkdirs()
                texts to chosen.mapNotNull { hit -> hit.image.takeIf { it.isNotEmpty() }?.let { FigureWeb.image(it) } }.mapIndexed { i, bytes ->
                    File(imageDir, "web$i.${extensionForMime(sniffMime(bytes) ?: "image/jpeg")}").also { it.writeBytes(bytes) }
                }
            }
            webNotes = problems
            if (texts.isEmpty()) throw ToolError(tNow("The chosen sources say nothing about “$webName”.", "In den gewählten Quellen steht nichts über „$webName“.") + problems.joinToString("") { "\n$it" })
            source = tNow("Sources", "Quellen") + ": " + chosen.joinToString("; ") { h -> listOf(h.source, h.url).filter { it.isNotEmpty() }.joinToString(" ") }
            finish(webName, listOf(webName), webWork, texts.flatMap { it.split("\n\n") }, pictures, web = true)
        }
    }

    // --- Ergebnis -------------------------------------------------------------------------------------------

    fun pickImage(uri: Uri) {
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    imageDir.mkdirs()
                    val out = File(imageDir, "own${System.currentTimeMillis()}.img")
                    getApplication<Application>().contentResolver.openInputStream(uri)!!.use { input -> out.outputStream().use { input.copyTo(it) } }
                    out
                }.getOrNull()
            }
            if (file == null) error = tNow("The picture cannot be read.", "Das Bild ist nicht lesbar.")
            else { images = listOf(file) + images; image = file }
        }
    }

    /** Der Companion aus dem geprüften Blatt, samt gewähltem Bild; null, wenn der Name fehlt. */
    suspend fun buildPersona(): Persona? {
        val p = profile?.takeIf { it.name.isNotBlank() } ?: return null
        val avatar = withContext(Dispatchers.IO) { image?.let { file -> runCatching { AvatarEncoder.encode(file.readBytes()) }.getOrNull() } }.orEmpty()
        return p.toPersona(language(), source, avatar)
    }

    /** Zurück zur Liste (der Figuren oder Treffer); das Buch bleibt geladen, damit man gleich die nächste Figur holen kann. */
    fun closeProfile() {
        profile = null
        images = emptyList()
        image = null
        status = ""
    }

    override fun onCleared() {
        analyst?.cancel()
    }

    private companion object {
        const val MAX_IMAGES = 40
    }
}
