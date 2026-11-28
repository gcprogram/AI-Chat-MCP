package app.aichatmcp.core.translate

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Sicherungsdatei einer Übersetzung: eine ZIP-Datei mit `session.json` (Abschnitte, offene Abschnitte, Sprachen, Glossar)
 * und `images/<Nummer>.<Endung>`. Dasselbe Format liest und schreibt der Desktop-Translator (translator/session.py),
 * damit sich eine Übersetzung auf einem anderen Gerät fortsetzen lässt.
 */
const val SESSION_FORMAT = "ai-translator-session"
const val SESSION_VERSION = 1
const val SESSION_FILE_SUFFIX = ".aitrans.zip"

private const val SESSION_ENTRY = "session.json"
private const val IMAGE_DIR = "images/"
private const val MAX_ENTRY_BYTES = 300L * 1024 * 1024

data class SessionSection(val index: Int, val source: String, val translation: String, val warnings: List<String> = emptyList())

data class SessionFileData(
    val documentName: String = "",
    val langSource: String = "en",
    val langTarget: String = "de",
    val total: Int = 0,
    val glossary: String = "",
    val sections: List<SessionSection> = emptyList(),
    val pending: List<Chunk> = emptyList(),
    val images: Map<Int, ImageAsset> = emptyMap(),
)

fun writeSessionFile(data: SessionFileData, out: OutputStream) {
    val json = buildJsonObject {
        put("format", SESSION_FORMAT)
        put("version", SESSION_VERSION)
        put("documentName", data.documentName)
        put("langSource", data.langSource)
        put("langTarget", data.langTarget)
        put("total", data.total)
        put("glossary", data.glossary)
        put("sections", buildJsonArray {
            data.sections.forEach { s ->
                add(buildJsonObject {
                    put("index", s.index); put("source", s.source); put("translation", s.translation)
                    put("warnings", JsonArray(s.warnings.map { JsonPrimitive(it) }))
                })
            }
        })
        put("pending", buildJsonArray { data.pending.forEach { c -> add(buildJsonObject { put("index", c.index); put("text", c.text) }) } })
    }
    ZipOutputStream(out).use { zip ->
        zip.putNextEntry(ZipEntry(SESSION_ENTRY))
        zip.write(json.toString().toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        for ((id, asset) in data.images) {
            zip.putNextEntry(ZipEntry("$IMAGE_DIR$id.${extensionForMime(asset.mime)}"))
            zip.write(asset.bytes)
            zip.closeEntry()
        }
    }
}

/** Liest eine Sicherungsdatei; bei einer fremden oder beschädigten Datei kommt eine verständliche [IllegalArgumentException]. */
fun readSessionFile(bytes: ByteArray): SessionFileData {
    val entries = linkedMapOf<String, ByteArray>()
    try {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var total = 0L
                while (true) {
                    val n = zip.read(chunk)
                    if (n < 0) break
                    total += n
                    require(total <= MAX_ENTRY_BYTES) { "Die Datei ist zu groß." }
                    buffer.write(chunk, 0, n)
                }
                entries[entry.name] = buffer.toByteArray()
            }
        }
    } catch (e: java.io.IOException) {
        throw IllegalArgumentException("Das ist keine Sicherungsdatei einer Übersetzung.", e)
    }
    val raw = entries[SESSION_ENTRY] ?: throw IllegalArgumentException("Das ist keine Sicherungsdatei einer Übersetzung.")
    val root = try {
        Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject
    } catch (e: Exception) {
        throw IllegalArgumentException("Die Sicherungsdatei ist beschädigt.", e)
    }
    if (root["format"]?.jsonPrimitive?.contentOrNull != SESSION_FORMAT) throw IllegalArgumentException("Das ist keine Sicherungsdatei einer Übersetzung.")
    val version = root["version"]?.jsonPrimitive?.intOrNull ?: 0
    if (version > SESSION_VERSION) throw IllegalArgumentException("Die Sicherungsdatei stammt aus einer neueren Version. Bitte die App aktualisieren.")
    fun JsonObject.text(key: String, default: String = "") = this[key]?.jsonPrimitive?.contentOrNull ?: default
    fun JsonObject.number(key: String) = this[key]?.jsonPrimitive?.intOrNull ?: 0
    try {
        val images = entries.filterKeys { it.startsWith(IMAGE_DIR) }.mapNotNull { (name, content) ->
            val file = name.removePrefix(IMAGE_DIR)
            val id = file.substringBeforeLast('.').toIntOrNull() ?: return@mapNotNull null
            id to ImageAsset(content, mimeForExtension(file.substringAfterLast('.', "")))
        }.toMap()
        return SessionFileData(
            documentName = root.text("documentName"), langSource = root.text("langSource", "en"), langTarget = root.text("langTarget", "de"),
            total = root.number("total"), glossary = root.text("glossary"),
            sections = (root["sections"]?.jsonArray ?: JsonArray(emptyList())).map { it.jsonObject }.map { s ->
                SessionSection(s.number("index"), s.text("source"), s.text("translation"), (s["warnings"]?.jsonArray ?: JsonArray(emptyList())).map { it.jsonPrimitive.content })
            },
            pending = (root["pending"]?.jsonArray ?: JsonArray(emptyList())).map { it.jsonObject }.map { Chunk(it.number("index"), it.text("text")) },
            images = images,
        )
    } catch (e: Exception) {
        throw IllegalArgumentException("Die Sicherungsdatei ist beschädigt.", e)
    }
}
