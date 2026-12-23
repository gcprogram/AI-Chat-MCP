package app.aichatmcp.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Rückfall vom Server auf das Modell auf dem Handy; der Server ist echt (HTTP) oder ein geschlossener Port, das Handy-Modell eine Attrappe. */
class ServerFallbackTest {
    private val closing = mutableListOf<() -> Unit>()

    @AfterTest
    fun tearDown() = closing.forEach { it() }

    /** Das Modell auf dem Handy: merkt sich die Anfragen. */
    private class Phone(private val answer: String = "Hier das Handy.") : LlmBackend {
        val asked = mutableListOf<List<WireMessage>>()
        var maxTokens = 0
        override fun streamChat(
            model: String, messages: List<WireMessage>, temperature: Double, maxTokens: Int, stop: List<String>, cancel: CancelToken, extra: Map<String, Double>,
        ): Flow<StreamEvent> = flow {
            asked += messages
            this@Phone.maxTokens = maxTokens
            emit(StreamEvent.Content(answer))
        }
    }

    private fun closedPort() = ServerSocket(0).use { it.localPort }

    private fun config(url: String, on: Boolean = true) =
        Config(baseUrl = url, model = "groß", userName = "Alex", fallbackLocal = on, localModel = "/modelle/klein.gguf", contextTokens = 32000, maxReplyTokens = 3000)

    private fun server(status: Int, body: String = "{}"): String {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { ex -> ex.requestBody.readBytes(); val b = body.toByteArray(); ex.sendResponseHeaders(status, b.size.toLong()); ex.responseBody.use { it.write(b) } }
        s.start()
        closing += { s.stop(0) }
        return "http://127.0.0.1:${s.address.port}/v1"
    }

    private fun engine(config: Config, phone: Phone, fallback: ServerFallback = ServerFallback()) =
        ChatEngine(ChatSession(config, Persona(name = "Mia")), { if (it.backend == BACKEND_LOCAL) phone else Providers.client(it.baseUrl, it.apiKey) }, fallback)

    private fun ChatEngine.ask(text: String) = runBlocking { send(text).toList() }

    @Test
    fun withoutAServerThePhoneAnswers() {
        val phone = Phone()
        val e = engine(config("http://127.0.0.1:${closedPort()}/v1"), phone)
        val events = e.ask("Hallo")
        assertEquals(listOf("Hallo", "Hier das Handy."), e.session.history.map { it.content })
        assertEquals(1, events.count { it is ChatEvent.OnPhone })
        assertTrue(events.filterIsInstance<ChatEvent.OnPhone>().single().reason.isNotBlank())
        assertTrue(events.none { it is ChatEvent.Notice })
        assertEquals(1024, phone.maxTokens) // die Antwort darf das kleine Fenster nicht aufbrauchen
    }

    @Test
    fun aLongHistoryIsCutToTheSmallerWindow() {
        val phone = Phone()
        val e = engine(config("http://127.0.0.1:${closedPort()}/v1"), phone)
        repeat(60) { e.session.addUser("Frage $it " + "wort ".repeat(80)); e.session.addAssistant("Antwort $it " + "wort ".repeat(80)) }
        e.ask("Und jetzt?")
        val sent = phone.asked.single()
        assertTrue(sent.sumOf { it.content.length } < LOCAL_MAX_CONTEXT * 4, "gesendet: ${sent.sumOf { it.content.length }} Zeichen")
        assertEquals("Und jetzt?", sent.last().content)
        assertEquals(122, e.session.history.size) // der Verlauf selbst bleibt ganz
    }

    @Test
    fun switchedOffOrWithoutAPhoneModelTheErrorStays() {
        for (c in listOf(config("http://127.0.0.1:${closedPort()}/v1", on = false), config("http://127.0.0.1:${closedPort()}/v1").copy(localModel = ""))) {
            val phone = Phone()
            val events = engine(c, phone).ask("Hallo")
            assertTrue(events.filterIsInstance<ChatEvent.Notice>().single().text.contains("nicht erreichbar"))
            assertTrue(phone.asked.isEmpty())
            assertEquals("Hallo", events.filterIsInstance<ChatEvent.RestoreInput>().single().text)
        }
    }

    @Test
    fun aWrongKeyIsReportedAndNotHidden() {
        val phone = Phone()
        val events = engine(config(server(401)), phone).ask("Hallo")
        assertTrue(events.filterIsInstance<ChatEvent.Notice>().single().text.contains("API-Schlüssel"))
        assertTrue(phone.asked.isEmpty())
    }

    @Test
    fun aModelThatCrashesOnTheServerIsReplaced() {
        // Die Modellliste antwortet, das Modell selbst nicht (HTTP 500)
        val llm = FakeLlm { null }
        closing += { llm.stop() }
        val phone = Phone()
        val e = engine(config(llm.url), phone)
        val events = e.ask("Hallo")
        assertEquals("Hier das Handy.", e.session.history.last().content)
        assertTrue(events.filterIsInstance<ChatEvent.OnPhone>().single().reason.contains("500"))
        e.session.config = config(llm.url)
        e.ask("Noch da?") // der Server gilt eine Weile als ausgefallen: keine zweite vergebliche Anfrage
        assertEquals(1, llm.requests.size)
        assertEquals(2, phone.asked.size)
    }

    @Test
    fun anAnswerThatBreaksOffIsGivenAgainByThePhone() {
        val s = ServerSocket(0)
        closing += { s.close() }
        Thread {
            while (!s.isClosed) runCatching {
                s.accept().use { c ->
                    val head = StringBuilder()
                    val input = c.getInputStream()
                    while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                    val out = c.getOutputStream()
                    if (head.startsWith("GET")) out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray())
                    else {
                        Regex("(?i)content-length: (\\d+)").find(head)?.let { input.readNBytes(it.groupValues[1].toInt()) }
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 9000\r\n\r\ndata: {\"choices\":[{\"delta\":{\"content\":\"Ein Anfang\"}}]}\n\n".toByteArray())
                    }
                    out.flush()
                }
            }
        }.apply { isDaemon = true }.start()
        val phone = Phone()
        val e = engine(config("http://127.0.0.1:${s.localPort}/v1"), phone)
        val events = e.ask("Hallo")
        assertTrue(events.any { it is ChatEvent.Live && "Ein Anfang" in it.content })
        assertEquals(listOf("Hallo", "Hier das Handy."), e.session.history.map { it.content })
    }

    /** Der Abbruch trifft den Empfänger, während er noch mit dem letzten Stück beschäftigt ist: Der Text kommt trotzdem ganz an, erst danach der Fehler. */
    @Test
    fun anErrorWaitsForTheTextBeforeIt() {
        val s = ServerSocket(0)
        closing += { s.close() }
        Thread {
            runCatching {
                s.accept().use { c ->
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(c.getInputStream().read().toChar())
                    Regex("(?i)content-length: (\\d+)").find(head)?.let { c.getInputStream().readNBytes(it.groupValues[1].toInt()) }
                    val pieces = listOf("Ein", " Anfang").joinToString("") { "data: {\"choices\":[{\"delta\":{\"content\":\"$it\"}}]}\n\n" }
                    c.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: 9000\r\n\r\n$pieces".toByteArray()); flush() }
                }
            }
        }.apply { isDaemon = true }.start()
        val seen = mutableListOf<String>()
        kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.flow.flow {
                try {
                    ChatClient("http://127.0.0.1:${s.localPort}/v1").streamChat("m", listOf(WireMessage("user", "x")), 0.5, 10, emptyList(), CancelToken()).collect {
                        kotlinx.coroutines.delay(150) // solange bricht der Server ab
                        emit((it as StreamEvent.Content).text)
                    }
                } catch (e: LlmException) {
                    emit("Fehler") // darf nach dem Fehler noch ausgeben
                }
            }.collect { seen += it }
        }
        assertEquals(listOf("Ein", " Anfang", "Fehler"), seen)
    }

    @Test
    fun theServerIsUsedAgainWhenItIsBack() {
        var up = false
        var time = 0L
        var probes = 0
        val changes = mutableListOf<String?>()
        val f = ServerFallback({ probes++; if (!up) throw LlmException("weg", serverDown = true) }, { time }) { changes += it }
        val c = config("http://pc:1234/v1")
        assertEquals(BACKEND_LOCAL, f.resolve(c).backend)
        up = true
        assertEquals(BACKEND_LOCAL, f.resolve(c).backend) // das Ergebnis gilt eine Weile
        assertEquals(1, probes)
        time += ServerFallback.CHECK_MS
        assertEquals(c, f.resolve(c))
        assertEquals(listOf("weg", null), changes)
        assertEquals(c, f.known(c))
        assertNull(f.failed(c, LlmException("Nicht autorisiert")))
        assertEquals(LOCAL_MAX_CONTEXT, f.failed(c, LlmException("aus", serverDown = true))!!.contextTokens)
        assertEquals(BACKEND_SERVER, f.known(c.copy(baseUrl = "http://anderer:1/v1")).backend) // ein anderer Server ist davon nicht betroffen
    }

    @Test
    fun singleRequestsOnlySwitchWhenTheyFit() = runBlocking {
        val phone = Phone()
        val f = ServerFallback()
        val c = config("http://127.0.0.1:${closedPort()}/v1")
        val b = f.backend(c) { if (it.backend == BACKEND_LOCAL) phone else Providers.client(it.baseUrl, it.apiKey) }
        val answer = b.streamChat("groß", listOf(WireMessage("user", "Kurz")), 0.3, 200).toList()
        assertEquals(StreamEvent.Content("Hier das Handy."), answer.single())
        assertFailsWith<LlmException> { b.streamChat("groß", listOf(WireMessage("user", "x".repeat(40_000))), 0.3, 200).toList() }
        assertEquals(1, phone.asked.size)
    }

    @Test
    fun pingKnowsRunningServersFromMissingOnes() {
        Providers.client(server(200), "").ping()
        Providers.client(server(401), "").ping()
        assertTrue(assertFailsWith<LlmException> { Providers.client(server(502), "").ping() }.serverDown)
        assertTrue(assertFailsWith<LlmException> { Providers.client("http://127.0.0.1:${closedPort()}/v1", "").ping() }.serverDown)
    }

    @Test
    fun theSettingIsOffByDefaultAndSaved() {
        assertFalse(Config().fallbackLocal)
        assertTrue(Config.fromJson(Config(fallbackLocal = true).toJson()).fallbackLocal)
        assertFalse(ServerFallback.available(config("http://x/v1").copy(backend = BACKEND_LOCAL)))
    }
}
