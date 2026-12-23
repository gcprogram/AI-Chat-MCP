package app.aichatmcp

import android.content.Context
import android.net.Uri
import app.aichatmcp.core.BookFile
import app.aichatmcp.core.ProjectFile
import app.aichatmcp.core.ProjectFileException
import app.aichatmcp.core.StoryFile
import app.aichatmcp.ui.tNow
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Projektdateien (Buch, gemeinsame Geschichte) über den Dateidialog schreiben und lesen; nicht im UI-Thread aufrufen. */
object ProjectIo {
    private const val MAX_BYTES = 20 * 1024 * 1024

    private fun cannotOpen() = IOException(tNow("The file cannot be opened.", "Die Datei lässt sich nicht öffnen."))

    fun <T : Any> write(context: Context, uri: Uri, file: ProjectFile<T>, project: T) {
        // "wt": ohne Kürzen bliebe beim Überschreiben einer längeren Datei deren Ende stehen, und die Sicherung wäre unlesbar
        (context.contentResolver.openOutputStream(uri, "wt") ?: throw cannotOpen()).use { it.write(file.encode(project).toByteArray(Charsets.UTF_8)) }
    }

    fun <T : Any> read(context: Context, uri: Uri, file: ProjectFile<T>): T {
        val out = ByteArrayOutputStream()
        (context.contentResolver.openInputStream(uri) ?: throw cannotOpen()).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_BYTES) throw ProjectFileException(newer = false) // wer versehentlich ein Video wählt, soll eine Meldung bekommen und keinen Absturz
            }
        }
        return file.decode(out.toString("UTF-8"))
    }

    fun loadError(e: Throwable, wanted: ProjectFile<*>): String = when {
        e !is ProjectFileException -> tNow("Loading failed: ${e.message}", "Laden fehlgeschlagen: ${e.message}")
        e.newer -> tNow("This file was saved by a newer version of the app. Please update the app.", "Diese Datei wurde mit einer neueren Version der App gesichert. Bitte die App aktualisieren.")
        wanted == StoryFile && e.format == BookFile.format -> tNow("This is a book project. Load it under Write.", "Das ist ein Buchprojekt. Lade es unter „Schreiben“.")
        wanted == BookFile && e.format == StoryFile.format -> tNow("This is a shared story. Load it under Write → Shared story.", "Das ist eine gemeinsame Geschichte. Lade sie unter „Schreiben“ → „Gemeinsame Geschichte“.")
        wanted == StoryFile -> tNow("This is not a saved story (*.${wanted.extension}).", "Das ist keine gesicherte Geschichte (*.${wanted.extension}).")
        else -> tNow("This is not a saved book project (*.${wanted.extension}).", "Das ist kein gesichertes Buchprojekt (*.${wanted.extension}).")
    }
}
