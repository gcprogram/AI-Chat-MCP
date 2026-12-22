package app.aichatmcp.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Ein Treffer zu einer Figur. [text] ist schon da (AniList, Websuche) oder wird mit [FigureWeb.load] geholt (Wikipedia). [image]: Adresse eines Bildes oder leer. */
data class WebFigure(val title: String, val source: String, val url: String, val intro: String, val image: String = "", val text: String = "", val wiki: String = "")

/** Treffer und was unterwegs nicht klappte (z. B. Websuche blockiert). */
data class WebFigures(val hits: List<WebFigure>, val notes: List<String>)

/**
 * Sucht eine Buch-, Film- oder Manga-Figur im Netz: AniList (Manga/Anime, mit Bild) und Wikipedia (deutsch und englisch) über ihre offenen Schnittstellen,
 * dazu auf Wunsch die Websuche der App ([webSearch]). Die Schnittstellen brauchen keine Suchmaschine, deshalb stört deren Bot-Abfrage hier nicht.
 * Gesendet werden nur Name und Werk.
 */
class FigureWeb(
    private val get: (String) -> String,
    private val postJson: (String, String) -> String,
    private val webSearch: ((String) -> String)? = null,
) {
    fun search(name: String, work: String, german: Boolean): WebFigures {
        val hits = mutableListOf<WebFigure>()
        val notes = mutableListOf<String>()
        fun attempt(label: String, block: () -> List<WebFigure>) {
            try {
                hits += block()
            } catch (e: Exception) {
                notes += "$label: ${e.message ?: e::class.simpleName}"
            }
        }
        attempt("AniList") { parseAniList(postJson(ANILIST, aniListRequest(name)), work) }
        for (lang in if (german) listOf("de", "en") else listOf("en", "de")) {
            attempt("Wikipedia ($lang)") { parseWikipedia(get(wikiSearchUrl(lang, listOf(name, work).filter { it.isNotBlank() }.joinToString(" "))), lang) }
        }
        if (webSearch != null) attempt(if (german) "Websuche" else "Web search") {
            val query = listOf(name, work, if (german) "Figur Charakter Persönlichkeit" else "character personality").filter { it.isNotBlank() }.joinToString(" ")
            val text = webSearch.invoke(query)
            if (mentions(text, name) == 0) emptyList() else listOf(WebFigure(name, if (german) "Websuche" else "Web search", "", text.take(300), text = text))
        }
        // Treffer, die die Figur nennen, zuerst: je mehr Teile des Namens im Titel, dann im Text, sonst in der Reihenfolge der Quellen
        return WebFigures(hits.sortedByDescending { h -> mentions(h.title, name) * 3 + mentions(h.intro, name) }, notes)
    }

    /** Der Text eines Treffers für die Analyse, höchstens etwa [budget] Zeichen; bei Wikipedia die Abschnitte über die Figur. */
    fun load(hit: WebFigure, name: String, budget: Int): String {
        if (hit.wiki.isEmpty()) return hit.text.take(budget)
        val page = parseExtract(get(wikiPageUrl(hit.wiki, hit.title)))
        return if (mentions(hit.title, name) > 0) articleText(page, budget)
        else FigureText.passages(page, words(name), budget).joinToString("\n…\n") // Artikel über das Werk: nur die Stellen mit der Figur
    }

    companion object {
        const val ANILIST = "https://graphql.anilist.co"
        private const val QUERY =
            "query(\$s:String){Page(perPage:5){characters(search:\$s){name{full native} gender age description(asHtml:false) image{large} siteUrl media(perPage:3){nodes{title{romaji english}}}}}}"

        internal fun words(name: String): List<String> = name.split(Regex("\\s+")).filter { it.length >= 3 }.ifEmpty { listOf(name) }

        private fun mentions(text: String, name: String): Int = words(name).count { text.contains(it, ignoreCase = true) }

        internal fun aniListRequest(name: String): String = buildJsonObject {
            put("query", QUERY)
            putJsonObject("variables") { put("s", name) }
        }.toString()

        private fun JsonElement?.obj() = this as? JsonObject
        private fun JsonElement?.arr() = (this as? JsonArray).orEmpty()
        private fun JsonObject?.str(key: String) = (this?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

        private fun root(body: String): JsonObject =
            runCatching { AppJson.parseToJsonElement(body) as JsonObject }.getOrNull() ?: throw ToolError("keine gültige Antwort")

        /** AniList schreibt Markdown mit eigenen Zeichen: Links, __fett__ und ~!Spoiler!~ werden zu Text. */
        internal fun cleanAniList(text: String): String = text.replace(Regex("\\[([^\\]]*)\\]\\([^)]*\\)"), "$1").replace(Regex("__|\\*\\*|~!|!~|<br>|</?[a-z]+>"), "")
            .replace(Regex("[ \\t]+"), " ").trim()

        /** Figuren aus der Antwort von AniList; bei angegebenem Werk stehen die aus diesem Werk zuerst. */
        fun parseAniList(body: String, work: String): List<WebFigure> {
            val list = root(body)["data"].obj()?.get("Page").obj()?.get("characters").arr()
            return list.mapNotNull { item ->
                val c = item.obj() ?: return@mapNotNull null
                val name = c["name"].obj().str("full").ifBlank { return@mapNotNull null }
                val works = c["media"].obj()?.get("nodes").arr().map { n -> n.obj()?.get("title").obj().let { t -> t.str("english").ifBlank { t.str("romaji") } } }.filter { it.isNotBlank() }
                val head = listOf(c.str("gender").takeIf { it.isNotBlank() }?.let { "Gender: $it" }, c.str("age").takeIf { it.isNotBlank() }?.let { "Age: $it" }, works.takeIf { it.isNotEmpty() }?.let { "Works: " + it.joinToString(", ") })
                    .filterNotNull().joinToString("\n")
                val text = (head + "\n" + cleanAniList(c.str("description"))).trim()
                val image = c["image"].obj().str("large").takeIf { it.startsWith("https://") && "default" !in it }.orEmpty()
                WebFigure(name, "AniList" + if (works.isEmpty()) "" else " · ${works.first()}", c.str("siteUrl"), cleanAniList(c.str("description")).ifBlank { works.joinToString(", ") }.take(300), image, text) to works
            }.sortedByDescending { (_, works) -> work.isNotBlank() && works.any { it.contains(work, ignoreCase = true) || work.contains(it, ignoreCase = true) } }.map { it.first }
        }

        private fun wiki(lang: String, vararg params: Pair<String, String>): String = "https://$lang.wikipedia.org/w/api.php?action=query&format=json&formatversion=2&" +
            params.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }

        internal fun wikiSearchUrl(lang: String, query: String): String = wiki(
            lang, "generator" to "search", "gsrsearch" to query, "gsrlimit" to "4", "prop" to "extracts|pageimages|info", "exintro" to "1", "explaintext" to "1", "exlimit" to "4",
            "piprop" to "thumbnail", "pithumbsize" to "600", "pilicense" to "any", "inprop" to "url",
        )

        internal fun wikiPageUrl(lang: String, title: String): String = wiki(lang, "prop" to "extracts", "explaintext" to "1", "redirects" to "1", "titles" to title)

        fun parseWikipedia(body: String, lang: String): List<WebFigure> = root(body)["query"].obj()?.get("pages").arr().mapNotNull { it.obj() }
            .sortedBy { (it["index"] as? JsonPrimitive)?.intOrNull ?: 99 }.mapNotNull { p ->
                val title = p.str("title").ifBlank { return@mapNotNull null }
                // Logos und Schriftzüge taugen nicht als Bild der Figur
                val image = p["thumbnail"].obj().str("source").takeIf { it.startsWith("https://") && !Regex("(?i)logo|\\.svg").containsMatchIn(it) }.orEmpty()
                WebFigure(title, "Wikipedia ($lang)", p.str("fullurl"), p.str("extract").replace(Regex("\\s+"), " ").trim().take(300), image, wiki = lang)
            }

        internal fun parseExtract(body: String): String =
            root(body)["query"].obj()?.get("pages").arr().firstOrNull().obj().str("extract").ifBlank { throw ToolError("Der Artikel ist leer.") }

        private val HEADING = Regex("(?m)^(={2,5})\\s*(.+?)\\s*\\1\\s*$")
        private val GOOD = Regex("(?i)personality|persönlichkeit|charakter|character|profile|appearance|aussehen|eigenschaft|traits|abilities|fähigkeit|skills|relationship|beziehung")
        private val STORY = Regex("(?i)biograph|biografi|background|hintergrund|figur|role|rolle|story|handlung|history|leben|plot|series|novel|book|film")
        private val BAD = Regex("(?i)reception|rezeption|creation|entstehung|concept|development|casting|adaptation|adaption|merchandis|see also|siehe auch|references|einzelnachweis|" +
            "literatur|weblinks|external|notes|further|awards|auszeichnung|impact|influence|legacy|bibliograph|other media|portrayal|darstell|synchron|cultural")

        /** Der Artikel über die Figur selbst: Einleitung, dann Abschnitte über Wesen und Aussehen, dann ihre Geschichte. Entstehung, Kritik und Quellen fehlen. */
        internal fun articleText(page: String, budget: Int): String {
            val marks = HEADING.findAll(page).toList()
            val intro = (if (marks.isEmpty()) page else page.substring(0, marks.first().range.first)).trim()
            data class Section(val title: String, val text: String, val rank: Int, val at: Int)
            val path = arrayOfNulls<String>(6)
            val sections = marks.mapIndexedNotNull { i, m ->
                val level = m.groupValues[1].length
                path[level] = m.groupValues[2]
                for (l in level + 1..5) path[l] = null
                val all = path.filterNotNull().joinToString(" / ")
                val text = page.substring(m.range.last + 1, if (i + 1 < marks.size) marks[i + 1].range.first else page.length).trim()
                val rank = when { BAD.containsMatchIn(all) && !GOOD.containsMatchIn(m.groupValues[2]) -> return@mapIndexedNotNull null; GOOD.containsMatchIn(all) -> 0; STORY.containsMatchIn(all) -> 1; else -> 2 }
                if (text.length < 40) null else Section(m.groupValues[2], text, rank, i)
            }
            val chosen = mutableListOf<Section>()
            var left = budget - intro.length.coerceAtMost(budget)
            for (s in sections.sortedWith(compareBy({ it.rank }, { it.at }))) {
                if (left < 200) break
                val cut = StoryPrompts.shorten(s.text, left)
                chosen += s.copy(text = cut)
                left -= cut.length + s.title.length + 4
            }
            return (listOf(intro.take(budget)) + chosen.sortedBy { it.at }.map { "${it.title}:\n${it.text}" }).joinToString("\n\n")
        }

        private const val AGENT = "ai-chat-mcp/1.0 (Android app)"
        private const val MAX_IMAGE = 8 * 1024 * 1024L

        /** Die Netzverbindung der App (kurze Wartezeiten, neutraler Programmname ohne Angaben zum Nutzer). */
        fun online(http: OkHttpClient = OkHttpClient(), webSearch: ((String) -> String)? = null): FigureWeb {
            val client = http.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
            fun run(request: Request): String = client.newCall(request).execute().use { r ->
                if (!r.isSuccessful) throw ToolError("HTTP ${r.code}")
                r.body?.string().orEmpty()
            }
            return FigureWeb(
                { url -> run(Request.Builder().url(url).header("User-Agent", AGENT).build()) },
                { url, json -> run(Request.Builder().url(url).header("User-Agent", AGENT).header("Accept", "application/json").post(json.toRequestBody("application/json".toMediaType())).build()) },
                webSearch,
            )
        }

        /** Lädt ein Bild (nur https, höchstens 8 MB, muss wirklich ein Bild sein); null, wenn es nicht klappt. */
        fun image(url: String, http: OkHttpClient = OkHttpClient()): ByteArray? = if (!url.startsWith("https://")) null else runCatching {
            http.newBuilder().callTimeout(20, TimeUnit.SECONDS).build().newCall(Request.Builder().url(url).header("User-Agent", AGENT).build()).execute().use { r ->
                val body = r.body
                if (!r.isSuccessful || body == null || body.contentLength() > MAX_IMAGE) null
                else body.source().let { s -> s.request(MAX_IMAGE + 1); if (s.buffer.size > MAX_IMAGE) null else s.readByteArray() }
                    ?.takeIf { app.aichatmcp.core.translate.sniffMime(it)?.startsWith("image/") == true }
            }
        }.getOrNull()
    }
}
