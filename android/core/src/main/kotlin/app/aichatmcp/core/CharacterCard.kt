package app.aichatmcp.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream

/** Datei ist keine lesbare Charakterkarte (Text für den Nutzer). */
class CardException(message: String) : Exception(message)

/** Gelesene Karte: Felder wie in V2 "data" und das PNG (null bei JSON-Karten). */
class CardRead(val data: JsonObject, val png: ByteArray?)

/**
 * Charakterkarten von SillyTavern, Chub, aicharactercards.com, RisuRealm usw. lesen und schreiben (Gegenstück: chat_app/character_card.py).
 *
 * Eine Karte ist meist ein PNG: das Bild der Figur plus ein Textblock "chara" (Version 2) und/oder "ccv3" (Version 3), darin JSON in Base64.
 * Ohne Bild gibt es dieselben Daten als JSON-Datei (V1 flach, V2/V3 mit "data", Pygmalion mit "char_name").
 *
 * Abbildung auf den Companion: description, personality, scenario, first_mes (Begrüßung) und mes_example (Beispiele) bekommen eigene Felder;
 * alles andere (Autor, Schlagwörter, eigener System-Prompt, Lorebook, …) bleibt unverändert in [Persona.card] und geht beim Export wieder mit.
 * Den System-Prompt der Karte benutzt die App nicht. Was nur diese App kennt (Regeln, Sprache), steht beim Export unter
 * data.extensions.ai_chat_mcp, damit ein Re-Import es wiederherstellt.
 */
object CharacterCard {
    val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    const val EXTENSION_KEY = "ai_chat_mcp"
    /** Felder, die der Companion selbst hält (alles andere landet in [Persona.card]). */
    val MAPPED = listOf("name", "description", "personality", "scenario", "first_mes", "mes_example")
    const val CHARS_PER_TOKEN = 3.0
    const val SHORTEN = "shorten"
    const val IMPROVE = "improve"

    private val V2_DEFAULTS: JsonObject = buildJsonObject {
        put("creator_notes", ""); put("system_prompt", ""); put("post_history_instructions", "")
        put("alternate_greetings", JsonArray(emptyList())); put("tags", JsonArray(emptyList()))
        put("creator", ""); put("character_version", ""); put("extensions", JsonObject(emptyMap()))
    }

    // --- PNG -------------------------------------------------------------------------------------------

    private class Chunk(val kind: String, val data: ByteArray, val start: Int, val end: Int)

    fun isPng(bytes: ByteArray): Boolean = bytes.size >= 8 && PNG_SIGNATURE.indices.all { bytes[it] == PNG_SIGNATURE[it] }

    private fun chunks(png: ByteArray): List<Chunk> {
        if (!isPng(png)) throw CardException("Keine PNG-Datei.")
        val out = mutableListOf<Chunk>()
        var pos = 8
        while (pos + 8 <= png.size) {
            val length = ((png[pos].toInt() and 0xFF) shl 24) or ((png[pos + 1].toInt() and 0xFF) shl 16) or
                ((png[pos + 2].toInt() and 0xFF) shl 8) or (png[pos + 3].toInt() and 0xFF)
            if (length < 0) break
            val kind = String(png, pos + 4, 4, Charsets.ISO_8859_1)
            val dataEnd = minOf(png.size.toLong(), pos + 8L + length).toInt()
            val end = minOf(png.size.toLong(), pos + 12L + length).toInt()
            out += Chunk(kind, png.copyOfRange(pos + 8, dataEnd), pos, end)
            pos = end
            if (kind == "IEND") break
        }
        return out
    }

    private fun ByteArray.indexOfZero(from: Int = 0): Int = (from until size).firstOrNull { this[it] == 0.toByte() } ?: -1

    private fun inflate(bytes: ByteArray): ByteArray = InflaterInputStream(bytes.inputStream()).use { it.readBytes() }

    /** Textblöcke eines PNG (tEXt, zTXt, iTXt) als {Schlüssel klein: Text}. */
    fun pngTexts(png: ByteArray): Map<String, String> {
        val texts = mutableMapOf<String, String>()
        for (chunk in chunks(png)) {
            val d = chunk.data
            runCatching {
                val zero = d.indexOfZero()
                if (zero < 0) return@runCatching
                val key = String(d, 0, zero, Charsets.ISO_8859_1).lowercase()
                when (chunk.kind) {
                    "tEXt" -> texts[key] = String(d, zero + 1, d.size - zero - 1, Charsets.ISO_8859_1)
                    "zTXt" -> texts[key] = String(inflate(d.copyOfRange(zero + 2, d.size)), Charsets.ISO_8859_1)
                    "iTXt" -> {
                        val compressed = d[zero + 1].toInt() != 0
                        val langEnd = d.indexOfZero(zero + 3)
                        val translatedEnd = d.indexOfZero(langEnd + 1)
                        val value = d.copyOfRange(translatedEnd + 1, d.size)
                        texts[key] = String(if (compressed) inflate(value) else value, Charsets.UTF_8)
                    }
                }
            }
        }
        return texts
    }

    private fun chunk(kind: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val n = data.size
        out.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
        val kindBytes = kind.toByteArray(Charsets.ISO_8859_1)
        out.write(kindBytes)
        out.write(data)
        val crc = CRC32().apply { update(kindBytes); update(data) }.value
        out.write(byteArrayOf((crc ushr 24).toByte(), (crc ushr 16).toByte(), (crc ushr 8).toByte(), crc.toByte()))
        return out.toByteArray()
    }

    private fun textChunk(key: String, json: String): ByteArray =
        chunk("tEXt", (key + "\u0000").toByteArray(Charsets.ISO_8859_1) + Base64.getEncoder().encode(json.toByteArray(Charsets.UTF_8)))

    /** Schreibt die Karte in ein PNG wie SillyTavern: "chara" (V2) und "ccv3" (V3), alte Kartenblöcke werden ersetzt. */
    fun writePng(png: ByteArray, card: JsonObject): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(PNG_SIGNATURE)
        for (c in chunks(png)) {
            if (c.kind == "tEXt") {
                val zero = c.data.indexOfZero()
                val key = if (zero >= 0) String(c.data, 0, zero, Charsets.ISO_8859_1).lowercase() else ""
                if (key == "chara" || key == "ccv3") continue
            }
            if (c.kind == "IEND") {
                val v3 = JsonObject(card + mapOf("spec" to JsonPrimitive("chara_card_v3"), "spec_version" to JsonPrimitive("3.0")))
                out.write(textChunk("chara", CompactJson.encodeToString(JsonObject.serializer(), card)))
                out.write(textChunk("ccv3", CompactJson.encodeToString(JsonObject.serializer(), v3)))
            }
            out.write(png, c.start, c.end - c.start)
        }
        return out.toByteArray()
    }

    private val CompactJson = kotlinx.serialization.json.Json { prettyPrint = false }

    // --- Karte lesen -------------------------------------------------------------------------------------

    private fun decodeBase64Json(text: String): JsonElement = try {
        AppJson.parseToJsonElement(String(Base64.getMimeDecoder().decode(text.trim()), Charsets.UTF_8))
    } catch (e: Exception) {
        throw CardException("Die Kartendaten im Bild sind beschädigt (${e.message}).")
    }

    /**
     * Ist die Datei eine Charakterkarte (PNG, oder JSON mit Feldern von SillyTavern/Pygmalion) und kein Companion dieser App (.char)?
     * Companion-Dateien haben eigene Felder (rules, tools, …) und nie "first_mes"/"spec"/"data"/"char_name".
     */
    fun isCard(bytes: ByteArray, fileName: String = ""): Boolean {
        if (isPng(bytes)) return true
        if (fileName.endsWith(".$COMPANION_EXTENSION")) return false
        val obj = runCatching { AppJson.parseToJsonElement(String(bytes, Charsets.UTF_8).trimStart('\uFEFF')) as? JsonObject }.getOrNull() ?: return false
        return listOf("spec", "char_name", "first_mes", "mes_example").any { it in obj } || obj["data"] is JsonObject
    }

    /** Karte aus PNG- oder JSON-Bytes. */
    fun read(bytes: ByteArray): CardRead {
        if (isPng(bytes)) {
            val texts = pngTexts(bytes)
            val raw = texts["ccv3"] ?: texts["chara"] ?: throw CardException("Das Bild enthält keine Charakterdaten (kein Textblock chara/ccv3).")
            return CardRead(normalize(decodeBase64Json(raw)), bytes)
        }
        val obj = try {
            AppJson.parseToJsonElement(String(bytes, Charsets.UTF_8).trimStart('﻿'))
        } catch (_: Exception) {
            throw CardException("Weder PNG-Karte noch JSON.")
        }
        return CardRead(normalize(obj), null)
    }

    private fun text(value: JsonElement?): String =
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.replace("\r\n", "\n")?.trim() ?: ""

    private fun JsonElement?.isEmptyValue(): Boolean = when (this) {
        null, JsonNull -> true
        is JsonPrimitive -> isString && content.isEmpty()
        is JsonArray -> isEmpty()
        is JsonObject -> isEmpty()
    }

    /** V3, V2 (Felder unter "data"), V1 (flach) und Pygmalion (char_name …) auf die Felder von V2 bringen. */
    fun normalize(element: JsonElement): JsonObject {
        val obj = element as? JsonObject ?: throw CardException("Keine Charakterkarte.")
        val nested = obj["data"] as? JsonObject
        val data: MutableMap<String, JsonElement> = when {
            nested != null && ((obj["spec"] as? JsonPrimitive)?.content.orEmpty().startsWith("chara_card") || "name" in nested) -> {
                val d = nested.toMutableMap()
                for (key in MAPPED) if (text(d[key]).isEmpty() && text(obj[key]).isNotEmpty()) d[key] = obj[key]!!
                d
            }
            "char_name" in obj -> mutableMapOf<String, JsonElement>().apply {
                listOf("name" to "char_name", "description" to "char_persona", "scenario" to "world_scenario", "first_mes" to "char_greeting",
                    "mes_example" to "example_dialogue").forEach { (to, from) -> put(to, obj[from] ?: JsonNull) }
            }
            "name" in obj -> {
                val d = obj.filterKeys { it !in setOf("spec", "spec_version", "create_date", "avatar", "chat") }.toMutableMap()
                if (!obj["creatorcomment"].isEmptyValue() && obj["creator_notes"].isEmptyValue()) d["creator_notes"] = d.remove("creatorcomment")!!
                d
            }
            else -> throw CardException("Keine Charakterkarte (kein Name).")
        }
        for (key in MAPPED) data[key] = JsonPrimitive(text(data[key]))
        if (text(data["name"]).isEmpty()) throw CardException("Die Karte hat keinen Namen.")
        return JsonObject(data)
    }

    /** Companion aus den Kartenfeldern (Werkzeuge aus). Platzhalter ({{char}}, {{user}}) bleiben stehen und werden erst im Prompt ersetzt. */
    fun toPersona(data: JsonObject, avatarData: String = "", language: String = "Deutsch"): Persona {
        var extras = data.filter { (k, v) -> k !in MAPPED && !v.isEmptyValue() }
        val own = (extras["extensions"] as? JsonObject)?.get(EXTENSION_KEY) as? JsonObject ?: JsonObject(emptyMap())
        if (own.isNotEmpty()) { // von dieser App exportiert: Regeln und Sprache zurückholen, der Block selbst gehört nicht in die Karte
            val extensions = (extras["extensions"] as JsonObject).filterKeys { it != EXTENSION_KEY }
            extras = extras.filterKeys { it != "extensions" } + (if (extensions.isNotEmpty()) mapOf("extensions" to JsonObject(extensions)) else emptyMap())
        }
        val rules = (own["rules"] as? JsonArray)?.map { (it as? JsonPrimitive)?.content ?: it.toString() }?.filter { it.isNotBlank() } ?: emptyList()
        val ownLanguage = (own["language"] as? JsonPrimitive)?.content.orEmpty()
        return Persona(
            name = text(data["name"]), description = text(data["description"]), personality = text(data["personality"]),
            scenario = text(data["scenario"]), greeting = text(data["first_mes"]), examples = text(data["mes_example"]), rules = rules,
            language = ownLanguage.ifEmpty { language }, avatarData = avatarData, card = JsonObject(extras), tools = emptyList(),
        )
    }

    /** Karte im Format V2 (wie SillyTavern sie schreibt, mit den alten Feldern zusätzlich oben). */
    fun fromPersona(persona: Persona): JsonObject {
        val data = (V2_DEFAULTS + persona.card).toMutableMap()
        val mapped = mapOf(
            "name" to persona.name, "description" to persona.description, "personality" to persona.personality, "scenario" to persona.scenario,
            "first_mes" to persona.greeting, "mes_example" to persona.examples,
        ).mapValues { JsonPrimitive(it.value) }
        data += mapped
        val extensions = ((data["extensions"] as? JsonObject) ?: JsonObject(emptyMap())).toMutableMap()
        extensions[EXTENSION_KEY] = buildJsonObject {
            put("rules", JsonArray(persona.rules.map { JsonPrimitive(it) }))
            put("language", persona.language)
        }
        data["extensions"] = JsonObject(extensions)
        return JsonObject(
            linkedMapOf<String, JsonElement>("spec" to JsonPrimitive("chara_card_v2"), "spec_version" to JsonPrimitive("2.0"), "data" to JsonObject(data)) +
                mapped,
        )
    }

    // --- Länge und Optimierung ------------------------------------------------------------------------------

    fun chars(p: Persona): Int = listOf(p.description, p.personality, p.scenario, p.examples, p.greeting).sumOf { it.length }

    /** Geschätzte Token, die Beschreibung, Wesen, Ausgangslage, Beispiele und Begrüßung im System-Prompt kosten. */
    fun tokens(p: Persona): Int = (chars(p) / CHARS_PER_TOKEN).toInt()

    /** Mehr als ein Fünftel des Kontexts nur für die Figur: dann bleibt für Regeln, Werkzeuge und Verlauf zu wenig. */
    fun tooLong(p: Persona, contextTokens: Int): Boolean = tokens(p) > contextTokens / 5

    private val WORDS = Regex("[\\s\\p{Z}]+")

    /** Anfrage an das Chat-Modell: die Figur für ein kleines Modell umschreiben (kürzen bzw. verbessern). Antwort in drei Abschnitten. */
    fun optimizeMessages(p: Persona, mode: String = SHORTEN): List<WireMessage> {
        val words = if (mode == SHORTEN) 150 else
            listOf(p.description, p.personality, p.scenario).joinToString(" ").split(WORDS).count { it.isNotEmpty() }.coerceIn(120, 300)
        val goal = if (mode == SHORTEN) "Make it much shorter." else
            "Make it clearer and easier to play for a small model; do not make it longer than needed and do not invent new facts."
        val source = mutableListOf("Name: ${p.name}", "Description: ${p.description}")
        if (p.personality.isNotEmpty()) source += "Personality: ${p.personality}"
        if (p.scenario.isNotEmpty()) source += "Scenario: ${p.scenario}"
        source += "Greeting: ${p.greeting}"
        if (p.examples.isNotEmpty()) source += "Examples:\n${exampleText(p.examples)}"
        val instructions =
            "Rewrite this character for a chat companion that runs on a small local model (about 4B parameters, 8k context). $goal\n" +
                "- Keep: name, appearance, personality, way of speaking, background, relationship to {{user}}, important facts.\n" +
                "- Remove: notes to the reader, out-of-character text, formatting or token instructions, warnings, links, repetitions.\n" +
                "- DESCRIPTION: plain sentences about {{char}} in third person, personality and scenario merged in, at most $words words.\n" +
                "- GREETING: the first message of {{char}} to {{user}}, at most 60 words, in the character's own voice.\n" +
                "- EXAMPLES: at most 2 short exchanges, each line starting with \"{{user}}:\" or \"{{char}}:\" (empty if there were none).\n" +
                "- Write {{char}} and {{user}} exactly like this, never other names for them.\n" +
                "- Language of the result: ${p.language}.\n" +
                "Answer exactly in this form and nothing else:\nDESCRIPTION:\n...\nGREETING:\n...\nEXAMPLES:\n...\n\n" +
                "Character:\n" + source.joinToString("\n")
        return listOf(
            WireMessage("system", "You edit character cards for role-play chat apps. You follow the requested format exactly."),
            WireMessage("user", instructions),
        )
    }

    private val THINK = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)
    private val SECTION = Regex("""^[\s\p{Z}]*\**[\s\p{Z}]*(DESCRIPTION|GREETING|EXAMPLES)[\s\p{Z}]*\**[\s\p{Z}]*:[\s\p{Z}]*\**""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    /**
     * Antwort des Modells -> {"description", "greeting", "examples"}; ohne Abschnittsmarken ist alles die Beschreibung.
     * Fehlt ein Abschnitt, fehlt der Schlüssel (das Feld bleibt dann, wie es war).
     */
    fun parseOptimized(answer: String): Map<String, String> {
        val text = THINK.replace(answer, "").trim()
        val marks = SECTION.findAll(text).toList()
        if (marks.isEmpty()) return if (text.isNotEmpty()) mapOf("description" to text) else emptyMap()
        val result = linkedMapOf<String, String>()
        marks.forEachIndexed { i, mark ->
            val end = if (i + 1 < marks.size) marks[i + 1].range.first else text.length
            result[mark.groupValues[1].lowercase()] = text.substring(mark.range.last + 1, end).trim().trim('`').trim()
        }
        return result.filter { (k, v) -> v.isNotEmpty() || k == "examples" }
    }

    /** Übernimmt das Ergebnis: neue Beschreibung (Wesen und Ausgangslage sind darin aufgegangen), Begrüßung und Beispiele, falls geliefert. */
    fun applyOptimized(p: Persona, result: Map<String, String>): Persona {
        val description = result["description"]
        if (description.isNullOrEmpty()) return p
        return p.copy(
            description = description, personality = "", scenario = "",
            greeting = result["greeting"] ?: p.greeting, examples = result["examples"] ?: p.examples,
        )
    }
}
