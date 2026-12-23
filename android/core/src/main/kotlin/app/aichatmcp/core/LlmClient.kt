package app.aichatmcp.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

/** Streaming-Client für OpenAI-kompatible Chat-Endpunkte (LM Studio, OpenAI, OpenRouter, ...). */
open class LlmException(
    message: String,
    /** Der Server ist nicht da oder ausgefallen (keine Verbindung, HTTP 5xx, Fehler während der Antwort); nicht bei falschem Schlüssel oder Modellnamen. */
    val serverDown: Boolean = false,
) : Exception(message)

sealed interface StreamEvent {
    data class Content(val text: String) : StreamEvent
    data class Reasoning(val text: String) : StreamEvent
    data class Usage(val promptTokens: Int) : StreamEvent
}

/** Eine Nachricht, wie sie an die Chat-API geht. */
data class WireMessage(val role: String, val content: String)

/** Eigener Server im Heimnetz oder auf dem Rechner (LM Studio, Ollama): nur dort wird das Modell vorab geladen, bei Anbietern im Internet
 *  kostete die Anfrage Geld. Ohne Namensauflösung (Hostname ohne Punkt, .local/.lan gelten als Heimnetz). */
fun isLocalServer(baseUrl: String): Boolean {
    val url = baseUrl.trim()
    if (url.isEmpty()) return false
    val host = runCatching { java.net.URI(if ("://" in url) url else "http://$url").host }.getOrNull()?.lowercase()?.removeSurrounding("[", "]") ?: return false
    if (host.isEmpty()) return false
    if (host == "localhost" || listOf(".local", ".lan", ".localhost", ".home.arpa").any { host.endsWith(it) }) return true
    if (':' in host) return host == "::1" || host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80")
    val parts = host.split('.')
    if (parts.size == 1) return true
    val n = parts.map { it.toIntOrNull() ?: return false }
    if (n.size != 4 || n.any { it !in 0..255 }) return false
    return n[0] == 10 || n[0] == 127 || (n[0] == 192 && n[1] == 168) || (n[0] == 172 && n[1] in 16..31) || (n[0] == 169 && n[1] == 254)
}

/** Nachrichten für das Vorladen: der echte Anfang (System-Prompt, Verlauf), damit der Server ihn zwischenspeichert, plus eine kurze
 *  Nutzerzeile, falls der Verlauf nicht mit einer endet (manche Chat-Vorlagen verlangen eine Nutzernachricht). */
fun warmUpMessages(messages: List<WireMessage>): List<WireMessage> =
    if (messages.lastOrNull()?.role == "user") messages else messages + WireMessage("user", "Hallo")

/**
 * Abbruch von außen: unterbricht die laufende Verbindung (auch beim Warten aufs erste Token).
 * cancel() ist der Stopp-Knopf des Nutzers, stop() das stille Beenden durch die Engine (Schleife, Werkzeugaufruf).
 */
class CancelToken {
    @Volatile
    var cancelled = false
        private set

    @Volatile
    var stopped = false
        private set

    @Volatile
    internal var call: Call? = null

    @Volatile
    private var hook: (() -> Unit)? = null

    /** Für Backends ohne HTTP-Verbindung (Modell auf dem Gerät): was beim Stoppen unterbrochen werden muss. */
    fun onStop(action: () -> Unit) {
        hook = action
        if (stopped) action()
    }

    fun stop() {
        stopped = true
        call?.cancel()
        hook?.invoke()
    }

    fun cancel() {
        cancelled = true
        stop()
    }
}

/** Woher die Antwort kommt: von einem OpenAI-kompatiblen Server (ChatClient) oder von einem Modell auf dem Gerät. */
interface LlmBackend {
    fun streamChat(
        model: String, messages: List<WireMessage>, temperature: Double, maxTokens: Int,
        stop: List<String> = emptyList(), cancel: CancelToken = CancelToken(), extra: Map<String, Double> = emptyMap(),
    ): Flow<StreamEvent>
}

class ChatClient(
    baseUrl: String, private val apiKey: String = "", http: OkHttpClient = OkHttpClient(),
    /** Zusätzliche Kopfzeilen (z. B. von Anthropic verlangt). */
    private val extraHeaders: Map<String, String> = emptyMap(),
    /** Welche Felder die Anfrage enthalten darf (OpenAI und Gemini lehnen die Felder von LM Studio ab). */
    private val dialect: Dialect = Dialect.STANDARD,
) : LlmBackend {
    private val baseUrl = baseUrl.trimEnd('/')

    // Lese-Timeout großzügig: LM Studio lädt das Modell beim ersten Request nach.
    private val client = http.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(300, TimeUnit.SECONDS).build()

    private fun request(path: String) = Request.Builder().url("$baseUrl$path").apply {
        if (apiKey.isNotEmpty()) header("Authorization", "Bearer $apiKey")
        extraHeaders.forEach { (k, v) -> header(k, v) }
    }

    fun listModels(): List<String> {
        val url = "$baseUrl/models"
        val response = try {
            client.newBuilder().callTimeout(10, TimeUnit.SECONDS).build().newCall(request("/models").build()).execute()
        } catch (e: IOException) {
            throw LlmException(OwnCa.explain(e, url) ?: unreachable(e, url), serverDown = true)
        }
        response.use {
            val body = it.body?.string().orEmpty()
            if (it.code == 401) throw LlmException("Nicht autorisiert - API-Schlüssel prüfen.")
            if (it.code != 200) throw LlmException("Serverfehler ${it.code}: ${body.take(300)}", serverDown = it.code >= 500)
            val ids = try {
                ((AppJson.parseToJsonElement(body) as JsonObject)["data"] as JsonArray)
                    .map { m -> ((m as JsonObject)["id"] as JsonPrimitive).content }
            } catch (_: Exception) {
                throw LlmException("Unerwartetes Antwortformat: ${body.take(200)}")
            }
            return ids.filter { id -> "embed" !in id.lowercase() }
        }
    }

    /**
     * Ist der Server da? Kurze Frage nach der Modellliste (3 s für den Verbindungsaufbau), wirft sonst [LlmException] mit [LlmException.serverDown].
     * Eine Antwort wie 401 heißt: er läuft. Steht die Verbindung und die Antwort lässt auf sich warten, ist er beschäftigt, nicht weg.
     */
    fun ping() {
        var connected = false
        val quick = client.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS)
            .eventListener(object : EventListener() {
                override fun connectionAcquired(call: Call, connection: Connection) { connected = true }
            }).build()
        try {
            quick.newCall(request("/models").build()).execute().use {
                if (it.code >= 500) throw LlmException(httpError(it.code, it.body?.string().orEmpty()), serverDown = true)
            }
        } catch (e: IOException) {
            if (connected && e is InterruptedIOException) return
            val url = "$baseUrl/models"
            throw LlmException(OwnCa.explain(e, url) ?: unreachable(e, url), serverDown = true)
        }
    }

    /**
     * Das Modell, das der Server gerade geladen hat (der eigene llm-server nennt es in /models mit "active"); null, wenn er nichts dazu sagt.
     * Für Anfragen im Hintergrund: Sie sollen nicht von selbst ein anderes Modell laden lassen.
     */
    fun activeModel(): String? = runCatching {
        client.newBuilder().callTimeout(10, TimeUnit.SECONDS).build().newCall(request("/models").build()).execute().use { r ->
            ((AppJson.parseToJsonElement(r.body?.string().orEmpty()) as JsonObject)["data"] as JsonArray).map { it as JsonObject }
                .firstOrNull { (it["active"] as? JsonPrimitive)?.contentOrNull == "true" }?.let { (it["id"] as JsonPrimitive).content }
        }
    }.getOrNull()

    override fun streamChat(
        model: String, messages: List<WireMessage>, temperature: Double, maxTokens: Int,
        stop: List<String>, cancel: CancelToken, extra: Map<String, Double>,
    ): Flow<StreamEvent> = flow {
        val payload = ChatPayload.build(dialect, model, messages, temperature, maxTokens, stop, extra)
        val url = "$baseUrl/chat/completions"
        val call = client.newCall(
            request("/chat/completions").post(payload.toString().toRequestBody("application/json".toMediaType())).build(),
        )
        cancel.call = call
        if (cancel.stopped) return@flow
        val response = try {
            call.execute()
        } catch (e: IOException) {
            if (cancel.stopped) return@flow
            throw LlmException(OwnCa.explain(e, url) ?: unreachable(e, url), serverDown = true)
        }
        response.use { r ->
            if (r.code != 200) throw LlmException(httpError(r.code, r.body?.string().orEmpty()), serverDown = r.code >= 500)
            val source = r.body!!.source()
            try {
                while (!cancel.stopped) {
                    val line = (source.readUtf8Line() ?: break).trim() // UTF-8 selbst lesen: SSE hat kein Charset
                    if (!line.startsWith("data:")) continue
                    val data = line.substring(5).trim()
                    if (data == "[DONE]") break
                    for (event in events(data)) emit(event)
                }
            } catch (e: IOException) {
                if (cancel.stopped) return@use
                throw LlmException("Verbindung während der Antwort abgebrochen: ${e.message}", serverDown = true)
            }
        }
    }.map { Result.success(it) }
        // Ein Fehler läuft als letztes Element hinter dem schon empfangenen Text her. Würde er im IO-Thread geworfen, bräche flowOn den Empfänger mitten in einer
        // Ausgabe ab, und wer den Fehler fängt (Wechsel aufs Handy), dürfte danach nichts mehr ausgeben ("Flow exception transparency is violated").
        .catch { e -> if (e is LlmException) emit(Result.failure(e)) else throw e }
        .flowOn(Dispatchers.IO)
        .map { it.getOrThrow() }

    companion object {
        /** Keine Antwort: hat der Server aufgelegt (llm-server tut das bei falschem Schlüssel oder falscher Adresse ohne ein Wort), liegt es selten am Netz. */
        internal fun unreachable(e: IOException, url: String): String =
            if (e.message.orEmpty().contains("unexpected end of stream")) "Der Server hat die Verbindung ohne Antwort beendet ($url). Meist stimmt der API-Schlüssel oder die Adresse nicht."
            else "Server nicht erreichbar ($url): ${e.message}"

        /** Verständliche Meldung zu einem HTTP-Fehler; die Fehlermeldung des Anbieters (`error.message`) wird mit angezeigt. */
        internal fun httpError(code: Int, body: String): String {
            val detail = runCatching {
                val root = AppJson.parseToJsonElement(body)
                val obj = (root as? JsonObject) ?: (root as? JsonArray)?.firstOrNull() as? JsonObject
                ((obj?.get("error") as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: body.take(300)
            return when (code) {
                401, 403 -> "Nicht autorisiert - API-Schlüssel prüfen." + if (detail.isNotEmpty() && code == 403) " ($detail)" else ""
                404 -> "Modell oder Adresse nicht gefunden (HTTP 404): $detail"
                429 -> "Zu viele Anfragen oder das Kontingent ist aufgebraucht (HTTP 429): $detail"
                else -> "Serverfehler $code: $detail"
            }
        }

        internal fun events(data: String): List<StreamEvent> {
            val chunk = try {
                AppJson.parseToJsonElement(data) as? JsonObject ?: return emptyList()
            } catch (_: Exception) {
                return emptyList()
            }
            chunk["error"]?.takeIf { it !is JsonNull }?.let { throw LlmException("Serverfehler: $it", serverDown = true) }
            val out = mutableListOf<StreamEvent>()
            for (choice in (chunk["choices"] as? JsonArray).orEmpty()) {
                val delta = (choice as? JsonObject)?.obj("delta") ?: continue
                val reasoning = (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                    ?: (delta["reasoning"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                if (reasoning != null) out += StreamEvent.Reasoning(reasoning)
                (delta["content"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { out += StreamEvent.Content(it) }
            }
            chunk.obj("usage")?.let { u ->
                (u["prompt_tokens"] as? JsonPrimitive)?.intOrNull?.let { out += StreamEvent.Usage(it) }
            }
            return out
        }
    }
}
