package app.aichatmcp.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test

/**
 * Figurenanalyse gegen ein echtes Modell und die echten Schnittstellen (nur von Hand; ohne STORY_LIVE_CONFIG, siehe [StoryLiveTest], geschieht nichts).
 * FIGURE_LIVE_BOOK = Textdatei eines Buches (die häufigste Figur wird analysiert) oder FIGURE_LIVE_WEB = "Name|Werk"; FIGURE_LIVE_OUT = Protokoll;
 * FIGURE_LIVE_CHARS = Umfang der Textstellen.
 */
class FigureLiveTest {
    @Test
    fun analyzeAgainstARealModel() {
        val path = System.getenv("STORY_LIVE_CONFIG")?.takeIf { it.isNotBlank() } ?: return
        val bookPath = System.getenv("FIGURE_LIVE_BOOK")?.takeIf { it.isNotBlank() }
        val webQuery = System.getenv("FIGURE_LIVE_WEB")?.takeIf { it.isNotBlank() }
        if (bookPath == null && webQuery == null) return
        val json = AppJson.parseToJsonElement(File(path).readText()).jsonObject
        fun str(k: String) = json[k]?.jsonPrimitive?.content.orEmpty()
        val caPem = str("ca_file").takeIf { it.isNotBlank() }?.let { File(it).readText() }.orEmpty()
        val config = Config(baseUrl = str("base_url"), apiKey = str("api_key"), caPem = caPem, model = str("model"))
        val backend = Providers.client(config.baseUrl, config.apiKey, config.caPem)
        val chars = System.getenv("FIGURE_LIVE_CHARS")?.toIntOrNull() ?: 12_000
        val analyst = FigureAnalyst { StepModel(backend, config, config.model) }
        val out = File(System.getenv("FIGURE_LIVE_OUT") ?: "build/figure-live.md")
        fun log(text: String) { println(text); out.appendText(text + "\n") }
        out.writeText("")
        runBlocking {
            val start = System.currentTimeMillis()
            fun seconds() = (System.currentTimeMillis() - start) / 1000
            val name: String
            val aliases: List<String>
            val work: String
            val passages: List<String>
            if (bookPath != null) {
                val text = File(bookPath).readText()
                val candidates = FigureText.candidates(text)
                log("Kandidaten: $candidates")
                val names = BookCast.parseNames(analyst.ask(BookCast.filterPrompt(candidates, true), 200, 0.2).orEmpty(), candidates)
                log("[${seconds()} s] Namen: $names")
                val hits = FigureText.merge(text, names)
                log("Figuren: " + hits.joinToString { "${it.name} ${it.aliases} (${it.count})" })
                val hit = hits.first()
                name = hit.name; aliases = hit.aliases; work = ""
                passages = FigureText.passages(text, aliases, chars)
            } else {
                name = webQuery!!.substringBefore('|'); work = webQuery.substringAfter('|', ""); aliases = listOf(name)
                val web = FigureWeb.online()
                val found = web.search(name, work, true)
                log("Hinweise: ${found.notes}")
                found.hits.forEach { log("- ${it.source} | ${it.title} | ${it.url} | Bild ${it.image.take(80)} | ${it.intro.take(120)}") }
                val hit = found.hits.first()
                val text = web.load(hit, name, chars)
                log("[${seconds()} s] Text von ${hit.source}: ${text.length} Zeichen; Bild ${FigureWeb.image(hit.image)?.size} Byte")
                passages = text.split("\n\n")
            }
            val batches = FigureText.batches(passages, FigureText.batchChars(System.getenv("FIGURE_LIVE_CONTEXT")?.toIntOrNull() ?: 40_960))
            log("Durchgänge: ${batches.map { it.length }}")
            var raw = ""
            val p = analyst.analyze(name, aliases, work, batches, "Deutsch", fromArticles = bookPath == null, onStep = { a, b -> log(raw + "\n[${seconds()} s] Schritt $a/$b") }, onText = { raw = it })
            log("[${seconds()} s]\n" + p?.toPersona("Deutsch", "Test")?.toJson())
            p?.traits?.forEach { log("* ${it.name} | ${it.evidence}") }
        }
    }
}
