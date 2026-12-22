package app.aichatmcp.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test

/**
 * Lässt eine gemeinsame Geschichte gegen ein echtes Modell laufen (nur von Hand). Ohne die Umgebungsvariable STORY_LIVE_CONFIG wird nichts getan.
 * STORY_LIVE_CONFIG = Pfad zu einer JSON-Datei mit base_url, api_key, model und optional ca_file (PEM-Datei der eigenen CA).
 * Optional: STORY_LIVE_OUT (Protokoll als Markdown), STORY_LIVE_DIRECTIONS=1 (Regieanweisungen), STORY_LIVE_SCENES (Standard 3),
 * STORY_LIVE_PLAN=1 (Kapitelplan vorab, Szenen = Kapitel), STORY_LIVE_PREMISE (eigene Ausgangslage).
 * STORY_LIVE_PROOF = Textdatei (Beiträge durch Leerzeilen getrennt): statt eine Geschichte zu schreiben, werden diese Beiträge Korrektur gelesen.
 * Aufruf: ./gradlew :core:test --tests '*StoryLiveTest*' --rerun
 */
class StoryLiveTest {
    @Test
    fun runStoryAgainstARealModel() {
        val path = System.getenv("STORY_LIVE_CONFIG")?.takeIf { it.isNotBlank() } ?: return
        val json = AppJson.parseToJsonElement(File(path).readText()).jsonObject
        fun str(k: String) = json[k]?.jsonPrimitive?.content.orEmpty()
        val caPem = str("ca_file").takeIf { it.isNotBlank() }?.let { File(it).readText() }.orEmpty()
        val config = Config(baseUrl = str("base_url"), apiKey = str("api_key"), caPem = caPem, model = str("model"))
        val backend = Providers.client(config.baseUrl, config.apiKey, config.caPem)
        val context = ContextProbe.probe(config.baseUrl, config.apiKey, config.model) ?: config.contextTokens
        val directions = System.getenv("STORY_LIVE_DIRECTIONS") == "1"
        val scenes = System.getenv("STORY_LIVE_SCENES")?.toIntOrNull() ?: 3
        val planned = System.getenv("STORY_LIVE_PLAN") == "1"
        val premise = System.getenv("STORY_LIVE_PREMISE")?.takeIf { it.isNotBlank() }

        val members = listOf(
            StoryMember("haruka", "Haruka", "Eine stille Schwertkämpferin aus Kyoto, misstrauisch, spricht knapp, hat ein Versprechen gegenüber ihrem toten Lehrer."),
            StoryMember("ren", "Ren", "Ein redseliger Dieb mit gutem Herzen, flieht vor einer Diebesgilde, der er Geld schuldet.", thoughts = true),
            StoryMember("mia", "Mia", "Eine neugierige Studentin der Volkskunde, sammelt alte Sagen, ängstlich, aber hartnäckig."),
        )
        var s = Story(
            "live", "Die Brücke",
            setup = StorySetup(
                premise ?: ("Nachts an einer alten Steinbrücke über einen Bergfluss. Eine Sage erzählt, dass dort in Neumondnächten ein Tor in die Welt der Geister aufgeht. " +
                    "Mia sucht das Tor, Ren versteckt sich vor seinen Verfolgern, Haruka bewacht die Brücke."),
                directions = directions, rounds = scenes, userName = "Tom", planned = planned,
            ),
            members = members,
        )
        val engine = StoryEngine({ backend }, { config }, { config.model })
        System.getenv("STORY_LIVE_PROOF")?.takeIf { it.isNotBlank() }?.let { file ->
            proofread(engine, s.copy(entries = File(file).readText().split(Regex("\\n\\s*\\n")).filter { it.isNotBlank() }.map { StoryEntry(EntryKind.NARRATION, text = it.trim()) }))
            return
        }
        val log = StringBuilder("# Live-Lauf ${config.model}\n\nKontext: $context Token, Regie: $directions, Szenen: $scenes\n\n")
        runBlocking {
            repeat(80) {
                if (s.finished) return@runBlocking
                val turn = StoryDirector.next(s, engine.budget(context))
                val started = System.currentTimeMillis()
                var raw = ""
                val next = engine.step(s, context) { _, text -> raw = text } ?: return@runBlocking
                val ms = System.currentTimeMillis() - started
                val added = next.entries.drop(s.entries.size).joinToString(" | ") { "${it.kind}/${next.label(it)}: ${it.text}" }
                log.append("- **${turn::class.simpleName}** ${if (turn is StoryTurn.Narrate) turn.phase else ""} (${ms / 1000} s, Prompt ${engine.lastPromptTokens} Token)")
                    .append("\n  - roh: ").append(raw.replace("\n", " ⏎ "))
                    .append("\n  - neu: ").append(added.ifEmpty { "(nichts; nächster: ${next.nextSpeaker})" }).append('\n')
                println(log.lines().takeLast(4).joinToString("\n"))
                s = next
            }
        }
        if (s.plan.isNotEmpty()) log.append("\n---\n\n").append(StoryPlanner.markdown(s))
        log.append("\n---\n\n").append(StoryExport.markdown(s, withNames = true, withDirections = true))
        System.getenv("STORY_LIVE_OUT")?.takeIf { it.isNotBlank() }?.let { File(it).writeText(log.toString()) }
    }

    private fun proofread(engine: StoryEngine, s0: Story) {
        val log = StringBuilder("# Korrektur\n\n")
        var s = s0
        runBlocking {
            for (i in StoryProof.pending(s)) {
                var raw = ""
                val started = System.currentTimeMillis()
                val (next, outcome) = engine.proofread(s, i) { raw = it } ?: return@runBlocking
                log.append("- ${i + 1}: $outcome (${(System.currentTimeMillis() - started) / 1000} s) ")
                    .append(StoryProof.changes(s.entries[i].text, raw).joinToString("; ") { "${it.before} → ${it.after}" }).append('\n')
                s = next
            }
        }
        System.getenv("STORY_LIVE_OUT")?.takeIf { it.isNotBlank() }?.let { File(it).writeText(log.toString()) }
    }
}
