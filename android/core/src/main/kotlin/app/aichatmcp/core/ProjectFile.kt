package app.aichatmcp.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable

/** [newer]: Die Datei stammt aus einer neueren App; sonst ist es keine passende Projektdatei. [format]: was sie laut Kopf enthält (leer = unbekannt). */
class ProjectFileException(val newer: Boolean, val format: String = "") : Exception(if (newer) "newer version" else "not a matching project file")

/**
 * Ein ganzes Projekt als eine Datei (Sicherung, Umzug auf ein anderes Gerät), zum Weiterschreiben: Kopf mit [format] und [version], dahinter der Inhalt.
 * Formatänderung = [version] erhöhen.
 */
open class ProjectFile<T : Any>(val format: String, val version: Int, val extension: String, private val serializer: KSerializer<T>) {
    @Serializable
    private data class Envelope<P>(val format: String = "", val version: Int = 0, val project: P? = null)

    /** Nur der Kopf: Eine neuere Fassung muss erkennbar sein, auch wenn ihr Inhalt hier nicht mehr lesbar ist. */
    @Serializable
    private data class Head(val format: String = "", val version: Int = 0)

    fun encode(p: T): String = AppJson.encodeToString(Envelope.serializer(serializer), Envelope(format, version, p))

    fun decode(text: String): T {
        val json = text.trimStart('\uFEFF')
        val head = runCatching { AppJson.decodeFromString(Head.serializer(), json) }.getOrNull()
        if (head?.format != format) throw ProjectFileException(newer = false, format = head?.format.orEmpty())
        if (head.version > version) throw ProjectFileException(newer = true, format = format)
        return runCatching { AppJson.decodeFromString(Envelope.serializer(serializer), json).project }.getOrNull() ?: throw ProjectFileException(newer = false, format = format)
    }
}

/** Ein Buchprojekt: Handlung, Figuren, Plan, Welt und Kapitel. */
object BookFile : ProjectFile<BookProject>("aichatmcp-book", 1, "aibook.json", BookProject.serializer())

/** Eine gemeinsame Geschichte: Figuren mit ihren Blättern, Einstellungen, Kapitelplan, Welt, alle Beiträge und die Zusammenfassung für das Modell. */
object StoryFile : ProjectFile<Story>("aichatmcp-story", 1, "aistory.json", Story.serializer())
