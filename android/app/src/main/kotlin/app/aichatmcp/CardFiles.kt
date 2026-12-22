package app.aichatmcp

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File

/**
 * Der Ordner `Documents/AIChatMCP/companions` für exportierte Companions (PNG-Karte, `.aichar`, `…_nochar.png`): sichtbar im Dateimanager und am PC, ohne
 * Dialog und ohne Berechtigung (wie [BookFiles]). Eine eigene Datei mit demselben Namen wird ersetzt.
 */
class CardFiles(private val context: Context) {
    /** Wie der Ordner für den Nutzer heißt. */
    val label: String get() = if (Build.VERSION.SDK_INT >= 29) RELATIVE else fallbackDir().path

    private fun fallbackDir(): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "AIChatMCP/companions").apply { mkdirs() }

    private fun collection(): Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    fun save(name: String, bytes: ByteArray): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < 29) {
            File(fallbackDir(), name).writeBytes(bytes)
            return@runCatching true
        }
        val uri = findOwn(name) ?: context.contentResolver.insert(
            collection(),
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, if (name.endsWith(".png")) "image/png" else "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE)
            },
        ) ?: return@runCatching false
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: return@runCatching false
        true
    }.getOrDefault(false)

    private fun findOwn(name: String): Uri? {
        context.contentResolver.query(
            collection(), arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(name, "$RELATIVE/"), null,
        )?.use { c -> if (c.moveToFirst()) return ContentUris.withAppendedId(collection(), c.getLong(0)) }
        return null
    }

    private companion object {
        const val RELATIVE = "Documents/AIChatMCP/companions"
    }
}
