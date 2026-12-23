package app.aichatmcp.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Führt einen Schritt einer gemeinsamen Geschichte aus: [StoryDirector.next] bestimmt, was geschieht, ein Aufruf des Modells liefert den Text,
 * [StoryDirector.apply] übernimmt ihn. Der Aufrufer speichert nach jedem Schritt.
 */
class StoryEngine(
    private val backend: () -> LlmBackend,
    private val config: () -> Config,
    private val modelName: () -> String,
) {
    @Volatile
    private var token = CancelToken()

    /** Zeichen je Token, kalibriert an den Rückmeldungen des Servers (anfangs vorsichtig 3). */
    @Volatile
    var charsPerToken = 3.0
        private set

    /** Prompt-Token des letzten Aufrufs laut Server (0 = nicht gemeldet). */
    @Volatile
    var lastPromptTokens = 0
        private set

    /** Bricht den laufenden Aufruf ab (der halbe Text wird verworfen). */
    fun cancel() = token.cancel()

    fun budget(contextTokens: Int) = StoryBudget(contextTokens, charsPerToken)

    /**
     * Ein Schritt. Liefert die neue Geschichte (bei [StoryTurn.Done] mit `finished`), oder null, wenn abgebrochen wurde. [onText] bekommt den
     * wachsenden Text (zur Anzeige). Ein leerer Beitrag (das Modell schrieb nur für andere Figuren) wird einmal wiederholt.
     */
    suspend fun step(s: Story, contextTokens: Int, onText: (StoryTurn, String) -> Unit = { _, _ -> }): Story? {
        val budget = budget(contextTokens)
        val turn = StoryDirector.next(s, budget)
        if (turn == StoryTurn.Done) return StoryDirector.apply(s, turn, "")
        val messages = if (turn == StoryTurn.Plan) StoryPlanner.planMessages(s) else StoryPrompts.messages(s, budget, StoryPrompts.task(s, turn), recall = turn is StoryTurn.Narrate || turn is StoryTurn.Speak || turn is StoryTurn.Direct)
        var attempt = 0
        while (true) {
            val raw = complete(messages, turn, s, attempt) { onText(turn, it) } ?: return null
            if (turn == StoryTurn.Plan) {
                try {
                    return StoryDirector.apply(s, turn, raw, modelName())
                } catch (e: StoryPlanException) {
                    if (attempt >= 1) throw e
                    attempt++
                    continue
                }
            }
            val usable = when (turn) {
                is StoryTurn.Speak -> StoryDirector.cleanReply(raw, s, turn.member).first.isNotBlank()
                is StoryTurn.Narrate -> StoryDirector.cleanReply(raw, s, null).first.isNotBlank()
                else -> true
            }
            if (usable || attempt >= 1) return StoryDirector.apply(s, turn, raw, modelName())
            attempt++
        }
    }

    /** Story-Modus: Kapitel [index] neu planen ([hint] = Wunsch des Nutzers). null = abgebrochen. */
    suspend fun rewriteChapter(s: Story, index: Int, hint: String, onText: (String) -> Unit = {}): Story? {
        if (index !in s.plan.indices) return s
        val raw = completeRaw(StoryPlanner.chapterMessages(s, index, hint), StoryPlanner.maxChapterTokens(), 0.7, emptyList(), onText) ?: return null
        return StoryPlanner.replaceChapter(s, index, StoryPlanner.parseChapter(raw, s.plan[index], modelName()))
    }

    /** Liest Beitrag [index] Korrektur ([StoryProof]). null = abgebrochen (der Beitrag bleibt, wie er war). */
    suspend fun proofread(s: Story, index: Int, onText: (String) -> Unit = {}): Pair<Story, StoryProof.Outcome>? {
        if (index !in s.entries.indices) return s to StoryProof.Outcome.UNCHANGED
        // ohne Strafen für Wiederholungen: Der Text soll ja wörtlich wiederkommen
        val raw = completeRaw(StoryProof.messages(s, index), StoryProof.maxTokens(s, index), 0.1, emptyList(), onText, emptyMap()) ?: return null
        return StoryProof.apply(s, index, raw)
    }

    private suspend fun complete(messages: List<WireMessage>, turn: StoryTurn, s: Story, attempt: Int, onText: (String) -> Unit): String? {
        val c = config()
        val temperature = when (turn) {
            is StoryTurn.Choose, is StoryTurn.Summarize -> 0.3
            StoryTurn.Plan -> 0.7
            else -> (c.temperature + 0.2 * attempt).coerceAtMost(1.2)
        }
        return completeRaw(messages, StoryPrompts.maxTokens(s, turn), temperature, StoryPrompts.stops(s, turn), onText)
    }

    private suspend fun completeRaw(messages: List<WireMessage>, maxTokens: Int, temperature: Double, stops: List<String>, onText: (String) -> Unit,
        extra: Map<String, Double> = config().samplingParams(),
    ): String? {
        val t = CancelToken().also { token = it }
        val splitter = ThinkSplitter()
        val out = StringBuilder()
        fun take(parts: List<ThinkSplitter.Part>) {
            for (part in parts) if (!part.reasoning) out.append(part.text)
            onText(out.toString())
        }
        val chars = messages.sumOf { it.content.length }
        backend().streamChat(modelName(), messages, temperature, maxTokens, stops, t, extra).collect { event ->
            if (t.stopped) return@collect
            when (event) {
                is StreamEvent.Content -> take(splitter.feed(event.text))
                is StreamEvent.Usage -> if (event.promptTokens > 0) {
                    lastPromptTokens = event.promptTokens
                    charsPerToken = (0.5 * charsPerToken + 0.5 * (chars.toDouble() / event.promptTokens)).coerceIn(1.5, 6.0)
                }
                else -> {}
            }
        }
        if (t.cancelled) return null
        take(splitter.flush())
        return out.toString().trim()
    }
}

/**
 * Fragt einen eigenen Server, wie groß der Kontext des geladenen Modells gerade ist: LM Studio (`/api/v0/models/<id>`: `loaded_context_length`)
 * llama-server (`/props`: `n_ctx`) und der llm-server (`/v1/models`: `context_length` je Modell). Andere Anbieter melden das nicht; dann gilt
 * die Einstellung.
 */
object ContextProbe {
    /** Basisadresse ohne "/v1" am Ende. */
    fun root(baseUrl: String): String = baseUrl.trim().trimEnd('/').removeSuffix("/v1").trimEnd('/')

    fun urls(baseUrl: String, model: String): List<String> {
        val r = root(baseUrl)
        return listOfNotNull(if (model.isNotBlank()) "$r/api/v0/models/${model.trim()}" else null, "$r/props", "$r/v1/models")
    }

    /** Die Kontextgröße von [model] (Name oder Kurzname) aus der Modellliste des llm-servers; dasselbe Modell kann dort je Backend einmal stehen,
     *  dann zählt das laufende. null = Modell nicht dabei oder Größe unbekannt (nie die eines anderen Modells). */
    fun parseModels(body: String, model: String): Int? {
        val data = runCatching { (AppJson.parseToJsonElement(body) as? JsonObject)?.get("data") as? JsonArray }.getOrNull() ?: return null
        val entries = data.filterIsInstance<JsonObject>()
        fun text(e: JsonObject, key: String) = (e[key] as? JsonPrimitive)?.content.orEmpty()
        val name = model.trim()
        if (name.isEmpty()) return null
        val hits = entries.filter { text(it, "id").equals(name, ignoreCase = true) }.ifEmpty { entries.filter { text(it, "alias").equals(name, ignoreCase = true) } }
        return hits.sortedByDescending { text(it, "active") == "true" }.firstNotNullOfOrNull { e -> (e["context_length"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 } }
    }

    /** Die Kontextgröße aus einer Antwort von LM Studio oder llama-server; null = nicht enthalten (auch bei einem nicht geladenen Modell in LM Studio:
     *  "max_context_length" ist nur das Höchstmaß, geladen wird es mit der Voreinstellung). */
    fun parse(body: String): Int? {
        val json = runCatching { AppJson.parseToJsonElement(body) }.getOrNull() ?: return null
        for (key in listOf("loaded_context_length", "n_ctx", "context_length")) find(json, key)?.let { if (it > 0) return it }
        return null
    }

    private fun find(e: JsonElement, key: String): Int? = when (e) {
        is JsonObject -> (e[key] as? JsonPrimitive)?.intOrNull ?: e.values.firstNotNullOfOrNull { find(it, key) }
        is JsonArray -> e.firstNotNullOfOrNull { find(it, key) }
        else -> null
    }

    /** Fragt den Server (blockierend, kurz); null = keine Angabe. Nur für eigene Server ([isLocalServer]). */
    fun probe(baseUrl: String, apiKey: String, model: String, http: OkHttpClient = OkHttpClient()): Int? {
        if (!isLocalServer(baseUrl)) return null
        val client = http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
        for (url in urls(baseUrl, model)) {
            val request = Request.Builder().url(url).apply { if (apiKey.isNotEmpty()) header("Authorization", "Bearer $apiKey") }.build()
            val found = runCatching { client.newCall(request).execute().use { r -> if (r.code != 200) null else r.body?.string().orEmpty().let { if (url.endsWith("/v1/models")) parseModels(it, model) else parse(it) } } }.getOrNull()
            if (found != null) return found
        }
        return null
    }
}
