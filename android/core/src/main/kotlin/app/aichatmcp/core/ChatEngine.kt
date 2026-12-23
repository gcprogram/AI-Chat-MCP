package app.aichatmcp.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** Was die Oberfläche von einer Runde mitbekommt (in Python die Queue zwischen Streaming-Thread und GUI). */
sealed interface ChatEvent {
    data class Status(val text: String) : ChatEvent

    /** Live-Text der laufenden Antwort (Rohtext), bis die bereinigte Fassung als [Added] kommt. */
    data class Live(val reasoning: String, val content: String) : ChatEvent

    /** Eine Nachricht ist in den Verlauf gekommen (Nutzer, Companion, Werkzeugergebnis). */
    data class Added(val message: Message) : ChatEvent

    data class Notice(val text: String, val kind: NoticeKind) : ChatEvent

    /** Frage ohne Antwort: zurück ins Eingabefeld. */
    data class RestoreInput(val text: String) : ChatEvent

    /** Der Server ist ausgefallen: diese Antwort kommt vom Modell auf dem Handy ([ServerFallback]). */
    data class OnPhone(val reason: String) : ChatEvent

    data object Finished : ChatEvent
}

enum class NoticeKind { INFO, ERROR, TOOL }

/**
 * Eine Nutzernachricht samt Antwort und Werkzeugrunden (Port der Abläufe aus gui.py): streamen, Marker erkennen,
 * bestätigen, ausführen und je nach Ergebnis-Modus (model | show | discard) weitermachen.
 */
class ChatEngine(
    val session: ChatSession,
    private val clientFor: (Config) -> LlmBackend = { Providers.client(it.baseUrl, it.apiKey, it.caPem) },
    /** Rückfall auf das Modell auf dem Handy, wenn der Server ausfällt; null = ohne. */
    private val fallback: ServerFallback? = null,
    /** Rückfrage vor einem Werkzeugaufruf; true = ausführen. */
    private val confirm: suspend (ToolCall, ToolSpec?) -> Boolean = { _, _ -> true },
) {
    @Volatile
    private var round = CancelToken() // pro Runde neu: das stille Stoppen durch den Wächter gilt nur für diese Runde

    @Volatile
    private var userCancelled = false

    /** Stopp-Knopf: bricht die laufende Antwort ab (die Teilantwort bleibt im Verlauf). */
    fun cancel() {
        userCancelled = true
        round.cancel()
    }

    fun send(text: String): Flow<ChatEvent> = flow {
        userCancelled = false
        session.addUser(text)
        emit(ChatEvent.Added(session.history.last()))
        if (fallback != null && ServerFallback.available(session.config)) {
            emit(ChatEvent.Status("Warte auf Modell…"))
            val chosen = withContext(Dispatchers.IO) { fallback.resolve(session.config) }
            if (chosen.backend != session.config.backend) emit(ChatEvent.OnPhone(fallback.reason.orEmpty()))
            session.config = chosen // kleineres Fenster: der Verlauf wird danach gekürzt
        }
        var rounds = 0
        // Schreibt der Nutzer selbst einen Aufruf ([mcp:websearch|…]), läuft das Werkzeug sofort (ohne Rückfrage, er hat es
        // ja ausdrücklich verlangt) und das Modell antwortet erst auf das Ergebnis. Vorher ging der Marker nur ans Modell,
        // das ihn je nach Laune nachschrieb oder einfach weiterplauderte.
        var userCall: ToolCall? = findCall(text)?.takeIf { normalizeName(it.name) in session.toolNames }
        while (true) {
            var config = session.config
            val persona = session.persona
            val toolNames = session.toolNames
            val byUser = userCall != null
            val (call, note) = userCall?.let { (it to "").also { userCall = null } } ?: run {
            var messages = session.requestMessages()
            var reply = StringBuilder()
            var usage: Int? = null
            suspend fun request() { // eine Anfrage an das Modell; fällt der Server aus, folgt eine zweite an das Handy
                val cancelToken = CancelToken().also { round = it }
                if (userCancelled) cancelToken.cancel()
                emit(ChatEvent.Status("Warte auf Modell…"))
                val guard = StreamGuard(config.userName, persona.name, toolNames)
                reply = StringBuilder()
                usage = null
                val reasoning = StringBuilder()
                val splitter = ThinkSplitter() // Modelle, die ihr Nachdenken als <think>-Block in den Text schreiben (Qwen3 u. a.)
                suspend fun take(parts: List<ThinkSplitter.Part>) {
                    for (part in parts) {
                        if (part.reasoning) {
                            reasoning.append(part.text)
                            emit(ChatEvent.Live(reasoning.toString(), reply.toString()))
                        } else {
                            reply.append(part.text)
                            emit(ChatEvent.Live(reasoning.toString(), reply.toString()))
                            if (guard.feed(part.text) != null) cancelToken.stop() // Schleife/Markup/fertiger Aufruf
                        }
                    }
                }
                clientFor(config).streamChat(
                    config.model, messages, config.temperature, config.maxReplyTokens, session.stopSequences,
                    cancelToken, config.samplingParams(),
                ).collect { event ->
                    if (cancelToken.stopped) return@collect // schon abgebrochen: was noch im Puffer liegt, zählt nicht
                    when (event) {
                        is StreamEvent.Content -> take(splitter.feed(event.text))
                        is StreamEvent.Reasoning -> {
                            reasoning.append(event.text)
                            emit(ChatEvent.Live(reasoning.toString(), reply.toString()))
                        }
                        is StreamEvent.Usage -> usage = event.promptTokens
                    }
                }
                take(splitter.flush())
            }
            try {
                try {
                    request()
                } catch (e: LlmException) {
                    val phone = (if (userCancelled) null else fallback?.let { f -> withContext(Dispatchers.IO) { f.failed(config, e) } }) ?: throw e
                    session.config = phone
                    config = phone
                    messages = session.requestMessages()
                    emit(ChatEvent.Live("", "")) // der Anfang vom Server verfällt, das Handy antwortet von vorn
                    emit(ChatEvent.OnPhone(e.message.orEmpty()))
                    request()
                }
            } catch (e: LlmException) {
                restoreInput()
                emit(ChatEvent.Notice("[Fehler] ${e.message}", NoticeKind.ERROR))
                emit(ChatEvent.Status("Fehler"))
                emit(ChatEvent.Finished)
                return@flow
            }
            val result = finalizeReply(reply.toString(), config.userName, persona.name, session.previousReplies(), toolNames)
            val cancelled = userCancelled
            val answer = result.text.trim()
            if (answer.isEmpty()) {
                restoreInput()
                emit(ChatEvent.Notice("[Keine Antwort erhalten]", NoticeKind.INFO))
                emit(ChatEvent.Status(if (cancelled) "Abgebrochen" else "Leere Antwort"))
                emit(ChatEvent.Finished)
                return@flow
            }
            session.addAssistant(answer) // nur der bereinigte Antworttext, nie das Reasoning
            emit(ChatEvent.Added(session.history.last()))
            usage?.let { session.recordUsage(messages, it) }
            val note = if (result.notes.isNotEmpty()) " (${result.notes.joinToString("; ")})" else ""
            val call = result.call
            if (call == null || cancelled) {
                if (call == null) warnDisabledTool(answer)?.let { emit(ChatEvent.Notice(it, NoticeKind.INFO)) }
                emit(ChatEvent.Status((if (cancelled) "Abgebrochen (Teilantwort gespeichert)" else "Bereit") + note))
                emit(ChatEvent.Finished)
                return@flow
            }

            rounds++
            if (rounds > config.maxToolCalls) {
                emit(ChatEvent.Notice("[Limit für Werkzeugaufrufe erreicht]", NoticeKind.INFO))
                emit(ChatEvent.Status("Bereit (Werkzeug-Limit erreicht)$note"))
                emit(ChatEvent.Finished)
                return@flow
            }
            call to note
            }
            val alias = normalizeName(call.name)
            val spec = session.registry.tools[alias]
            var ask = spec?.confirm ?: config.confirmTools
            if (alias in persona.approvedTools.map { normalizeName(it) }) ask = false // beim Companion vorab genehmigt
            if (byUser) ask = false
            val outcome = if (alias in toolNames && ask && !confirm(call, spec)) {
                ToolOutcome(call.name, false, "Der Nutzer hat die Ausführung abgelehnt.")
            } else {
                emit(ChatEvent.Status("Führe Werkzeug '${call.name}' aus…$note"))
                withContext(Dispatchers.IO) {
                    try {
                        session.registry.run(call, toolNames, config.toolResultChars, config.toolTimeout.toDouble(), persona.toolChoices)
                    } catch (e: Exception) { // ein Werkzeugfehler darf die Oberfläche nie blockieren
                        ToolOutcome(call.name, false, "Interner Fehler: ${e.message}")
                    }
                }
            }
            if (userCancelled) {
                emit(ChatEvent.Status("Abgebrochen"))
                emit(ChatEvent.Finished)
                return@flow
            }
            if (outcome.ok && outcome.mode == RESULT_SHOW) { // Klartext in den Chat, keine weitere Modellrunde
                val shown = if (outcome.remember) session.addToolShown(outcome.tool, outcome.text)
                else Message("user", outcome.text, TOOL_SHOWN, outcome.tool)
                emit(ChatEvent.Added(shown))
                emit(ChatEvent.Status("Bereit"))
                emit(ChatEvent.Finished)
                return@flow
            }
            if (outcome.ok && outcome.mode == RESULT_DISCARD) { // Ergebnis verwerfen, nur Statuszeile
                if (outcome.remember) session.addToolShown(outcome.tool, outcome.status)
                emit(ChatEvent.Notice("✔ ${outcome.status}", NoticeKind.TOOL))
                emit(ChatEvent.Status("Bereit"))
                emit(ChatEvent.Finished)
                return@flow
            }
            if (outcome.ok && outcome.mode == RESULT_BOTH) { // Klartext im Chat (nur Anzeige) UND das Modell antwortet darauf
                emit(ChatEvent.Added(Message("user", outcome.text, TOOL_SHOWN, outcome.tool)))
                session.addToolResult(outcome.tool, outcome.text, true)
                continue
            }
            emit(ChatEvent.Added(session.addToolResult(outcome.tool, outcome.text, outcome.ok))) // Modell antwortet darauf
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<ChatEvent>.restoreInput() {
        val text = session.discardLastUser()
        if (text.isNotEmpty()) emit(ChatEvent.RestoreInput(text))
    }

    /** Marker für ein vorhandenes, aber nicht freigeschaltetes Werkzeug: sichtbar melden statt still ignorieren. */
    private fun warnDisabledTool(text: String): String? {
        val name = findCall(text)?.let { normalizeName(it.name) } ?: return null
        if (name in session.registry.tools && name !in session.toolNames) {
            return "[Werkzeug '$name' ist für ${session.persona.name} nicht freigeschaltet – " +
                "unter Companions ankreuzen und einen neuen Chat beginnen]"
        }
        return null
    }
}
