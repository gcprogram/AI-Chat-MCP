package app.aichatmcp.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Spiegelt tests/test_warm_up.py: Vorladen nur bei eigenem Server im Heimnetz, Nachrichten enden mit einer Nutzerzeile. */
class WarmUpTest {
    @Test
    fun homeNetworkAndOwnComputerCountAsLocal() {
        for (url in listOf("http://localhost:1234/v1", "http://127.0.0.1:1234/v1", "http://192.168.0.10:1234/v1", "http://10.0.0.5/v1",
            "http://172.20.1.2:1234/v1", "http://pc:1234/v1", "http://studio.local:1234/v1", "192.168.0.10:1234", "http://[::1]:1234/v1")) {
            assertTrue(isLocalServer(url), url)
        }
    }

    @Test
    fun internetProvidersAreNotWarmed() {
        for (url in listOf("https://api.openai.com/v1", "https://openrouter.ai/api/v1", "http://8.8.8.8/v1", "http://172.32.0.1/v1", "")) {
            assertFalse(isLocalServer(url), url)
        }
    }

    @Test
    fun messagesEndWithAUserLine() {
        val system = WireMessage("system", "Du bist Mia.")
        assertEquals(listOf(system, WireMessage("user", "Hallo")), warmUpMessages(listOf(system)))
        val history = listOf(system, WireMessage("user", "Hi"))
        assertEquals(history, warmUpMessages(history))
    }
}
