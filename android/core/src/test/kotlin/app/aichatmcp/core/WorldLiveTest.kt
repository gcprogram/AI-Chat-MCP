package app.aichatmcp.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test

/**
 * Welten gegen ein echtes Modell (nur von Hand; ohne STORY_LIVE_CONFIG, siehe [StoryLiveTest], geschieht nichts). WORLD_LIVE_BOOK = Textdatei eines Buches,
 * WORLD_LIVE_TOPIC = Frage oder Thema, WORLD_LIVE_WHAT = ask, take (Antwort als Regeln und Muster), rules, allrules, pattern, subplot oder story (Komma), WORLD_LIVE_OUT = Protokoll, WORLD_LIVE_CONTEXT = Kontext.
 */
class WorldLiveTest {
    @Test
    fun readABookAgainstARealModel() {
        val path = System.getenv("STORY_LIVE_CONFIG")?.takeIf { it.isNotBlank() } ?: return
        val book = System.getenv("WORLD_LIVE_BOOK")?.takeIf { it.isNotBlank() } ?: return
        val json = AppJson.parseToJsonElement(File(path).readText()).jsonObject
        fun str(k: String) = json[k]?.jsonPrimitive?.content.orEmpty()
        val caPem = str("ca_file").takeIf { it.isNotBlank() }?.let { File(it).readText() }.orEmpty()
        val config = Config(baseUrl = str("base_url"), apiKey = str("api_key"), caPem = caPem, model = str("model"))
        val backend = Providers.client(config.baseUrl, config.apiKey, config.caPem)
        val out = File(System.getenv("WORLD_LIVE_OUT") ?: "build/world-live.md")
        out.writeText("")
        fun log(text: String) { println(text); out.appendText(text + "\n") }
        val context = System.getenv("WORLD_LIVE_CONTEXT")?.toIntOrNull() ?: 16_384
        val topic = System.getenv("WORLD_LIVE_TOPIC") ?: "Begegnung mit einem Geist"
        val index = TextIndex.of(listOf("Buch" to File(book).readText()))
        val start = System.currentTimeMillis()
        fun seconds() = (System.currentTimeMillis() - start) / 1000
        log("${index.passages.size} Stücke; Durchgang ${FigureText.batchChars(context)} Zeichen")
        var raw = "" // die ganze Antwort jeder Anfrage ins Protokoll: nur so sieht man, woran das Lesen scheitert
        fun flush() { if (raw.isNotEmpty()) log("    | " + raw.replace("\n", "\n    | ")); raw = "" }
        val a = WorldAnalyst(index, "Deutsch", FigureText.batchChars(context), { StepModel(backend, config, config.model) },
            onStep = { i, n -> flush(); log("[${seconds()} s] Anfrage $i/$n") }, onText = { raw = it })
        fun show(p: PlotPattern?) {
            log("MUSTER ${p?.name} | ${p?.trigger}")
            p?.steps?.forEachIndexed { i, s -> log("${i + 1}. ${s.text}  <<${s.evidence}>>") }
        }
        runBlocking {
            for (what in (System.getenv("WORLD_LIVE_WHAT") ?: "ask,rules,pattern").split(',')) {
                log("\n=== $what: $topic")
                runCatching { when (what.trim()) {
                    "ask" -> a.ask(topic, 9_000).let { log("Suchwörter: ${it?.words}\n${it?.text}"); it?.quotes?.forEach { q -> log("  <<$q>>") } }
                    "take" -> a.ask(topic, 9_000)?.let { answer ->
                        flush(); log("[${seconds()} s] Als Regeln")
                        runCatching { a.rulesFrom(answer)?.forEach { log("- ${it.text}  <<${it.evidence}>>") } }.onFailure { log("FEHLER: ${it.message}") }
                        flush(); log("[${seconds()} s] Als Muster")
                        show(a.patternFrom(answer))
                    }
                    "rules", "allrules" -> a.rules(if (what == "rules") topic else "", 20_000)?.forEach { log("- ${it.text}  <<${it.evidence}>>") }
                    "pattern" -> show(a.pattern(topic, 3))
                    "subplot" -> show(a.pattern(topic, 1))
                    "story" -> {
                        val (rules, patterns) = WorldPresets.horror(true)
                        val members = listOf(StoryMember("anna", "Anna", "Mutige Restauratorin, trocken im Ton, glaubt nicht an Geister."), StoryMember("ben", "Ben", "Ängstlicher Archivar, redet viel, wenn er nervös ist."))
                        var s = Story("s", "Spuk", setup = StorySetup("Anna und Ben verbringen die Nacht in einer alten Bibliothek, um Bücher zu retten.", rounds = 3,
                            world = WorldLogic.fix(WorldUse("Horror", rules, WorldLogic.spread(patterns, 3)), 3)), members = members)
                        val engine = StoryEngine({ backend }, { config }, { config.model })
                        while (!s.finished && s.entries.size < 16) {
                            val n = s.entries.size
                            s = engine.step(s, context) ?: break
                            s.entries.drop(n).forEach { log("[Szene ${s.transitions + 1}] ${s.label(it)}: ${it.text}") }
                        }
                    }
                } }.onFailure { flush(); log("FEHLER: ${it.message}") }
                flush()
                log("[${seconds()} s]")
            }
        }
    }
}
