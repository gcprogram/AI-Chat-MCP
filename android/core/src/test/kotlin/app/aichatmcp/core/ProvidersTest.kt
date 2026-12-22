package app.aichatmcp.core

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ProvidersTest {
    @Test
    fun addsV1ToBareServerAddress() {
        assertEquals("https://10.0.0.5:11411/v1", Providers.normalizeUrl(" https://10.0.0.5:11411/ "))
        assertEquals("http://pc:1234/v1", Providers.normalizeUrl("http://pc:1234"))
    }

    @Test
    fun keepsAddressesWithPath() {
        listOf("http://pc:1234/v1", "https://generativelanguage.googleapis.com/v1beta/openai", "https://example.org/api").forEach { assertEquals(it, Providers.normalizeUrl(it)) }
        assertEquals("", Providers.normalizeUrl("  "))
    }

    @Test
    fun storedConfigIsRepairedWhenLoading() {
        assertEquals("https://10.0.0.5:11411/v1", Config(baseUrl = "https://10.0.0.5:11411").sanitize().baseUrl)
        assertEquals("http://127.0.0.1:1234/v1", Config(baseUrl = " ").sanitize().baseUrl)
    }

    @Test
    fun ownServerIsNotFiledUnderOpenAi() {
        assertEquals(Providers.CUSTOM, Providers.matching("openai", "https://10.0.0.5:11411/v1"))
        assertEquals("openai", Providers.matching("openai", "https://api.openai.com/v1"))
        assertEquals(Providers.LMSTUDIO, Providers.matching(Providers.LMSTUDIO, "https://10.0.0.5:11411/v1"))
        assertEquals(Providers.CUSTOM, Providers.matching(Providers.CUSTOM, "https://api.openai.com/v1"))
    }

    /** llm-server legt bei falschem Schlüssel einfach auf (nginx 444): die Meldung nennt dann Schlüssel und Adresse statt "nicht erreichbar". */
    @Test
    fun hangUpPointsToKeyOrAddress() {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                runCatching { while (true) server.accept().use { s -> val r = s.getInputStream().bufferedReader(); while (!r.readLine().isNullOrEmpty()) Unit } }
            }
            val error = assertFailsWith<LlmException> { Providers.client("http://127.0.0.1:${server.localPort}/v1", "falsch").listModels() }
            assertTrue("API-Schlüssel" in error.message.orEmpty(), error.message)
        }
    }
}
