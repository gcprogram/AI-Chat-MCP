package app.aichatmcp.core

import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetAddress
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Server mit eigener Zertifizierungsstelle (llm-server, `./llm.sh cert`): Der Client vertraut zusätzlich zum System der eingetragenen CA,
 * prüft die Adresse und erklärt Zertifikatsfehler. Testzertifikate: src/test/resources/tls (EC, gültig für 127.0.0.1).
 */
class OwnCaTest {
    private fun res(name: String) = File(javaClass.getResource("/tls/$name")!!.toURI())
    private val ca get() = res("ca.crt").readText()
    private val foreign get() = res("other-ca.crt").readText()
    private lateinit var server: SSLServerSocket
    private val port get() = server.localPort
    private val url get() = "https://127.0.0.1:$port/v1"

    @BeforeTest
    fun start() {
        val keys = KeyStore.getInstance("PKCS12").apply { res("server.p12").inputStream().use { load(it, "test".toCharArray()) } }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, "test".toCharArray()) }
        val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        server = ctx.serverSocketFactory.createServerSocket(0, 5, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        Thread {
            while (!server.isClosed) {
                try {
                    server.accept().use { sock ->
                        val input = sock.getInputStream().bufferedReader()
                        while (input.readLine().orEmpty().isNotEmpty()) { /* Kopfzeilen lesen */ }
                        val body = """{"data":[{"id":"m1"},{"id":"embed-x"}]}"""
                        sock.getOutputStream().write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body").toByteArray(),
                        )
                    }
                } catch (_: Exception) {
                    // Handshake abgelehnt (Test mit falscher CA) oder Server beendet
                }
            }
        }.apply { isDaemon = true }.start()
    }

    @AfterTest
    fun stop() = server.close()

    private fun models(pem: String, address: String = url) = Providers.client(address, "t", pem).listModels()

    @Test
    fun serverWithOurCaIsTrusted() {
        assertEquals(listOf("m1"), models(ca))
    }

    @Test
    fun withoutOrWithAForeignCaTheMessageSaysWhatToDo() {
        for (pem in listOf("", foreign)) {
            val e = assertFailsWith<LlmException> { models(pem) }
            assertContains(e.message.orEmpty(), "nicht vertraut")
            assertContains(e.message.orEmpty(), "llm-ca.crt")
        }
    }

    @Test
    fun wrongAddressNamesLlmShCert() {
        val e = assertFailsWith<LlmException> { models(ca, "https://localhost:$port/v1") } // steht nicht im Zertifikat
        assertContains(e.message.orEmpty(), "gilt nicht für localhost")
        assertContains(e.message.orEmpty(), "./llm.sh cert")
    }

    @Test
    fun brokenCaTextIsRejectedWithAClearMessage() {
        val e = assertFailsWith<LlmException> { models("kein zertifikat") }
        assertContains(e.message.orEmpty(), "kein Zertifikat")
    }

    @Test
    fun caIsParsedAndFingerprintMatchesOpenSsl() {
        val certs = OwnCa.parse(ca)
        assertEquals(1, certs.size)
        assertEquals("89:E7:6C:BC:10:4A:04:61:D2:A4:E0:6D:2C:71:39:58:60:0C:2B:98:49:E6:A8:B0:53:66:87:49:D6:D0:C5:63", OwnCa.fingerprint(certs[0]))
        assertNotNull(OwnCa.describe(ca))
        assertTrue(OwnCa.parse("müll").isEmpty() && OwnCa.describe("") == null)
    }

    @Test
    fun streamingChatAlsoReportsCertificateProblems() = runBlocking {
        val client = Providers.client(url, "t", foreign)
        val e = assertFailsWith<LlmException> { client.streamChat("m", emptyList(), 0.7, 5).collect { } }
        assertContains(e.message.orEmpty(), "nicht vertraut")
    }

    @Test
    fun configKeepsTheCaTextInJson() {
        val c = Config(caPem = "  $ca ").sanitize()
        assertEquals(ca.trim(), Config.fromJson(c.toJson()).caPem)
        assertEquals("", Config.fromJson("{}").caPem)
    }

    /** Die eigene CA kommt zu den Zertifikaten des Systems dazu: öffentliche Anbieter bleiben mit eingetragener CA erreichbar. */
    @Test
    fun ownCaIsAddedToSystemCertificates() {
        val own = OwnCa.parse(ca)
        val issuers = OwnCa.trustManager(own).acceptedIssuers.map { it.subjectX500Principal }
        assertTrue(own.all { it.subjectX500Principal in issuers })
        assertTrue(issuers.size > own.size + 10)
    }
}
