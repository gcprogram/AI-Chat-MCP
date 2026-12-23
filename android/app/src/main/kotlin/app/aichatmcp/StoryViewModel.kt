package app.aichatmcp

import android.app.Application
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.aichatmcp.core.BACKEND_LOCAL
import app.aichatmcp.core.BACKEND_SERVER
import app.aichatmcp.core.Config
import app.aichatmcp.core.ContextProbe
import app.aichatmcp.core.EntryKind
import app.aichatmcp.core.LlmBackend
import app.aichatmcp.core.LlmException
import app.aichatmcp.core.NarratorMode
import app.aichatmcp.core.OwnCa
import app.aichatmcp.core.ServerFallback
import app.aichatmcp.core.Persona
import app.aichatmcp.core.Providers
import app.aichatmcp.core.Story
import app.aichatmcp.core.StoryDirector
import app.aichatmcp.core.StoryEngine
import app.aichatmcp.core.StoryEntry
import app.aichatmcp.core.StoryExport
import app.aichatmcp.core.StoryFile
import app.aichatmcp.core.StoryLength
import app.aichatmcp.core.StoryMember
import app.aichatmcp.core.StoryPlanner
import app.aichatmcp.core.StoryPrompts
import app.aichatmcp.core.StoryProof
import app.aichatmcp.core.StoryChapter
import app.aichatmcp.core.StorySetup
import app.aichatmcp.core.StoryStore
import app.aichatmcp.core.StoryTurn
import app.aichatmcp.core.PlotWorld
import app.aichatmcp.core.WorldChoice
import app.aichatmcp.local.LocalLlm
import app.aichatmcp.local.ModelFallback
import app.aichatmcp.local.effectiveConfig
import app.aichatmcp.ui.tNow
import app.aichatmcp.work.GenerationService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException

/** Das Formular "Neue Geschichte": liegt im ViewModel, damit es den Abstecher zum Anlegen eines Companions übersteht. */
data class StoryDraft(
    val title: String = "",
    val selected: List<String> = emptyList(),
    val sheets: Map<String, String> = emptyMap(),
    val thoughts: Map<String, Boolean> = emptyMap(),
    val premise: String = "",
    val outline: String = "",
    val narrator: NarratorMode = NarratorMode.OMNISCIENT,
    val narratorMember: String = "",
    val orchestrate: Boolean = true,
    val directions: Boolean = false,
    val rounds: String = "6",
    val length: StoryLength = StoryLength.SHORT,
    /** Story-Modus: erst einen Kapitelplan erstellen (prüfen, ändern), dann Kapitel für Kapitel spielen. */
    val planned: Boolean = false,
    /** Weltregeln und Plot-Muster. */
    val world: WorldChoice = WorldChoice(),
)

/**
 * Gemeinsame Geschichten: anlegen, Schritt für Schritt vom Modell schreiben lassen (im Hintergrunddienst, jedes Ergebnis sofort gespeichert),
 * eingreifen (eigene Zeile, Regie, nächster Sprecher), fortsetzen und exportieren. Die Logik steht in `core/Story.kt`.
 */
class StoryViewModel(app: Application) : AndroidViewModel(app) {
    private val storage = openStorage(app)
    private val store = StoryStore(File(app.filesDir, "stories"))
    private val localLlm = LocalLlm.shared(app)
    private val fallback = ModelFallback.shared(app)

    /** Beim Start des Laufs war der Server nicht erreichbar: Das Modell auf dem Handy schreibt, bis der Lauf endet. */
    var onPhone by mutableStateOf(false)
        private set
    private val prefs = app.getSharedPreferences("story_models", Context.MODE_PRIVATE)

    var stories by mutableStateOf<List<Story>>(emptyList())
        private set
    var story by mutableStateOf<Story?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var error by mutableStateOf("")
        private set

    /** Wer gerade schreibt ("Haruka", "Erzähler", "Regie") und der wachsende Text. */
    var liveWho by mutableStateOf("")
        private set
    var live by mutableStateOf("")
        private set

    /** Kontextgröße des gewählten Modells und woher sie stammt (z. B. "8192 Token, vom Server gemeldet"). */
    var contextTokens by mutableStateOf(0)
        private set
    var contextInfo by mutableStateOf("")
        private set

    /** Größe des letzten Prompts (laut Server, sonst geschätzt). */
    var promptInfo by mutableStateOf("")
        private set

    var draft by mutableStateOf(StoryDraft())

    /** Modell: "" = wie in den Einstellungen, "local" = auf dem Handy, "server" = externes Modell. Alle Aufrufe einer Geschichte nutzen dasselbe (gemeinsamer Prompt-Anfang). */
    var modelChoice by mutableStateOf(prefs.getString("model", "").orEmpty())
        private set

    private var job: Job? = null
    private var engine: StoryEngine? = null
    private var stopAfterTurn = false

    init {
        refresh()
    }

    fun refresh() {
        stories = store.list()
    }

    fun setModel(choice: String) {
        modelChoice = choice
        prefs.edit().putString("model", choice).apply()
        refreshContext()
    }

    fun externalLabel(): String {
        val c = storage.loadConfig()
        val host = runCatching { java.net.URI(c.baseUrl).host }.getOrNull().orEmpty()
        return listOf(c.model, host).filter { it.isNotBlank() }.joinToString(" @ ")
    }

    fun localLabel(): String = storage.loadConfig().let { it.localModelName.ifEmpty { it.localModel.substringAfterLast('/') } }

    fun personas(): List<Persona> = storage.personas.list().map { storage.personas.load(it) }.sortedBy { it.name.lowercase() }

    fun avatarFile(personaId: String): File? = runCatching { storage.avatarFile(storage.personas.load(personaId)) }.getOrNull()

    fun persona(id: String): Persona? = runCatching { storage.personas.load(id) }.getOrNull()

    fun worlds(): List<PlotWorld> = worldStore(getApplication()).list()

    fun userName(): String = storage.loadConfig().userName

    /** Figurenblatt für das Formular (ausführlich; der Prompt kürzt es je nach Kontext). */
    fun defaultSheet(p: Persona): String = StoryPrompts.sheetOf(p, userName(), 1500)

    // --- Formular ----------------------------------------------------------------------------------------

    fun toggleMember(p: Persona) {
        val d = draft
        draft = if (p.id in d.selected) d.copy(selected = d.selected - p.id)
        else if (d.selected.size >= MAX_MEMBERS) d
        else d.copy(selected = d.selected + p.id, sheets = d.sheets + (p.id to (d.sheets[p.id] ?: defaultSheet(p))))
    }

    fun create(): Boolean {
        val d = draft
        if (d.selected.size < 2 || d.premise.isBlank()) return false
        val personas = d.selected.mapNotNull { persona(it) }
        if (personas.size < 2) return false
        val members = personas.map { p -> StoryMember(p.id, p.name.trim(), d.sheets[p.id] ?: defaultSheet(p), d.thoughts[p.id] ?: false) }
        val title = d.title.trim().ifEmpty { titleFrom(d.premise) }
        val rounds = (d.rounds.toIntOrNull() ?: 6).coerceIn(1, 100)
        val setup = StorySetup(
            premise = d.premise.trim(), outline = d.outline.trim(), narrator = d.narrator,
            narratorMember = if (d.narrator == NarratorMode.FIRST_PERSON) d.narratorMember.takeIf { it in d.selected } ?: members.first().personaId else "",
            orchestrate = d.orchestrate, directions = d.directions, rounds = rounds, length = d.length,
            language = personas.first().language.ifBlank { "Deutsch" }, userName = userName(),
            planned = d.planned && d.narrator != NarratorMode.NONE, world = d.world.resolve(worlds(), rounds),
        )
        val s = Story(store.newId(title), title, System.currentTimeMillis(), setup, members)
        store.save(s)
        story = s
        note = ""
        draft = StoryDraft()
        error = ""
        refresh()
        refreshContext()
        return true
    }

    /** Titel aus der Ausgangslage: der erste Satz, bei mehr als 60 Zeichen an einer Wortgrenze gekürzt. */
    private fun titleFrom(premise: String): String {
        val first = premise.trim().lines().first().trim().split(Regex("(?<=[.!?])\\s")).first().trim().trimEnd('.')
        if (first.length <= 60) return first
        val cut = first.take(60)
        return cut.substring(0, cut.lastIndexOf(' ').takeIf { it > 20 } ?: 60).trimEnd(',', ';', ' ') + " …"
    }

    fun open(id: String) {
        story = store.load(id)
        error = ""
        note = ""
        status = ""
        refreshContext()
    }

    fun close() {
        if (running) return
        story = null
        note = ""
        refresh()
    }

    fun delete(id: String) {
        if (running && story?.id == id) return
        store.delete(id)
        if (story?.id == id) story = null
        note = ""
        refresh()
    }

    private fun update(change: (Story) -> Story) {
        val s = story ?: return
        val updated = change(s)
        story = updated
        runCatching { store.save(updated) }
    }

    // --- Eingreifen ---------------------------------------------------------------------------------------

    /** Eigene Zeile des Nutzers (unter seinem Namen). */
    fun addUserLine(text: String) {
        if (text.isBlank() || running) return
        update { it.copy(entries = it.entries + StoryEntry(EntryKind.USER, text = text.trim())) }
    }

    /** Regie des Nutzers: geht an den Erzähler (oder ohne Erzähler an die nächste Figur), steht nicht in der Geschichte. */
    fun addDirection(text: String) {
        if (text.isBlank() || running) return
        update { it.copy(entries = it.entries + StoryEntry(EntryKind.USER_DIRECTION, text = text.trim())) }
    }

    /** Legt fest, wer als Nächstes dran ist ("" = der Erzähler bzw. die Regel entscheidet). */
    fun setNext(memberId: String) {
        if (running) return
        update { it.copy(nextSpeaker = memberId) }
    }

    fun removeEntry(index: Int) {
        if (running) return
        update { StoryDirector.removeEntry(it, index) }
    }

    /** Weitermachen nach dem Ende: [more] Runden dazu, [idea] (optional) als Regie für den Erzähler. Startet den Lauf. */
    fun continueStory(idea: String, more: Int) {
        if (running) return
        update { StoryDirector.continueWith(it, idea, more) }
        start()
    }

    // --- Kapitelplan (Story-Modus) ------------------------------------------------------------------------

    fun editBasis(text: String) {
        if (running) return
        update { it.copy(basis = text) }
    }

    fun editChapter(index: Int, title: String, text: String) {
        if (running) return
        update { s -> if (StoryPlanner.editable(s, index)) StoryPlanner.replaceChapter(s, index, StoryChapter(title, text, "")) else s }
    }

    /** Den ganzen Plan verwerfen und neu erstellen (nur bevor die Geschichte begonnen hat). */
    fun replan() {
        if (running) return
        val s = story ?: return
        if (s.entries.any { it.kind == EntryKind.NARRATION || it.kind == EntryKind.LINE }) return
        update { it.copy(plan = emptyList(), basis = "") }
        start()
    }

    /** Kapitel [index] neu planen lassen, mit [cascade] auch alle folgenden (jedes sieht die schon neu geplanten davor). */
    fun rewriteChapter(index: Int, hint: String, cascade: Boolean) {
        val s0 = story ?: return
        if (running || !StoryPlanner.editable(s0, index)) return
        error = ""
        running = true
        GenerationService.start(getApplication())
        job = viewModelScope.launch {
            val e = engine()
            try {
                val last = if (cascade) s0.plan.size - 1 else index
                for (i in index..last) {
                    val s = story ?: break
                    status = tNow("Planning chapter ${i + 1} again…", "Plane Kapitel ${i + 1} neu…")
                    liveWho = tNow("Plan", "Plan")
                    live = ""
                    val updated = e.rewriteChapter(s, i, if (i == index) hint else "") { live = it.takeLast(800) } ?: break
                    story = updated
                    withContext(Dispatchers.IO) { store.save(updated) }
                }
                status = tNow("Plan updated. Check it, then start.", "Plan geändert. Prüfe ihn, dann starten.")
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Throwable) {
                error = ex.message ?: ex::class.simpleName.orEmpty()
                status = tNow("Stopped by an error.", "Durch einen Fehler angehalten.")
            } finally {
                running = false
                onPhone = false
                live = ""
                liveWho = ""
                GenerationService.stop(getApplication())
            }
        }
    }

    private fun engine(): StoryEngine = engine ?: StoryEngine({ backendFor(chosenConfig()) }, { chosenConfig() }, { chosenConfig().model }).also { engine = it }

    // --- Modell und Kontext -------------------------------------------------------------------------------

    private fun chosenConfig(): Config {
        val base = storage.loadConfig()
        val chosen = when (modelChoice) {
            "local" -> base.copy(backend = BACKEND_LOCAL)
            "server" -> base.copy(backend = BACKEND_SERVER)
            else -> base
        }
        return effectiveConfig(chosen).let { if (onPhone && ServerFallback.available(it)) ServerFallback.local(it) else it }
    }

    /** Vor einem Lauf: Ist der Server da? Fällt er mittendrin aus, hält der Lauf an (alles Fertige ist gespeichert), statt das Modell zu wechseln. */
    private suspend fun checkServer() {
        onPhone = false
        val cfg = chosenConfig()
        onPhone = fallback.resolve(cfg).backend != cfg.backend
    }

    private fun backendFor(cfg: Config): LlmBackend = if (cfg.backend == BACKEND_LOCAL) localLlm.backend(cfg) else Providers.client(cfg.baseUrl, cfg.apiKey, cfg.caPem)

    /** Fragt die aktuelle Kontextgröße ab: am Handy die feste Grenze, bei eigenen Servern deren Angabe, sonst die Einstellung. */
    fun refreshContext() {
        viewModelScope.launch { measureContext() }
    }

    private suspend fun measureContext(): Int {
        val cfg = chosenConfig()
        val (tokens, source) = if (cfg.backend == BACKEND_LOCAL) {
            cfg.contextTokens to tNow("model on this phone", "Modell auf dem Handy")
        } else {
            val probed = withContext(Dispatchers.IO) { runCatching { ContextProbe.probe(cfg.baseUrl, cfg.apiKey, cfg.model, OwnCa.client(OkHttpClient(), cfg.caPem)) }.getOrNull() }
            if (probed != null) probed to tNow("reported by the server", "vom Server gemeldet") else cfg.contextTokens to tNow("from the settings", "aus den Einstellungen")
        }
        contextTokens = tokens
        contextInfo = tNow("Context: $tokens tokens ($source)", "Kontext: $tokens Token ($source)")
        story?.let { updatePromptInfo(it) }
        return tokens
    }

    private fun updatePromptInfo(s: Story) {
        val e = engine
        val budget = (e?.budget(contextTokens.coerceAtLeast(1024))) ?: app.aichatmcp.core.StoryBudget(contextTokens.coerceAtLeast(1024))
        val estimate = StoryPrompts.messages(s, budget, "").sumOf { budget.estimate(it.content) }
        val reported = e?.lastPromptTokens ?: 0
        promptInfo = if (reported > 0) tNow("Last prompt: $reported tokens", "Letzter Prompt: $reported Token")
        else tNow("Prompt ≈ $estimate tokens", "Prompt ≈ $estimate Token")
    }

    /** Fehlt noch ein Modell, steht der Hinweis danach in [error]. */
    private fun modelMissing(): Boolean {
        val cfg = chosenConfig()
        error = when {
            cfg.backend == BACKEND_LOCAL && cfg.localModel.isEmpty() ->
                tNow("Please choose a model on this phone in the settings first.", "Bitte zuerst in den Einstellungen ein Modell auf dem Handy wählen.")
            cfg.backend == BACKEND_SERVER && cfg.baseUrl.isBlank() ->
                tNow("Please enter the external model (URL) in the settings first.", "Bitte zuerst in den Einstellungen das externe Modell (URL) eintragen.")
            else -> return false
        }
        return true
    }

    // --- Korrektur lesen ----------------------------------------------------------------------------------

    /** Liest alle noch nicht geprüften Beiträge einzeln Korrektur (sind alle geprüft: noch einmal von vorn). Jede Korrektur wird sofort gespeichert. */
    fun proofread() {
        val s0 = story ?: return
        if (running || StoryProof.total(s0) == 0 || modelMissing()) return
        if (StoryProof.pending(s0).isEmpty()) update { StoryProof.reset(it) }
        error = ""
        running = true
        stopAfterTurn = false
        GenerationService.start(getApplication())
        job = viewModelScope.launch {
            checkServer()
            val e = engine()
            var rejected = 0
            var stopped = false
            try {
                val todo = StoryProof.pending(story ?: s0)
                for ((n, index) in todo.withIndex()) {
                    val s = story ?: break
                    status = tNow("Proofreading ${n + 1} of ${todo.size}…", "Lese Korrektur: Beitrag ${n + 1} von ${todo.size}…")
                    liveWho = tNow("Proofreading: ", "Korrektur: ") + s.label(s.entries[index])
                    live = ""
                    val result = e.proofread(s, index) { live = it.takeLast(800) }
                    if (result == null) { stopped = true; break }
                    val (updated, outcome) = result
                    if (outcome == StoryProof.Outcome.REJECTED) rejected++
                    story = updated
                    withContext(Dispatchers.IO) { store.save(updated) }
                    if (stopAfterTurn && n < todo.size - 1) { stopped = true; break }
                }
                val corrected = story?.let { StoryProof.correctedCount(it) } ?: 0 // alle, auch aus einem früheren, angehaltenen Durchgang
                status = (if (stopped) tNow("Proofreading paused. ", "Korrektur angehalten. ") else tNow("Proofreading done. ", "Korrektur fertig. ")) +
                    tNow("Contributions corrected: $corrected.", "Korrigierte Beiträge: $corrected.") +
                    (if (rejected > 0) tNow(" Left unchanged because the model rewrote too much: $rejected.", " Unverändert gelassen, weil das Modell zu viel umgeschrieben hat: $rejected.") else "") +
                    (if (corrected > 0) tNow(" Tap a contribution to see its changes.", " Tippe auf einen Beitrag, um seine Änderungen zu sehen.") else "")
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Throwable) {
                error = ex.message ?: ex::class.simpleName.orEmpty()
                status = tNow("Stopped by an error.", "Durch einen Fehler angehalten.")
            } finally {
                running = false
                onPhone = false
                live = ""
                liveWho = ""
                GenerationService.stop(getApplication())
            }
        }
    }

    /** Holt das Original eines korrigierten Beitrags zurück. */
    fun undoCorrection(index: Int) {
        if (running) return
        update { StoryProof.undo(it, index) }
    }

    fun undoAllCorrections() {
        if (running) return
        update { StoryProof.undoAll(it) }
    }

    // --- Ablauf -------------------------------------------------------------------------------------------

    /** Lässt die Geschichte laufen, bis sie fertig ist, der Nutzer anhält oder (mit [single]) nach einem sichtbaren Beitrag. */
    fun start(single: Boolean = false) {
        if (running || story == null) return
        if (modelMissing()) return
        error = ""
        running = true
        stopAfterTurn = single
        var planReady = false
        GenerationService.start(getApplication())
        job = viewModelScope.launch {
            checkServer()
            val e = engine()
            try {
                val ctx = measureContext() // bei jedem Start neu: der Server kann das Modell mit anderem Kontext geladen haben
                while (true) {
                    val s = story ?: break
                    val turn = StoryDirector.next(s, e.budget(ctx))
                    if (turn == StoryTurn.Done) {
                        if (!s.finished) update { it.copy(finished = true) }
                        break
                    }
                    status = describe(s, turn)
                    liveWho = who(s, turn)
                    live = ""
                    val updated = e.step(s, ctx) { _, text -> live = text.takeLast(800) } ?: break // abgebrochen
                    story = updated
                    withContext(Dispatchers.IO) { store.save(updated) }
                    updatePromptInfo(updated)
                    val visible = turn is StoryTurn.Speak || turn is StoryTurn.Narrate
                    if (turn == StoryTurn.Plan) { planReady = true; break } // erst prüfen lassen
                    if (updated.finished || (stopAfterTurn && visible)) break
                }
                status = when {
                    planReady -> tNow("The chapter plan is ready. Read it, change it or let single chapters be planned again, then start.",
                        "Der Kapitelplan steht. Lies ihn, ändere ihn oder lass einzelne Kapitel neu planen, dann starten.")
                    story?.finished == true -> tNow("The story is finished. You can continue it or save it.", "Die Geschichte ist fertig. Du kannst sie fortsetzen oder speichern.")
                    else -> tNow("Paused.", "Angehalten.")
                }
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: LlmException) {
                error = ex.message.orEmpty()
                status = tNow("Stopped by an error.", "Durch einen Fehler angehalten.")
            } catch (ex: Throwable) {
                error = ex.message ?: ex::class.simpleName.orEmpty()
                status = tNow("Stopped by an error.", "Durch einen Fehler angehalten.")
            } finally {
                running = false
                onPhone = false
                live = ""
                liveWho = ""
                GenerationService.stop(getApplication())
                refresh()
            }
        }
    }

    /** Sofort anhalten (der halb geschriebene Beitrag wird verworfen). */
    fun stop() {
        engine?.cancel()
    }

    /** Nach dem laufenden Beitrag anhalten. */
    fun pauseAfterTurn() {
        stopAfterTurn = true
        status = tNow("Pausing after this contribution…", "Halte nach diesem Beitrag an…")
    }

    private fun name(s: Story, id: String) = s.member(id)?.name ?: id

    private fun who(s: Story, turn: StoryTurn): String = when (turn) {
        is StoryTurn.Speak -> name(s, turn.member)
        is StoryTurn.Narrate -> s.firstPersonNarrator?.let { "${s.narratorLabel()} (${it.name})" } ?: s.narratorLabel()
        is StoryTurn.Choose, is StoryTurn.Direct -> tNow("Director", "Regie")
        is StoryTurn.Summarize -> tNow("Summary", "Zusammenfassung")
        StoryTurn.Plan -> tNow("Plan", "Plan")
        StoryTurn.Done -> ""
    }

    private fun describe(s: Story, turn: StoryTurn): String {
        val n = "${minOf(s.roundsDone + 1, s.setup.rounds)}/${s.setup.rounds}"
        val round = if (s.plan.isNotEmpty()) tNow("chapter $n", "Kapitel $n") else if (s.directed) tNow("scene $n", "Szene $n") else tNow("round $n", "Runde $n")
        return when (turn) {
            is StoryTurn.Speak -> tNow("${name(s, turn.member)} is writing ($round)…", "${name(s, turn.member)} schreibt ($round)…")
            is StoryTurn.Narrate -> when (turn.phase) {
                StoryTurn.Phase.OPENING -> tNow("The narrator opens the story…", "Der Erzähler eröffnet die Geschichte…")
                StoryTurn.Phase.CLOSING -> tNow("The narrator brings the story to an end…", "Der Erzähler führt die Geschichte zum Schluss…")
                StoryTurn.Phase.DIRECTED -> tNow("The narrator works in your direction…", "Der Erzähler baut deine Regie ein…")
                StoryTurn.Phase.TRANSITION -> tNow("The narrator moves the story on ($round)…", "Der Erzähler führt die Handlung weiter ($round)…")
            }
            is StoryTurn.Choose -> tNow("The narrator decides who acts next…", "Der Erzähler wählt, wer als Nächstes handelt…")
            is StoryTurn.Direct -> tNow("Stage direction for ${name(s, turn.member)}…", "Regieanweisung für ${name(s, turn.member)}…")
            is StoryTurn.Summarize -> tNow("Summarizing the story so far (keeps the prompt short)…", "Fasse den bisherigen Verlauf zusammen (hält den Prompt kurz)…")
            StoryTurn.Plan -> tNow("Planning the chapters…", "Plane die Kapitel…")
            StoryTurn.Done -> ""
        }
    }

    // --- Datei zum Weiterschreiben ------------------------------------------------------------------------

    /** Ergebnis von Sichern/Laden, für die Liste und die Ansicht der Geschichte; [noteIsError] färbt es rot. */
    var note by mutableStateOf("")
        private set
    var noteIsError by mutableStateOf(false)
        private set

    private fun say(text: String, isError: Boolean = false) {
        note = text
        noteIsError = isError
        Toast.makeText(getApplication(), text, Toast.LENGTH_LONG).show() // in einer langen Liste steht der Hinweis oft außerhalb des Bildes
    }

    fun storyFileName(id: String): String = "$id.${StoryFile.extension}"

    /** Schreibt die gespeicherte Geschichte [id] nach [uri]; während eines Laufs den Stand nach dem letzten fertigen Beitrag. */
    fun saveStory(id: String, uri: Uri) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val s = store.load(id) ?: throw IOException(tNow("The story no longer exists.", "Die Geschichte gibt es nicht mehr."))
                    ProjectIo.write(getApplication(), uri, StoryFile, s)
                    s.title
                }
            }.onSuccess { say(tNow("Story “$it” saved.", "Geschichte „$it“ gesichert.")) }
                .onFailure { say(tNow("Saving failed: ${it.message}", "Sichern fehlgeschlagen: ${it.message}"), true) }
        }
    }

    /** Lädt eine gesicherte Geschichte als neuen Eintrag und öffnet sie. Fehlt ein Companion auf diesem Gerät, geht es trotzdem weiter: Sein Figurenblatt steckt in der Datei. */
    fun loadStory(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { store.import(ProjectIo.read(getApplication(), uri, StoryFile), System.currentTimeMillis()) }
            }.onSuccess { s ->
                refresh()
                if (!running) open(s.id)
                say(tNow("Story “${s.title}” loaded.", "Geschichte „${s.title}“ geladen."))
            }.onFailure { say(ProjectIo.loadError(it, StoryFile), true) }
        }
    }

    // --- Export -------------------------------------------------------------------------------------------

    /** Die Bilder der Figuren als `data:`-Adressen (für den HTML-Export mit Namen). */
    private fun avatarUris(s: Story): Map<String, String> = s.members.mapNotNull { m ->
        val file = avatarFile(m.personaId)?.takeIf { it.isFile } ?: return@mapNotNull null
        val mime = when (file.extension.lowercase()) { "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"; else -> "image/jpeg" }
        runCatching { m.personaId to "data:$mime;base64," + android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP) }.getOrNull()
    }.toMap()

    fun export(kind: String, names: Boolean, directions: Boolean): ByteArray {
        val s = story ?: return ByteArray(0)
        val language = app.aichatmcp.core.Speech.languageTag(s.setup.language) ?: if (s.german) "de" else "en"
        return when (kind) {
            "docx" -> StoryExport.docx(s, names, directions)
            "txt" -> StoryExport.plainText(s, names, directions).toByteArray(Charsets.UTF_8)
            "plan" -> StoryPlanner.markdown(s).toByteArray(Charsets.UTF_8)
            "html" -> StoryExport.html(s, names, directions, if (names) avatarUris(s) else emptyMap(), language.substringBefore('-')).toByteArray(Charsets.UTF_8)
            "epub" -> java.io.ByteArrayOutputStream().also { out ->
                app.aichatmcp.translate.Exporters.export(app.aichatmcp.translate.ExportFormat.EPUB, StoryExport.markdown(s, names, directions), s.title, language, out)
            }.toByteArray()
            else -> StoryExport.markdown(s, names, directions).toByteArray(Charsets.UTF_8)
        }
    }

    fun fileName(extension: String): String = (story?.id ?: "geschichte") + "." + extension

    override fun onCleared() {
        engine?.cancel()
        GenerationService.stop(getApplication())
    }

    companion object {
        const val MAX_MEMBERS = 4
    }
}
