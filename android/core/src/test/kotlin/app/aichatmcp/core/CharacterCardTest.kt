package app.aichatmcp.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Charakterkarten (SillyTavern & Co.): gespiegelt aus tests/test_character_card.py. */
class CharacterCardTest {
    private val v2Text = """
        {"spec": "chara_card_v2", "spec_version": "2.0",
         "data": {"name": "Seraphina", "description": "{{char}} is a forest guardian who protects {{user}}.\r\n",
                  "personality": "kind, protective", "scenario": "{{user}} wakes up in her glade.",
                  "first_mes": "*Seraphina smiles.* You're awake, {{user}}!",
                  "mes_example": "<START>\n{{user}}: Who are you?\n{{char}}: I am Seraphina.\n<START>\n<USER>: Thanks.\n<BOT>: Always.",
                  "creator_notes": "Best with long replies.", "system_prompt": "You are {{char}}.", "tags": ["fantasy", "sfw"],
                  "creator": "someone", "character_version": "1.2", "alternate_greetings": ["Hello again."],
                  "extensions": {"talkativeness": "0.5", "depth_prompt": {"prompt": "x", "depth": 4}},
                  "character_book": {"entries": [{"keys": ["glade"], "content": "A quiet place."}]}}}
    """.trimIndent()
    private val v2 = AppJson.parseToJsonElement(v2Text).jsonObject

    /** Ein PNG wie von SillyTavern: Bild von ImageIO, tEXt-Blöcke von Hand (nicht vom eigenen Code) vor IEND eingefügt. */
    private fun pngWith(texts: Map<String, String>, width: Int = 40, height: Int = 60): ByteArray {
        val image = java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val plain = ByteArrayOutputStream().also { javax.imageio.ImageIO.write(image, "png", it) }.toByteArray()
        val iend = plain.size - 12
        val out = ByteArrayOutputStream()
        out.write(plain, 0, iend)
        for ((key, json) in texts) {
            val data = (key + "\u0000").toByteArray(Charsets.ISO_8859_1) + Base64.getEncoder().encode(json.toByteArray())
            val kind = "tEXt".toByteArray()
            val n = data.size
            out.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
            out.write(kind); out.write(data)
            val crc = CRC32().apply { update(kind); update(data) }.value
            out.write(byteArrayOf((crc ushr 24).toByte(), (crc ushr 16).toByte(), (crc ushr 8).toByte(), crc.toByte()))
        }
        out.write(plain, iend, 12)
        return out.toByteArray()
    }

    private fun str(o: JsonObject, key: String) = o[key]!!.jsonPrimitive.content

    @Test
    fun pngV2AndV3TakesPrecedence() {
        val read = CharacterCard.read(pngWith(mapOf("chara" to v2Text)))
        assertEquals("Seraphina", str(read.data, "name"))
        assertEquals("{{char}} is a forest guardian who protects {{user}}.", str(read.data, "description"))
        assertNotNull(read.png)
        val v3 = v2Text.replace("chara_card_v2", "chara_card_v3").replace("\"name\": \"Seraphina\"", "\"name\": \"Seraphina V3\"")
        assertEquals("Seraphina V3", str(CharacterCard.read(pngWith(mapOf("chara" to v2Text, "ccv3" to v3))).data, "name"))
    }

    @Test
    fun jsonVariants() {
        assertEquals("Seraphina", str(CharacterCard.read(v2Text.toByteArray()).data, "name"))
        val v1 = CharacterCard.read("""{"name": "Bob", "description": "A pirate.", "first_mes": "Ahoy!", "creatorcomment": "old"}""".toByteArray()).data
        assertEquals(listOf("Bob", "A pirate.", "Ahoy!", "old"), listOf("name", "description", "first_mes", "creator_notes").map { str(v1, it) })
        val pyg = CharacterCard.read(
            """{"char_name": "Ann", "char_persona": "Nice.", "char_greeting": "Hi", "world_scenario": "Cafe", "example_dialogue": "You: hi"}""".toByteArray(),
        ).data
        assertEquals(listOf("Ann", "Nice.", "Hi", "Cafe", "You: hi"), listOf("name", "description", "first_mes", "scenario", "mes_example").map { str(pyg, it) })
        val top = CharacterCard.normalize(AppJson.parseToJsonElement("""{"spec": "chara_card_v2", "name": "x", "description": "Top", "data": {"name": "x"}}"""))
        assertEquals("Top", str(top, "description"))
    }

    @Test
    fun tellsCardsFromCompanionFiles() {
        assertTrue(CharacterCard.isCard(pngWith(emptyMap()), "x.png"))
        assertTrue(CharacterCard.isCard(v2Text.toByteArray(), "seraphina.json"))
        assertTrue(CharacterCard.isCard("""{"name": "Bob", "first_mes": "Ahoy!"}""".toByteArray(), "bob.json"))
        assertFalse(CharacterCard.isCard(Persona(name = "Mia").toJson().toByteArray(), "mia.json"))
        assertFalse(CharacterCard.isCard(v2Text.toByteArray(), "mia.char")) // .char ist immer ein Companion
        assertFalse(CharacterCard.isCard("kaputt".toByteArray(), "x.json"))
    }

    @Test
    fun badFiles() {
        for (bad in listOf("not a card".toByteArray(), pngWith(emptyMap()), """{"foo": 1}""".toByteArray(), """{"name": ""}""".toByteArray())) {
            assertFailsWith<CardException> { CharacterCard.read(bad) }
        }
    }

    @Test
    fun cardToPersonaKeepsPlaceholdersAndExtras() {
        val persona = CharacterCard.toPersona(CharacterCard.normalize(v2), avatarData = "AAAA", language = "Deutsch")
        assertEquals(listOf("Seraphina", "kind, protective", "Deutsch", "AAAA"), listOf(persona.name, persona.personality, persona.language, persona.avatarData))
        assertEquals(emptyList(), persona.tools) // Werkzeuge bleiben für importierte Figuren aus
        assertTrue("{{user}}" in persona.greeting)
        assertEquals(
            setOf("creator_notes", "system_prompt", "tags", "creator", "character_version", "alternate_greetings", "extensions", "character_book"),
            persona.card.keys,
        )
    }

    @Test
    fun promptFillsPlaceholdersAndListsExamples() {
        val persona = CharacterCard.toPersona(CharacterCard.normalize(v2))
        val prompt = persona.systemPrompt("Tom")
        assertTrue(
            prompt.startsWith(
                "Du bist Seraphina. Seraphina is a forest guardian who protects Tom.\n" +
                    "Dein Wesen: kind, protective\nAusgangslage: Tom wakes up in her glade.\n\n" +
                    "Beispiele für deinen Ton (nicht wörtlich wiederholen):\n" +
                    "Tom: Who are you?\nSeraphina: I am Seraphina.\nTom: Thanks.\nSeraphina: Always.\n\nRollenregeln:",
            ),
            prompt,
        )
        assertTrue("\"*Seraphina smiles.* You're awake, Tom!\"" in prompt)
        assertFalse("{{" in prompt)
        assertFalse("You are {{char}}" in prompt)
        assertEquals("Mia mag Tom.", fillPlaceholders("{{Char}} mag {{ user }}.", "Mia", "Tom"))
        assertTrue(Persona(name = "Mia", description = "Du bist nett.").systemPrompt("Tom").startsWith("Du bist Mia. Du bist nett.\n\nRollenregeln:"))
    }

    @Test
    fun introNotDoubledWhenDescriptionNamesTheCharacter() {
        val nyx = Persona(name = "Nyx", description = "Du bist {{char}}, eine Eule.", greeting = "Hallo {{user}}!").systemPrompt("Tom")
        assertTrue(nyx.startsWith("Du bist Nyx, eine Eule.\n"))
        assertTrue("deiner Begrüßung begonnen: \"Hallo Tom!\"" in nyx)
        assertTrue(Persona(name = "Mia", description = "I am {{char}}, a cat.").systemPrompt("Tom").startsWith("I am Mia, a cat.\n"))
        assertTrue(Persona(name = "Mia", description = "Ich bin Miami-Fan.").systemPrompt("Tom").startsWith("Du bist Mia. Ich bin Miami-Fan.\n"))
        assertTrue(Persona(name = "Mia", description = "I am a cat.").systemPrompt("Tom").startsWith("Du bist Mia. I am a cat.\n"))
    }

    @Test
    fun pngExportRoundTrip() {
        val persona = CharacterCard.toPersona(CharacterCard.normalize(v2), language = "English").copy(rules = listOf("Never break character."))
        val source = pngWith(mapOf("chara" to """{"spec": "chara_card_v2", "data": {"name": "Old"}}"""))
        val exported = CharacterCard.writePng(source, CharacterCard.fromPersona(persona))
        val texts = CharacterCard.pngTexts(exported)
        assertEquals(setOf("chara", "ccv3"), texts.keys)
        val card = AppJson.parseToJsonElement(String(Base64.getDecoder().decode(texts["chara"]))).jsonObject
        val data = card["data"]!!.jsonObject
        assertEquals(listOf("chara_card_v2", "Seraphina", "Seraphina"), listOf(str(card, "spec"), str(data, "name"), str(card, "name")))
        assertEquals("chara_card_v3", str(AppJson.parseToJsonElement(String(Base64.getDecoder().decode(texts["ccv3"]))).jsonObject, "spec"))
        val own = data["extensions"]!!.jsonObject[CharacterCard.EXTENSION_KEY]!!.jsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive("Never break character."))), own["rules"])
        assertEquals("English", str(own, "language"))
        val image = javax.imageio.ImageIO.read(exported.inputStream())
        assertEquals(40 to 60, image.width to image.height) // noch ein gültiges PNG
        val back = CharacterCard.toPersona(CharacterCard.read(exported).data)
        assertEquals(
            listOf(persona.name, persona.description, persona.personality, persona.scenario, persona.greeting, persona.examples, persona.language),
            listOf(back.name, back.description, back.personality, back.scenario, back.greeting, back.examples, back.language),
        )
        assertEquals(persona.rules, back.rules)
        assertEquals(persona.card, back.card) // eigener Erweiterungsblock wird beim Import wieder entfernt
    }

    @Test
    fun personaFileRoundTripAndCompactFiles() {
        val dir = kotlin.io.path.createTempDirectory("cards").toFile()
        try {
            val store = PersonaStore(dir)
            val persona = CharacterCard.toPersona(CharacterCard.normalize(v2)).copy(id = "seraphina")
            store.save(persona)
            val loaded = store.load("seraphina")
            assertEquals(persona.examples to persona.card, loaded.examples to loaded.card)
            store.save(Persona(name = "Mia", id = "mia"))
            val text = java.io.File(dir, "mia.char").readText()
            for (key in listOf("personality", "scenario", "examples", "card")) assertFalse("\"$key\"" in text, key)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tokensAndTooLong() {
        val persona = Persona(name = "X", description = "a".repeat(3000), greeting = "b".repeat(300))
        assertEquals(1100, CharacterCard.tokens(persona))
        assertFalse(CharacterCard.tooLong(persona, 8192))
        assertTrue(CharacterCard.tooLong(Persona(name = "X", description = "a".repeat(6000)), 8192))
    }

    @Test
    fun promptAndParse() {
        val persona = CharacterCard.toPersona(CharacterCard.normalize(v2))
        val messages = CharacterCard.optimizeMessages(persona, CharacterCard.SHORTEN)
        assertEquals(listOf("system", "user"), messages.map { it.role })
        val user = messages[1].content
        for (part in listOf("at most 150 words", "Language of the result: Deutsch", "Personality: kind, protective", "about {{char}} in third person")) {
            assertTrue(part in user, part)
        }
        assertTrue("at most 120 words" in CharacterCard.optimizeMessages(persona, CharacterCard.IMPROVE)[1].content)
        val answer = "<think>hm</think>**DESCRIPTION:** {{char}} hütet den Wald.\nGREETING:\nDu bist wach, {{user}}!\nEXAMPLES:\n"
        assertEquals(mapOf("description" to "{{char}} hütet den Wald.", "greeting" to "Du bist wach, {{user}}!", "examples" to ""), CharacterCard.parseOptimized(answer))
        assertEquals(mapOf("description" to "Nur Text."), CharacterCard.parseOptimized("Nur Text."))
        assertEquals(emptyMap(), CharacterCard.parseOptimized("  "))
        val changed = CharacterCard.applyOptimized(persona, CharacterCard.parseOptimized(answer))
        assertEquals(
            listOf("{{char}} hütet den Wald.", "", "", "Du bist wach, {{user}}!", ""),
            listOf(changed.description, changed.personality, changed.scenario, changed.greeting, changed.examples),
        )
        val kept = CharacterCard.applyOptimized(persona, mapOf("description" to "Neu."))
        assertEquals(persona.greeting to persona.examples, kept.greeting to kept.examples)
        assertSame(persona, CharacterCard.applyOptimized(persona, emptyMap()))
    }

    private val full = Persona(
        name = "Nyx", description = "Eine Hackerin.", personality = "wach", scenario = "Nacht", greeting = "Hi {{user}}", examples = "{{user}}: a", language = "Deutsch",
        rules = listOf("Kurz bleiben."), voice = "piper:kerstin", voiceMale = "piper:m", voiceFemale = "piper:f", gender = "female", tools = listOf("time", "use"), approvedTools = listOf("time"),
        toolChoices = mapOf("use" to listOf("P1", "off")), toolMode = TOOL_MODE_NATIVE, dailyUpdate = true, nudgeHours = 48, avatarData = "QUJD",
        card = JsonObject(mapOf("creator" to JsonPrimitive("x"), "extensions" to JsonObject(mapOf("depth_prompt" to JsonPrimitive("y"))))),
    )

    @Test
    fun exportKeepsEverythingInPngAndFile() {
        val png = CharacterCard.read(CharacterCard.writePng(pngWith(emptyMap()), CharacterCard.fromPersona(full)))
        val file = CharacterCard.toFile(full)
        assertTrue(CharacterCard.isCard(file.toByteArray(), "Nyx.aichar"))
        for ((data, avatar) in listOf(png.data to "QUJD", CharacterCard.read(file.toByteArray()).data to "")) {
            val restored = CharacterCard.extras(data)!!.applyTo(CharacterCard.toPersona(data, avatarData = avatar))
            assertEquals(full, restored)
        }
        // lesbar: erst die Figur, das Bild als letzter Wert; in der PNG steht es nicht doppelt
        assertTrue(file.indexOf("Eine Hackerin.") < file.indexOf("avatar_data") && file.indexOf("nudge_hours") < file.indexOf("avatar_data"))
        assertFalse("avatar_data" in png.data.toString())
    }

    @Test
    fun exportIsAPlainV2CardForOtherPrograms() {
        val card = CharacterCard.fromPersona(full)
        assertEquals("chara_card_v2", str(card, "spec"))
        val data = card["data"]!!.jsonObject
        for (key in listOf("name", "description", "personality", "scenario", "first_mes", "mes_example")) assertEquals(str(data, key), str(card, key))
        for (key in listOf("creator_notes", "system_prompt", "post_history_instructions", "alternate_greetings", "tags", "creator", "character_version", "extensions")) assertNotNull(data[key], key)
        // App-eigene Felder stehen nur unter extensions, fremde Erweiterungen bleiben daneben erhalten
        assertEquals(setOf("depth_prompt", CharacterCard.EXTENSION_KEY), data["extensions"]!!.jsonObject.keys)
        assertFalse(data.keys.any { it in setOf("tools", "approved_tools", "nudge_hours", "voice") })
    }

    @Test
    fun toolsOfACardNeverApplyByThemselves() {
        val data = CharacterCard.read(CharacterCard.toFile(full).toByteArray()).data
        val p = CharacterCard.toPersona(data)
        assertTrue(p.tools.isEmpty() && p.approvedTools.isEmpty() && p.toolChoices.isEmpty() && !p.dailyUpdate && p.nudgeHours == 0)
        assertEquals("piper:kerstin", p.voice)
        // genehmigt, aber nicht freigeschaltet: fällt weg; Unsinn in den Feldern stört nicht
        val odd = AppJson.parseToJsonElement("""{"name":"X","extensions":{"ai_chat_mcp":{"tools":["a"],"approved_tools":["a","b"],"nudge_hours":"9999999","gender":"robot","tool_mode":7}}}""").jsonObject
        val extras = CharacterCard.extras(odd)!!
        assertEquals(listOf("a"), extras.approvedTools)
        assertEquals(Nudge.MAX_HOURS, extras.nudgeHours)
        assertEquals(TOOL_MODE_MARKER, extras.toolMode)
        assertEquals("", CharacterCard.toPersona(CharacterCard.normalize(odd)).gender)
        assertEquals(null, CharacterCard.extras(CharacterCard.normalize(v2)))
    }
}
