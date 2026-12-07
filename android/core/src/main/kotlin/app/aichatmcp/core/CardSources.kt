package app.aichatmcp.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Charakterkarten per Adresse laden (Gegenstück: chat_app/card_sources.py). Abläufe wie in SillyTavern (src/endpoints/content-manager.js).
 *
 * Unterstützt: Chub (chub.ai, characterhub.org), aicharactercards.com, RisuRealm, Pygmalion und direkte Links auf eine PNG- oder JSON-Karte.
 * JanitorAI fehlt bewusst (Download über eine Cloudflare-geschützte POST-Schnittstelle von Dritten). Nur http/https, mit Zeit- und Größenbegrenzung.
 *
 * Chub: zuerst die fertige PNG-Karte vom Bildserver (avatars.charhub.io/avatars/<Autor>/<Figur>/chara_card_v2.png, ohne Anmeldung), erst dann die API
 * (verweigert einzelne Figuren ohne Anmeldung mit 403). Ein API-Schlüssel des Nutzers geht als Header CH-API-KEY nur an api.chub.ai ([OkHttp]).
 * Die Suche ([search]) braucht keine Anmeldung; der Inhaltsfilter ist standardmäßig an.
 */
object CardSources {
    const val TIMEOUT_SECONDS = 20L
    const val MAX_BYTES = 25 * 1024 * 1024
    const val USER_AGENT = "AI-Chat-MCP"
    const val CHUB_API_HOST = "api.chub.ai"
    const val CHUB_KEY_HEADER = "CH-API-KEY" // Name laut Chub-Frontend; am echten Konto zu prüfen
    const val PAGE_SIZE = 24
    val CHUB_SORTS = linkedMapOf("download_count" to "Beliebt", "star_count" to "Sterne", "last_activity_at" to "Neu")
    private val NSFW_TOPICS = setOf("nsfw", "nsfl")

    private val CHUB_HOSTS = setOf("chub.ai", "www.chub.ai", "characterhub.org", "www.characterhub.org", "venus.chub.ai")
    private val UUID = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}", RegexOption.IGNORE_CASE)
    private val RISU = Regex("^/character/([a-f0-9-]+)/?$", RegexOption.IGNORE_CASE)

    /** Wohin eine Adresse führt: kind = chub | aicc | risu | pygmalion | direct; id = Kennung beim Portal (bei direct die Adresse). */
    data class Source(val kind: String, val id: String)

    /** GET-Abruf als Bytes; Fehler als [CardException] mit verständlichem Text. */
    fun interface Http {
        fun get(url: String): ByteArray
    }

    /** Erkennt das Portal an der Adresse. [CardException], wenn die Adresse nicht passt (Text für den Nutzer). */
    fun resolve(input: String): Source {
        val url = input.trim()
        val uri = runCatching { URI(url) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        val host = uri?.host?.lowercase()
        if ((scheme != "http" && scheme != "https") || host.isNullOrEmpty()) {
            throw CardException("Bitte eine vollständige Adresse mit http:// oder https:// angeben.")
        }
        val path = uri.rawPath.orEmpty()
        var parts = path.split('/').filter { it.isNotEmpty() }
        if (host in CHUB_HOSTS || host.endsWith(".chub.ai")) {
            if (parts.firstOrNull()?.lowercase() == "characters") parts = parts.drop(1)
            if (parts.size >= 2 && parts[0].lowercase() !in setOf("lorebooks", "search", "users")) return Source("chub", "${parts[0]}/${parts[1]}")
            throw CardException("Chub-Adresse nicht erkannt: erwartet wird chub.ai/characters/<Autor>/<Figur>.")
        }
        if (host.endsWith("aicharactercards.com")) {
            if (parts.size >= 2) return Source("aicc", "${parts[parts.size - 2]}/${parts.last()}")
            throw CardException("aicharactercards-Adresse nicht erkannt: erwartet wird die Seite einer Figur.")
        }
        if (host == "realm.risuai.net") {
            RISU.find(path)?.let { return Source("risu", it.groupValues[1]) }
            throw CardException("RisuRealm-Adresse nicht erkannt: erwartet wird realm.risuai.net/character/<Kennung>.")
        }
        if (host.endsWith("pygmalion.chat")) {
            UUID.find(url)?.let { return Source("pygmalion", it.value) }
            throw CardException("Pygmalion-Adresse nicht erkannt (keine Kennung gefunden).")
        }
        if ("janitorai" in host || "jannyai" in host) {
            throw CardException("JanitorAI wird nicht unterstützt: dort die Karte als PNG herunterladen und als Datei importieren.")
        }
        return Source("direct", url)
    }

    private fun quote(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** Adresse, von der zuerst geladen wird. */
    fun downloadUrl(source: Source): String = when (source.kind) {
        "chub" -> source.id.split("/", limit = 2).let { (creator, project) ->
            "https://api.chub.ai/api/characters/${quote(creator)}/${quote(project)}?full=true"
        }
        "aicc" -> "https://aicharactercards.com/wp-json/pngapi/v1/image/${source.id}"
        "risu" -> "https://realm.risuai.net/api/v1/download/png-v3/${source.id}?non_commercial=true"
        "pygmalion" -> "https://server.pygmalion.chat/api/export/character/${source.id}/v2"
        else -> source.id
    }

    /** Fertige PNG-Karte einer Chub-Figur auf dem Bildserver (ohne Anmeldung). */
    fun chubPngUrl(chubId: String): String = chubId.split("/", limit = 2).let { (creator, project) ->
        "https://avatars.charhub.io/avatars/${quote(creator)}/${quote(project)}/chara_card_v2.png"
    }

    private fun json(data: ByteArray, what: String): JsonObject =
        runCatching { AppJson.parseToJsonElement(String(data, Charsets.UTF_8).trimStart('﻿')) }.getOrNull() as? JsonObject
            ?: throw CardException("$what: Antwort ist kein JSON.")

    private fun JsonObject.obj(key: String) = this[key] as? JsonObject

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Kartenfelder aus der Chub-Antwort (node.definition), Abbildung wie in SillyTavern. */
    fun chubCard(metadata: JsonObject, creator: String): JsonObject {
        val node = metadata.obj("node") ?: JsonObject(emptyMap())
        val definition = node.obj("definition")?.takeIf { it.isNotEmpty() } ?: throw CardException("Chub: Die Antwort enthält keine Figur.")
        val fields = linkedMapOf<String, JsonElement?>(
            "name" to (if (definition.str("name").isNullOrEmpty()) node["name"] else definition["name"]),
            "description" to definition["personality"], "personality" to definition["tavern_personality"], "scenario" to definition["scenario"],
            "first_mes" to definition["first_message"], "mes_example" to definition["example_dialogs"], "creator_notes" to definition["description"],
            "system_prompt" to definition["system_prompt"], "post_history_instructions" to definition["post_history_instructions"],
            "alternate_greetings" to definition["alternate_greetings"], "tags" to node["topics"], "creator" to JsonPrimitive(creator),
            "character_book" to definition["embedded_lorebook"], "extensions" to definition["extensions"],
        )
        val data = JsonObject(fields.filterValues { it != null && it !is JsonNull }.mapValues { it.value!! })
        return CharacterCard.normalize(JsonObject(mapOf("spec" to JsonPrimitive("chara_card_v2"), "spec_version" to JsonPrimitive("2.0"), "data" to data)))
    }

    /** Lädt die Karte hinter einer Adresse; das Bild in [CardRead.png] kann PNG, JPEG oder WebP sein (oder fehlen). */
    fun fetch(url: String, http: Http): CardRead {
        val source = resolve(url)
        if (source.kind == "chub") {
            try {
                return CharacterCard.read(http.get(chubPngUrl(source.id))) // fertige Karte vom Bildserver
            } catch (_: CardException) {
                // fehlt oder ohne Kartendaten: über die API
            }
        }
        val first = try {
            http.get(downloadUrl(source))
        } catch (e: CardException) {
            val message = e.message.orEmpty()
            if (source.kind == "chub" && ("401" in message || "403" in message)) {
                throw CardException(
                    "$message\nChub gibt diese Figur ohne Anmeldung nicht heraus. Abhilfe: den eigenen Chub-API-Schlüssel unter „Zugangsdaten“ " +
                        "eintragen, oder auf chub.ai die Karte als PNG herunterladen und mit „Datei importieren“ laden.",
                )
            }
            throw e
        }
        when (source.kind) {
            "chub" -> {
                val metadata = json(first, "Chub")
                val node = metadata.obj("node") ?: JsonObject(emptyMap())
                return CardRead(chubCard(metadata, source.id.substringBefore('/')), optionalImage(node.str("max_res_url") ?: node.str("avatar_url"), http))
            }
            "pygmalion" -> {
                val character = json(first, "Pygmalion").obj("character") ?: throw CardException("Pygmalion: Die Antwort enthält keine Figur.")
                return CardRead(CharacterCard.normalize(character), optionalImage(character.obj("data")?.str("avatar"), http))
            }
        }
        return try {
            CharacterCard.read(first)
        } catch (e: CardException) {
            if (source.kind == "direct" && String(first, 0, minOf(first.size, 200), Charsets.UTF_8).trimStart().startsWith("<")) {
                throw CardException(
                    "Unter der Adresse liegt eine Webseite, keine Karte. Bitte den Link auf die PNG- oder JSON-Datei nehmen " +
                        "(oder die Seite einer Figur bei Chub, aicharactercards.com, RisuRealm oder Pygmalion).",
                )
            }
            throw e
        }
    }

    /** Ein Suchtreffer bei Chub (Felder aus api.chub.ai/search, data.nodes). */
    data class ChubHit(
        val name: String, val fullPath: String, val tagline: String, val avatarUrl: String,
        val stars: Int, val chats: Int, val tokens: Int, val nsfw: Boolean, val topics: List<String>,
    ) {
        val url: String get() = "https://chub.ai/characters/$fullPath"
    }

    data class ChubResults(val hits: List<ChubHit>, val count: Int)

    fun searchUrl(query: String, page: Int = 1, nsfw: Boolean = false, sort: String = "download_count", first: Int = PAGE_SIZE): String {
        val params = linkedMapOf(
            "search" to query.trim(), "first" to first.toString(), "page" to maxOf(1, page).toString(),
            "sort" to (if (sort in CHUB_SORTS) sort else "download_count"), "asc" to "false",
            "nsfw" to nsfw.toString(), "nsfl" to "false", "include_forks" to "false",
        )
        return "https://$CHUB_API_HOST/search?" + params.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
    }

    private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() ?: 0

    /**
     * Treffer und Gesamtzahl. Mit Inhaltsfilter ([allowNsfw] = false) fallen zusätzlich Treffer mit NSFW-Bild oder -Schlagwort weg,
     * denn nicht jeder Autor setzt das Kennzeichen, nach dem der Server filtert.
     */
    fun parseSearch(data: ByteArray, allowNsfw: Boolean = false): ChubResults {
        val obj = json(data, "Chub-Suche")
        val block = obj.obj("data") ?: obj
        val hits = (block["nodes"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { element ->
            val node = element as? JsonObject ?: return@mapNotNull null
            val path = node.str("fullPath") ?: return@mapNotNull null
            val topics = (node["topics"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            val nsfw = (node["nsfw_image"] as? JsonPrimitive)?.content == "true" || topics.any { it.lowercase() in NSFW_TOPICS }
            if (nsfw && !allowNsfw) return@mapNotNull null
            ChubHit(
                name = node.str("name")?.ifEmpty { null } ?: path, fullPath = path, tagline = node.str("tagline").orEmpty(),
                avatarUrl = node.str("avatar_url").orEmpty(), stars = node.int("starCount"), chats = node.int("nChats"),
                tokens = node.int("nTokens"), nsfw = nsfw, topics = topics,
            )
        }
        val count = (block["count"] as? JsonPrimitive)?.content?.toIntOrNull() ?: hits.size
        return ChubResults(hits, count)
    }

    /** Sucht Figuren bei Chub. Standard: Inhaltsfilter an (keine NSFW-Figuren). */
    fun search(query: String, http: Http, page: Int = 1, allowNsfw: Boolean = false, sort: String = "download_count"): ChubResults =
        parseSearch(http.get(searchUrl(query, page, allowNsfw, sort)), allowNsfw)

    /** Bild der Figur; fehlt es oder lädt es nicht, gibt es eben keinen Avatar (die Figur selbst ist schon da). */
    private fun optionalImage(url: String?, http: Http): ByteArray? {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return null
        return try {
            http.get(url)
        } catch (_: CardException) {
            null
        }
    }

    /** GET über OkHttp mit Zeit- und Größenbegrenzung, nur http/https; [chubKey] geht nur an api.chub.ai. */
    class OkHttp(client: OkHttpClient = OkHttpClient(), private val chubKey: String = "") : Http {
        private val http = client.newBuilder().callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).build()

        override fun get(url: String): ByteArray {
            if (!(url.startsWith("http://") || url.startsWith("https://"))) throw CardException("Nur http/https: $url")
            val builder = Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept", "*/*")
            if (chubKey.isNotEmpty() && keyAllowed(url)) builder.header(CHUB_KEY_HEADER, chubKey)
            val request = builder.build()
            try {
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw CardException("Der Server meldet ${response.code} (${response.message}) für $url")
                    val body = response.body ?: throw CardException("Leere Antwort von $url")
                    if (body.contentLength() > MAX_BYTES) throw CardException("Die Datei ist größer als 25 MB.")
                    val bytes = body.byteStream().use { it.readNBytesCompat(MAX_BYTES + 1) }
                    if (bytes.size > MAX_BYTES) throw CardException("Die Datei ist größer als 25 MB.")
                    return bytes
                }
            } catch (e: IOException) {
                throw CardException("Laden fehlgeschlagen: ${e.message}")
            } catch (e: IllegalArgumentException) {
                throw CardException("Ungültige Adresse: $url")
            }
        }

        private fun keyAllowed(url: String) = runCatching { URI(url).host?.lowercase() == CHUB_API_HOST }.getOrDefault(false)

        private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (out.size() < limit) {
                val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
                if (n < 0) break
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }
    }
}
