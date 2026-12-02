package app.aichatmcp

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import app.aichatmcp.core.FileNode
import app.aichatmcp.core.FileRoot
import java.io.ByteArrayOutputStream

/**
 * Datei oder Ordner in einem vom Nutzer freigegebenen Ordner (Storage Access Framework) für den eingebauten Server "files".
 * Die App braucht dafür keine Berechtigung "Zugriff auf alle Dateien": Sie sieht nur, was der Nutzer im Systemdialog gewählt hat,
 * und behält den Lesezugriff (`takePersistableUriPermission`, nur Lesen). Ein Ordner = eine Abfrage beim Dokumentanbieter.
 */
class SafFileNode(
    private val resolver: ContentResolver,
    private val tree: Uri,
    private val docId: String,
    override val name: String,
    private val mime: String,
    override val size: Long,
    override val modified: Long,
) : FileNode {
    override val isDirectory: Boolean get() = mime == DocumentsContract.Document.MIME_TYPE_DIR

    override fun children(): List<FileNode> {
        if (!isDirectory) return emptyList()
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        return resolver.query(uri, COLUMNS, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) add(fromCursor(resolver, tree, c))
            }
        }.orEmpty()
    }

    override fun read(maxBytes: Int): ByteArray {
        val input = resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, docId)) ?: return ByteArray(0)
        return input.use {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (out.size() < maxBytes) {
                val n = it.read(buffer, 0, minOf(buffer.size, maxBytes - out.size()))
                if (n < 0) break
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
    }

    companion object {
        private val COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        private fun fromCursor(resolver: ContentResolver, tree: Uri, c: android.database.Cursor) = SafFileNode(
            resolver, tree, c.getString(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(),
            if (c.isNull(3)) 0L else c.getLong(3), if (c.isNull(4)) 0L else c.getLong(4),
        )

        /** Der freigegebene Ordner selbst (null, wenn der Zugriff fehlt oder der Ordner nicht mehr da ist). */
        fun root(context: Context, treeText: String): SafFileNode? = runCatching {
            val tree = Uri.parse(treeText)
            val resolver = context.contentResolver
            if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission }) return null
            val docId = DocumentsContract.getTreeDocumentId(tree)
            resolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, docId), COLUMNS, null, null, null)?.use { c ->
                if (c.moveToFirst()) fromCursor(resolver, tree, c) else null
            }
        }.getOrNull()

        /** Speicherort zur Anzeige ("/Download/Rechnungen" für den internen Speicher, sonst "<Datenträger>/<Pfad>"). */
        fun location(treeText: String): String = runCatching {
            val id = DocumentsContract.getTreeDocumentId(Uri.parse(treeText))
            val volume = id.substringBefore(':')
            val path = id.substringAfter(':', "")
            if (volume == "primary") "/$path" else "$volume/$path"
        }.getOrDefault(treeText)

        /** Alle erreichbaren freigegebenen Ordner als Wurzeln; gleiche Namen bekommen eine Nummer (wie parse_roots in Python). */
        fun roots(context: Context, trees: List<String>): List<FileRoot> {
            val out = mutableListOf<FileRoot>()
            for (tree in trees) {
                val node = root(context, tree) ?: continue
                val base = node.name.ifBlank { "Folder" }.replace('/', '-')
                var name = base
                var n = 2
                while (out.any { it.name.equals(name, ignoreCase = true) }) name = "$base ${n++}"
                out += FileRoot(name, location(tree), node)
            }
            return out
        }
    }
}
