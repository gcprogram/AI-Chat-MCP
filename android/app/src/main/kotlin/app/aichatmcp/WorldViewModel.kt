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
import app.aichatmcp.core.BACKEND_SERVER
import app.aichatmcp.core.BookAnswer
import app.aichatmcp.core.Config
import app.aichatmcp.core.ContextProbe
import app.aichatmcp.core.FigureText
import app.aichatmcp.core.LANGUAGE_DE
import app.aichatmcp.core.OwnCa
import app.aichatmcp.core.PlotPattern
import app.aichatmcp.core.PlotWorld
import app.aichatmcp.core.ServerFallback
import app.aichatmcp.core.StepModel
import app.aichatmcp.core.TextIndex
import app.aichatmcp.core.ToolError
import app.aichatmcp.core.WorldAnalyst
import app.aichatmcp.core.WorldPresets
import app.aichatmcp.core.WorldRule
import app.aichatmcp.core.WorldStore
import app.aichatmcp.core.translate.ImageCollector
import app.aichatmcp.core.translate.removeImageTokens
import app.aichatmcp.local.ModelFallback
import app.aichatmcp.local.effectiveConfig
import app.aichatmcp.translate.DocumentReader
import app.aichatmcp.ui.tNow
import app.aichatmcp.work.GenerationService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File

/** Der Ordner mit den Welten (Weltregeln, Plot-Muster, Bücher); auch die Formulare für Geschichten und Bücher lesen ihn. */
fun worldStore(context: Context) = WorldStore(File(context.filesDir, "worlds"))

/**
 * Welten und Plot-Regeln: von Hand schreiben oder aus Büchern herauslesen lassen. Die Bücher einer Welt liegen als Text in der Ablage, damit man später weitere
 * Fragen stellen kann. Was das Modell findet, ist erst ein Vorschlag; übernommen wird nur, was der Nutzer bestätigt.
 */
class WorldViewModel(app: Application) : AndroidViewModel(app) {
    private val storage = openStorage(app)
    private val store = worldStore(app)
    private val fallback = ModelFallback.shared(app)
    private val prefs = app.getSharedPreferences("world_models", Context.MODE_PRIVATE)

    var worlds by mutableStateOf<List<PlotWorld>>(emptyList())
        private set
    var world by mutableStateOf<PlotWorld?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    var onPhone by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var error by mutableStateOf("")
        private set
    var live by mutableStateOf("")
        private set

    var topic by mutableStateOf("")
    var depth by mutableStateOf(FigureDepth.NORMAL)

    var answer by mutableStateOf<BookAnswer?>(null)
        private set

    /** Vorschläge des Modells: Regeln mit Häkchen und ein Muster zum Ändern. */
    var foundRules by mutableStateOf<List<Pair<WorldRule, Boolean>>>(emptyList())
        private set
    var foundPattern by mutableStateOf<PlotPattern?>(null)

    var modelChoice by mutableStateOf(prefs.getString("model", "").orEmpty())
        private set

    private var analyst: WorldAnalyst? = null
    private var cancelled = false
    private var index: Pair<List<String>, TextIndex>? = null

    init {
        refresh()
    }

    fun refresh() {
        worlds = store.list()
    }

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

    private fun german() = storage.loadConfig().uiLanguage == LANGUAGE_DE

    // --- Welten -------------------------------------------------------------------------------------------------

    fun create(name: String, example: Boolean) {
        val title = name.trim().ifEmpty { if (example) tNow("Ghosts and horror", "Geister und Horror") else tNow("My world", "Meine Welt") }
        val (rules, patterns) = if (example) WorldPresets.horror(german()) else emptyList<WorldRule>() to emptyList<PlotPattern>()
        val w = PlotWorld(store.newId(title), title, System.currentTimeMillis(), rules, patterns)
        store.save(w)
        refresh()
        open(w.id)
    }

    fun open(id: String) {
        world = store.load(id)
        clearResults()
        topic = ""
        status = ""
        error = ""
        index = null
    }

    fun close() {
        if (running) return
        world = null
        index = null
        clearResults()
        refresh()
    }

    fun delete(id: String) {
        if (running) return
        store.delete(id)
        refresh()
    }

    fun edit(change: (PlotWorld) -> PlotWorld) {
        val w = world ?: return
        world = change(w).also { runCatching { store.save(it) } }
    }

    fun removeBook(name: String) {
        val w = world ?: return
        if (running) return
        world = store.removeBook(w, name)
        index = null
    }

    private fun clearResults() {
        answer = null
        foundRules = emptyList()
        foundPattern = null
    }

    // --- Vorschläge ---------------------------------------------------------------------------------------------

    fun toggleRule(i: Int) {
        foundRules = foundRules.mapIndexed { k, r -> if (k == i) r.first to !r.second else r }
    }

    fun changeRule(i: Int, text: String) {
        foundRules = foundRules.mapIndexed { k, r -> if (k == i) r.first.copy(text = text) to r.second else r }
    }

    fun discardRules() { foundRules = emptyList() }

    fun takeRules() {
        val chosen = foundRules.filter { it.second && it.first.text.isNotBlank() }.map { it.first.copy(text = it.first.text.trim()) }
        edit { w -> w.copy(rules = w.rules + chosen.filter { c -> w.rules.none { it.text == c.text } }) }
        foundRules = emptyList()
    }

    fun takePattern() {
        val p = foundPattern ?: return
        edit { w ->
            // zweites Muster mit demselben Namen: "Geisterbegegnung 2"
            val names = w.patterns.map { it.name }
            val name = if (p.name !in names) p.name else generateSequence(2) { it + 1 }.map { "${p.name} $it" }.first { it !in names }
            w.copy(patterns = w.patterns + p.copy(name = name, steps = p.steps.filter { it.text.isNotBlank() }))
        }
        foundPattern = null
    }

    // --- Modell -------------------------------------------------------------------------------------------------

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

    private suspend fun contextTokens(): Int = withContext(Dispatchers.IO) {
        val cfg = chosenConfig()
        if (cfg.backend == BACKEND_LOCAL) cfg.contextTokens
        else runCatching { ContextProbe.probe(cfg.baseUrl, cfg.apiKey, cfg.model, OwnCa.client(OkHttpClient(), cfg.caPem)) }.getOrNull() ?: cfg.contextTokens
    }

    private fun work(first: String, block: suspend () -> String) {
        if (running) return
        running = true
        cancelled = false
        error = ""
        live = ""
        status = first
        GenerationService.start(getApplication())
        viewModelScope.launch {
            try {
                status = block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: e::class.simpleName.orEmpty()
                status = ""
            } finally {
                running = false
                onPhone = false
                live = ""
                analyst = null
                GenerationService.stop(getApplication())
            }
        }
    }

    fun stop() {
        status = tNow("Stopping…", "Halte an…")
        cancelled = true
        analyst?.cancel()
    }

    private fun stopped() = tNow("Stopped.", "Angehalten.")

    fun addBook(uri: Uri) = work(tNow("Reading the book…", "Lese das Buch…")) {
        val w = world ?: return@work ""
        val resolver = getApplication<Application>().contentResolver
        val (name, text) = withContext(Dispatchers.IO) {
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Buch.txt"
            val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw ToolError(tNow("The file cannot be read.", "Die Datei ist nicht lesbar."))
            name to removeImageTokens(DocumentReader.read(name, bytes, ImageCollector(download = false)))
        }
        if (text.count { it.isLetter() } < 500) {
            throw ToolError(tNow("The file contains hardly any text (a scan?). Run it through text recognition first and load the result here.",
                "Die Datei enthält kaum Text (ein Scan?). Lass sie zuerst durch die Texterkennung laufen und lade das Ergebnis hier."))
        }
        val updated = withContext(Dispatchers.IO) { store.addBook(world ?: w, name, text) }
        world = updated
        index = null
        tNow("“$name” is in the archive. Ask it something, or look for rules and patterns.", "„$name“ liegt in der Ablage. Stelle eine Frage, oder lass nach Regeln und Mustern suchen.")
    }

    /** Ein Auswertungslauf: Ablage bereitstellen, Server prüfen, dann [block]. */
    private fun analyze(block: suspend (WorldAnalyst) -> String?) {
        val w = world ?: return
        modelProblem()?.let { error = it; return }
        work(tNow("Searching the books…", "Durchsuche die Bücher…")) {
            onPhone = false
            val cfg = chosenConfig()
            onPhone = fallback.resolve(cfg).backend != cfg.backend
            val idx = index?.takeIf { it.first == w.books }?.second ?: withContext(Dispatchers.IO) { store.index(w) }.also { index = w.books to it }
            val batch = FigureText.batchChars(contextTokens())
            if (cancelled) return@work stopped()
            val a = WorldAnalyst(idx, if (german()) "Deutsch" else "English", batch, {
                val c = chosenConfig()
                StepModel(fallback.plain(c), c, c.model)
            }, onStep = { step, total ->
                live = ""
                status = tNow("Request $step of $total…", "Anfrage $step von $total…")
            }, onText = { live = it.takeLast(500) }).also { analyst = it }
            block(a) ?: stopped()
        }
    }

    fun ask() {
        val question = topic.trim()
        if (question.isEmpty()) return
        analyze { a ->
            answer = null
            a.ask(question, depth.chars)?.let {
                answer = it
                tNow("Answer below. You can take it over as rules or as a plot pattern.", "Antwort unten. Du kannst sie als Regeln oder als Plot-Muster übernehmen.")
            }
        }
    }

    /** Macht aus der angezeigten Antwort Regeln. Alle sind angehakt: Der Benutzer hat die Antwort gelesen und genau sie gewählt. */
    fun answerToRules() {
        val a = answer ?: return
        analyze { analyst ->
            analyst.rulesFrom(a)?.let { found ->
                foundRules = found.map { it to true }
                tNow("${found.size} rules made from the answer. Check them, then take them over.", "${found.size} Regeln aus der Antwort gemacht. Prüfe sie, dann übernehmen.")
            }
        }
    }

    fun answerToPattern() {
        val a = answer ?: return
        analyze { analyst ->
            analyst.patternFrom(a)?.let {
                foundPattern = it
                tNow("Pattern made from the answer. Check it, then take it over.", "Muster aus der Antwort gemacht. Prüfe es, dann übernehmen.")
            }
        }
    }

    fun findRules() {
        val subject = topic.trim()
        analyze { a ->
            a.rules(subject, depth.chars)?.let { found ->
                foundRules = found.map { it to it.evidence.isNotEmpty() } // ohne Zitat nur auf ausdrücklichen Wunsch
                tNow("${found.size} rules found. Check them, then take them over.", "${found.size} Regeln gefunden. Prüfe sie, dann übernehmen.")
            }
        }
    }

    /** [single]: der Ablauf genau einer Szene (Sub-Plot), sonst das Gemeinsame mehrerer. */
    fun findPattern(single: Boolean) {
        val subject = topic.trim()
        if (subject.isEmpty()) return
        val scenes = if (single) 1 else when (depth) { FigureDepth.QUICK -> 2; FigureDepth.NORMAL -> 4; FigureDepth.THOROUGH -> 8 }
        analyze { a ->
            a.pattern(subject, scenes)?.let {
                foundPattern = it
                tNow("Pattern found. Check it, then take it over.", "Muster gefunden. Prüfe es, dann übernehmen.")
            }
        }
    }

    override fun onCleared() {
        analyst?.cancel()
    }
}
