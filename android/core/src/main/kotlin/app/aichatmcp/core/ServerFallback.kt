package app.aichatmcp.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** Obergrenze für den Kontext auf dem Gerät: der KV-Cache braucht Arbeitsspeicher (Handys haben wenig frei). */
const val LOCAL_MAX_CONTEXT = 4096

/**
 * Server zuerst, Modell auf dem Handy als Rückfall (Einstellung [Config.fallbackLocal]), z. B. unterwegs oder wenn der Rechner aus ist.
 *
 * [resolve] fragt vor der Arbeit kurz, ob der Server antwortet ([probe]); das Ergebnis gilt [CHECK_MS] lang, danach wird wieder gefragt: Ist der Server
 * zurück, geht es ohne Zutun mit ihm weiter. Als „nicht da“ zählt nur [LlmException.serverDown]; bei falschem Schlüssel oder Modellnamen bleibt es beim
 * Server, der die verständliche Meldung liefert. Fällt der Server erst bei der eigentlichen Anfrage aus, meldet der Aufrufer das mit [failed].
 *
 * Alle Methoden mit Netz blockieren (IO-Thread). [onChange] bekommt den Grund, sobald auf das Handy gewechselt wird, und null, wenn der Server zurück ist.
 */
class ServerFallback(
    private val probe: (Config) -> Unit = { Providers.client(it.baseUrl, it.apiKey, it.caPem).ping() },
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val onChange: (String?) -> Unit = {},
) {
    private var server = ""
    private var validUntil = Long.MIN_VALUE

    /** Warum gerade das Handy rechnet; null = der Server gilt als erreichbar. */
    @Volatile
    var reason: String? = null
        private set

    /** Mit welchem Modell jetzt gearbeitet wird: [config] selbst oder das auf dem Handy. */
    @Synchronized
    fun resolve(config: Config): Config {
        if (!available(config)) return config
        val key = keyOf(config)
        if (key != server || now() >= validUntil) {
            val problem = try {
                probe(config)
                null
            } catch (e: LlmException) {
                if (e.serverDown) e.message.orEmpty() else null
            }
            set(key, problem, CHECK_MS)
        }
        return known(config)
    }

    /** Wie [resolve], aber ohne Netz: nach dem zuletzt bekannten Stand (für Anzeigen und Größenberechnungen). */
    fun known(config: Config): Config = if (reason != null && available(config) && keyOf(config) == server) local(config) else config

    /** Die Anfrage an den Server ist mit [error] gescheitert: die Einstellungen für das Modell auf dem Handy, oder null, wenn es dabei bleiben muss. */
    @Synchronized
    fun failed(config: Config, error: LlmException): Config? {
        if (!error.serverDown || !available(config)) return null
        set(keyOf(config), error.message.orEmpty(), AFTER_FAILURE_MS)
        return local(config)
    }

    private fun set(key: String, problem: String?, forMs: Long) {
        val before = reason
        server = key
        reason = problem
        validUntil = now() + forMs
        if (problem != before) onChange(problem)
    }

    /**
     * Ein Backend für einzelne Anfragen außerhalb des Chats: nimmt den Server und bei Ausfall das Handy, aber nur, wenn die Anfrage in dessen kleineres
     * Fenster passt (sonst bleibt der Fehler des Servers) und noch nichts angekommen ist. [backendFor] liefert das Backend zu einer Konfiguration.
     */
    fun backend(config: Config, backendFor: (Config) -> LlmBackend): LlmBackend = object : LlmBackend {
        override fun streamChat(
            model: String, messages: List<WireMessage>, temperature: Double, maxTokens: Int,
            stop: List<String>, cancel: CancelToken, extra: Map<String, Double>,
        ): Flow<StreamEvent> = flow {
            val fits = fits(messages, maxTokens)
            val chosen = if (fits) withContext(Dispatchers.IO) { resolve(config) } else config
            var started = false
            try {
                backendFor(chosen).streamChat(model, messages, temperature, maxTokens, stop, cancel, extra).collect { started = true; emit(it) }
            } catch (e: LlmException) {
                val phone = if (fits && !started && !cancel.stopped) failed(chosen, e) else null
                emitAll(backendFor(phone ?: throw e), model, messages, temperature, maxTokens, stop, cancel, extra)
            }
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<StreamEvent>.emitAll(
        b: LlmBackend, model: String, messages: List<WireMessage>, temperature: Double, maxTokens: Int, stop: List<String>, cancel: CancelToken, extra: Map<String, Double>,
    ) = b.streamChat(model, messages, temperature, maxTokens, stop, cancel, extra).collect { emit(it) }

    companion object {
        /** So lange gilt das Ergebnis einer Prüfung. */
        const val CHECK_MS = 30_000L

        /** Nach einer gescheiterten Anfrage: Die Modellliste kann noch antworten, obwohl das Modell ausgefallen ist. */
        const val AFTER_FAILURE_MS = 120_000L

        /** Ist der Rückfall eingeschaltet und möglich (Server gewählt, Modell auf dem Handy vorhanden)? */
        fun available(c: Config): Boolean = c.backend == BACKEND_SERVER && c.fallbackLocal && c.localModel.isNotEmpty()

        /** Dieselben Einstellungen für das Modell auf dem Handy: kleineres Fenster, und die Antwort darf es nicht aufbrauchen. */
        fun local(c: Config): Config {
            val context = minOf(c.contextTokens, LOCAL_MAX_CONTEXT)
            return c.copy(backend = BACKEND_LOCAL, contextTokens = context, maxReplyTokens = minOf(c.maxReplyTokens, context / 4))
        }

        /** Passt die Anfrage samt Antwort ins Fenster des Handy-Modells (vorsichtig geschätzt: 3 Zeichen je Token)? */
        fun fits(messages: List<WireMessage>, maxTokens: Int): Boolean = messages.sumOf { it.content.length / 3 + 8 } + maxTokens <= LOCAL_MAX_CONTEXT

        private fun keyOf(c: Config) = "${c.baseUrl}|${c.apiKey.hashCode()}|${c.caPem.hashCode()}|${c.model}"
    }
}
