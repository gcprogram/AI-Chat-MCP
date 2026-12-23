package app.aichatmcp.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test

/** Zufalls-Charakter und „Nudge me“ gegen ein echtes Modell (nur von Hand; STORY_LIVE_CONFIG wie bei [StoryLiveTest] und RANDOM_LIVE_OUT = Protokoll, sonst geschieht nichts). */
class RandomLiveTest {
    @Test
    fun inventAndNudge() {
        val path = System.getenv("STORY_LIVE_CONFIG")?.takeIf { it.isNotBlank() } ?: return
        val out = File(System.getenv("RANDOM_LIVE_OUT")?.takeIf { it.isNotBlank() } ?: return)
        val json = AppJson.parseToJsonElement(File(path).readText()).jsonObject
        fun str(k: String) = json[k]?.jsonPrimitive?.content.orEmpty()
        val caPem = str("ca_file").takeIf { it.isNotBlank() }?.let { File(it).readText() }.orEmpty()
        val client = Providers.client(Providers.normalizeUrl(str("base_url")), str("api_key"), caPem)
        val model = client.activeModel() ?: str("model")
        out.writeText("Aktives Modell: ${client.activeModel()}\n")
        fun ask(prompt: List<WireMessage>, max: Int, temperature: Double): String = runBlocking {
            val splitter = ThinkSplitter()
            val text = StringBuilder()
            client.streamChat(model, prompt, temperature, max).collect { e -> if (e is StreamEvent.Content) splitter.feed(e.text).filter { !it.reasoning }.forEach { text.append(it.text) } }
            text.toString()
        }
        // NUDGE_LIVE_COMPANIONS = Dateien (mit | getrennt): nur die Reaktion auf Alleinsein proben, drei Stufen und die Rückkehr des Nutzers
        System.getenv("NUDGE_LIVE_COMPANIONS")?.takeIf { it.isNotBlank() }?.let { files ->
            for (file in files.split('|')) {
                val p = Persona.fromJson(File(file).readText())
                val session = ChatSession(Config(userName = "Tom"), p)
                session.addAssistant(p.fill(p.greeting, "Tom"))
                session.addUser(if (p.isGerman()) "Schön, wieder mit dir zu reden. Du hast mir gestern echt geholfen. Ich habe morgen ein Vorstellungsgespräch und bin nervös." else "Good to talk to you again. You really helped me yesterday. I have a job interview tomorrow and I am nervous.")
                session.addAssistant(ask(session.requestMessages(), 200, 0.8))
                out.appendText("\n=== ${p.name}\nAntwort: ${session.history.last().content}\n")
                for (attempt in 1..3) {
                    val text = Nudge.clean(ask(Nudge.prompt(p, session.history, "Tom", attempt, attempt * 24), Nudge.MAX_TOKENS, 0.9), p, "Tom")
                    out.appendText("Nudge $attempt: $text\n")
                    session.addNudge(text)
                }
                session.addUser(if (p.isGerman()) "Hey, da bin ich wieder. Was gibt's Neues?" else "Hey, I'm back. What's new?")
                out.appendText("Rückkehr: ${ask(session.requestMessages(), 250, 0.8)}\n")
            }
            return
        }
        for (w in listOf(RandomWishes("pensionierte Kommissarin, trinkt zu viel Kaffee", "", "real"), RandomWishes("mutige Diebin, Höhenangst", "", "fantasy"), RandomWishes(gender = "male", world = "real"))) {
            val start = System.currentTimeMillis()
            val dice = RandomCharacter.roll(w)
            val raw = ask(RandomCharacter.messages(w, dice), RandomCharacter.MAX_TOKENS, RandomCharacter.TEMPERATURE)
            val p = RandomCharacter.parse(raw, w, dice)
            out.appendText("\n=== $w\n$dice\n[${(System.currentTimeMillis() - start) / 1000} s, falsche Sprache: ${p?.let { RandomCharacter.wrongLanguage(it, w) }}] ${p?.toJson() ?: "UNBRAUCHBAR:\n$raw"}\n")
            if (p == null) continue
            val history = mutableListOf(Message("user", "Oh, hallo. Ich habe heute den Zug verpasst und sitze jetzt im Regen."), Message("assistant", "Dann rück ein Stück, wir teilen uns das Vordach."), Message("user", "Danke. Ich muss morgen früh zu einem Vorstellungsgespräch."))
            for (attempt in 1..3) {
                val t = System.currentTimeMillis()
                val text = Nudge.clean(ask(Nudge.prompt(p, history, "Tom", attempt, attempt * 24), Nudge.MAX_TOKENS, 0.9), p, "Tom")
                out.appendText("Nudge $attempt [${(System.currentTimeMillis() - t) / 1000.0} s]: $text\n")
                history += Message("assistant", text, NUDGE)
            }
        }
    }
}
