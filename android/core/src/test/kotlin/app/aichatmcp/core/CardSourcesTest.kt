package app.aichatmcp.core

import app.aichatmcp.core.CardSources.Source
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Charakterkarten per Adresse: gespiegelt aus tests/test_card_sources.py. */
class CardSourcesTest {
    private fun image(format: String): ByteArray {
        val img = java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_INT_RGB)
        return ByteArrayOutputStream().also { javax.imageio.ImageIO.write(img, format, it) }.toByteArray()
    }

    private fun cardPng(name: String): ByteArray = CharacterCard.writePng(
        image("png"),
        JsonObject(mapOf("spec" to JsonPrimitive("chara_card_v2"), "data" to JsonObject(mapOf("name" to JsonPrimitive(name), "description" to JsonPrimitive("D"))))),
    )

    private val chub = """
        {"node": {"name": "Ignored", "topics": ["fantasy"], "max_res_url": "https://avatars.charhub.io/a/b/chara_card_v2.png",
                  "definition": {"name": "Seraphina", "personality": "{{char}} guards the forest.", "tavern_personality": "kind",
                                 "scenario": "Glade", "first_message": "Hi {{user}}", "example_dialogs": "<START>", "description": "notes",
                                 "system_prompt": "", "embedded_lorebook": {"entries": []}}}}
    """.trimIndent()

    private fun fake(pages: Map<String, ByteArray>, calls: MutableList<String> = mutableListOf()) = CardSources.Http { url ->
        calls += url
        pages[url] ?: throw CardException("404 $url")
    }

    private fun str(o: JsonObject, key: String) = o[key]!!.jsonPrimitive.content

    @Test
    fun portals() {
        val cases = mapOf(
            "https://chub.ai/characters/someone/seraphina-1234" to Source("chub", "someone/seraphina-1234"),
            "https://www.characterhub.org/characters/someone/seraphina?x=1" to Source("chub", "someone/seraphina"),
            "https://chub.ai/someone/seraphina" to Source("chub", "someone/seraphina"),
            "https://aicharactercards.com/charactercards/fantasy/author/seraphina/" to Source("aicc", "author/seraphina"),
            "https://realm.risuai.net/character/7adb0ed8-d818-55c8-20b3-506980fb40f0" to Source("risu", "7adb0ed8-d818-55c8-20b3-506980fb40f0"),
            "https://pygmalion.chat/character/0f5c8a2e-1111-2222-3333-444455556666" to Source("pygmalion", "0f5c8a2e-1111-2222-3333-444455556666"),
            "  https://example.org/cards/bob.png  " to Source("direct", "https://example.org/cards/bob.png"),
        )
        for ((url, expected) in cases) assertEquals(expected, CardSources.resolve(url), url)
        assertEquals("https://api.chub.ai/api/characters/someone/seraphina%201?full=true", CardSources.downloadUrl(Source("chub", "someone/seraphina 1")))
        assertEquals("https://aicharactercards.com/wp-json/pngapi/v1/image/author/seraphina", CardSources.downloadUrl(Source("aicc", "author/seraphina")))
        assertTrue(CardSources.downloadUrl(Source("risu", "abc")).startsWith("https://realm.risuai.net/api/v1/download/png-v3/abc"))
        assertEquals("https://server.pygmalion.chat/api/export/character/u/v2", CardSources.downloadUrl(Source("pygmalion", "u")))
    }

    @Test
    fun badAddresses() {
        for (url in listOf(
            "chub.ai/characters/a/b", "ftp://example.org/x.png", "file:///C:/x.png", "https://chub.ai/lorebooks/a/b",
            "https://chub.ai/characters/a", "https://realm.risuai.net/character/", "https://janitorai.com/characters/x",
        )) assertFailsWith<CardException>(url) { CardSources.resolve(url) }
    }

    @Test
    fun chubBuildsCardAndLoadsImage() {
        val jpeg = image("jpg")
        val calls = mutableListOf<String>()
        val api = "https://api.chub.ai/api/characters/someone/seraphina?full=true"
        val read = CardSources.fetch(
            "https://chub.ai/characters/someone/seraphina",
            fake(mapOf(api to chub.toByteArray(), "https://avatars.charhub.io/a/b/chara_card_v2.png" to jpeg), calls),
        )
        assertEquals(
            listOf("Seraphina", "{{char}} guards the forest.", "kind", "Hi {{user}}", "notes", "someone"),
            listOf("name", "description", "personality", "first_mes", "creator_notes", "creator").map { str(read.data, it) },
        )
        assertEquals(JsonArray(listOf(JsonPrimitive("fantasy"))), read.data["tags"])
        assertContentEquals(jpeg, read.png)
        assertEquals(
            listOf("https://avatars.charhub.io/avatars/someone/seraphina/chara_card_v2.png", api, "https://avatars.charhub.io/a/b/chara_card_v2.png"),
            calls,
        )
        assertNull(CardSources.fetch("https://chub.ai/characters/someone/seraphina", fake(mapOf(api to chub.toByteArray()))).png)
        val forbidden = assertFailsWith<CardException> {
            CardSources.fetch("https://chub.ai/characters/someone/seraphina") { url -> throw CardException("Der Server meldet 403 (Forbidden) für $url") }
        }
        assertTrue("als PNG herunterladen" in forbidden.message.orEmpty())
    }

    @Test
    fun pngPortalsPygmalionAndDirect() {
        val aicc = CardSources.fetch(
            "https://aicharactercards.com/charactercards/x/author/bob",
            fake(mapOf("https://aicharactercards.com/wp-json/pngapi/v1/image/author/bob" to cardPng("Bob"))),
        )
        assertEquals("Bob", str(aicc.data, "name"))
        assertTrue(CharacterCard.isPng(aicc.png!!))
        val jpeg = image("jpg")
        val pyg = """{"character": {"spec": "chara_card_v2", "data": {"name": "Ann", "description": "x", "avatar": "https://img.example/ann.jpg"}}}"""
        val ann = CardSources.fetch(
            "https://pygmalion.chat/character/0f5c8a2e-1111-2222-3333-444455556666",
            fake(mapOf("https://server.pygmalion.chat/api/export/character/0f5c8a2e-1111-2222-3333-444455556666/v2" to pyg.toByteArray(), "https://img.example/ann.jpg" to jpeg)),
        )
        assertEquals("Ann", str(ann.data, "name"))
        assertContentEquals(jpeg, ann.png)
        val bob = CardSources.fetch("https://example.org/bob.json", fake(mapOf("https://example.org/bob.json" to """{"name": "Bob", "description": "Pirat"}""".toByteArray())))
        assertEquals("Bob", str(bob.data, "name"))
        assertNull(bob.png)
        val page = assertFailsWith<CardException> {
            CardSources.fetch("https://example.org/page", fake(mapOf("https://example.org/page" to "<!DOCTYPE html><html></html>".toByteArray())))
        }
        assertTrue("Webseite" in page.message.orEmpty())
    }

    @Test
    fun chubPngFromImageServerNeedsNoApi() {
        val calls = mutableListOf<String>()
        val read = CardSources.fetch(
            "https://chub.ai/characters/someone/bob",
            fake(mapOf("https://avatars.charhub.io/avatars/someone/bob/chara_card_v2.png" to cardPng("Bob")), calls),
        )
        assertEquals("Bob", str(read.data, "name"))
        assertTrue(CharacterCard.isPng(read.png!!))
        assertEquals(1, calls.size) // die API (403 ohne Anmeldung) wird gar nicht gefragt
    }

    private val search = """
        {"data": {"count": 1134, "nodes": [
          {"name": "Knight", "fullPath": "planewalker/knight-2460a675", "tagline": "Tank.", "starCount": 261, "nChats": 645, "nTokens": 877,
           "topics": ["Fantasy", "Male"], "nsfw_image": false, "avatar_url": "https://avatars.charhub.io/avatars/planewalker/knight-2460a675/avatar.webp"},
          {"name": "Spicy", "fullPath": "a/spicy", "topics": ["NSFW"], "nsfw_image": false},
          {"name": "Pic", "fullPath": "a/pic", "topics": [], "nsfw_image": true},
          {"name": "Kaputt"}
        ]}}
    """.trimIndent()

    @Test
    fun searchUrlAndParseWithContentFilter() {
        val url = CardSources.searchUrl(" Ritter & Co ", page = 2)
        assertTrue(url.startsWith("https://api.chub.ai/search?"), url)
        for (part in listOf("search=Ritter+%26+Co", "page=2", "nsfw=false", "nsfl=false", "sort=download_count")) assertTrue(part in url, part)
        assertTrue("nsfw=true" in CardSources.searchUrl("x", nsfw = true))
        assertTrue("sort=download_count" in CardSources.searchUrl("x", sort = "kaputt"))
        val calls = mutableListOf<String>()
        val http = CardSources.Http { calls += it; search.toByteArray() }
        val filtered = CardSources.search("knight", http)
        assertEquals(listOf("Knight") to 1134, filtered.hits.map { it.name } to filtered.count)
        val knight = filtered.hits[0]
        assertEquals(
            listOf<Any>("https://chub.ai/characters/planewalker/knight-2460a675", 261, 645, 877, "Tank."),
            listOf<Any>(knight.url, knight.stars, knight.chats, knight.tokens, knight.tagline),
        )
        assertTrue("nsfw=false" in calls[0])
        val all = CardSources.search("knight", http, allowNsfw = true)
        assertEquals(listOf("Knight", "Spicy", "Pic"), all.hits.map { it.name })
        assertEquals(listOf(false, true, true), all.hits.map { it.nsfw })
    }

    @Test
    fun keyGoesOnlyToChubApi() {
        val server = MockWebServer()
        repeat(2) { server.enqueue(MockResponse().setBody("x")) }
        server.start()
        try {
            // Der lokale Server ist nicht api.chub.ai: der Schlüssel darf dort nicht ankommen
            CardSources.OkHttp(chubKey = "geheim").get(server.url("/a").toString())
            assertNull(server.takeRequest().getHeader(CardSources.CHUB_KEY_HEADER))
            CardSources.OkHttp().get(server.url("/b").toString())
            assertNull(server.takeRequest().getHeader(CardSources.CHUB_KEY_HEADER))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun okHttpAgainstLocalServer() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody(Buffer().write(cardPng("Local"))))
        server.enqueue(MockResponse().setResponseCode(404))
        server.start()
        try {
            val http = CardSources.OkHttp()
            assertEquals("Local", str(CardSources.fetch(server.url("/card.png").toString(), http).data, "name"))
            val missing = assertFailsWith<CardException> { http.get(server.url("/missing").toString()) }
            assertTrue("404" in missing.message.orEmpty())
            assertEquals(CardSources.USER_AGENT, server.takeRequest().getHeader("User-Agent"))
        } finally {
            server.shutdown()
        }
    }
}
