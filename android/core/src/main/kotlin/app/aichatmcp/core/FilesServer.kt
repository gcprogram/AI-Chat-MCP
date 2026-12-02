package app.aichatmcp.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Eingebauter MCP-Server "files" (Port von chat_app/files_mcp.py): Lesen und Suchen in freigegebenen Ordnern. Auf Android sind das Ordner,
 * die der Nutzer im Systemdialog freigegeben hat (Storage Access Framework, app/SafFileNode.kt) - keine Berechtigung "Zugriff auf alle Dateien".
 * Werkzeugnamen, Parameter und Ausgaben sind wortgleich mit Python. Nur lesen: Schreiben/Löschen gibt es bewusst nicht.
 * Pfade heißen "<Wurzel>/<Unterpfad>"; ".." wird abgelehnt, Dateien mit typischen Geheimnissen werden nicht gelesen.
 */

/** Eine Datei oder ein Ordner, gleich ob echtes Dateisystem (Tests, PC) oder Storage Access Framework. */
interface FileNode {
    val name: String
    val isDirectory: Boolean
    val size: Long
    /** Letzte Änderung in Millisekunden seit 1970 (0 = unbekannt). */
    val modified: Long
    fun children(): List<FileNode>
    /** Höchstens [maxBytes] Bytes vom Anfang der Datei. */
    fun read(maxBytes: Int): ByteArray
}

/** Ein freigegebener Wurzelordner; [location] ist nur zur Anzeige (Pfad bzw. Speicherort). */
class FileRoot(val name: String, val location: String, val node: FileNode)

/** [FileNode] über java.io.File (Tests; folgt keinen Verknüpfungen aus dem Ordner hinaus, weil nur über children() gegangen wird). */
class LocalFileNode(val file: File) : FileNode {
    override val name: String get() = file.name
    override val isDirectory: Boolean get() = file.isDirectory
    override val size: Long get() = if (file.isFile) file.length() else 0L
    override val modified: Long get() = file.lastModified()
    override fun children(): List<FileNode> = file.listFiles().orEmpty().map { LocalFileNode(it) }
    override fun read(maxBytes: Int): ByteArray = file.inputStream().use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < maxBytes) {
            val n = input.read(buffer, 0, minOf(buffer.size, maxBytes - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        out.toByteArray()
    }
}

class FilesServer(
    name: String,
    /** Die gerade freigegebenen Ordner (wird bei jedem Aufruf gefragt: der Nutzer kann sie in den Einstellungen ändern). */
    private val roots: () -> List<FileRoot>,
    private val scanLimit: Int = 20_000,
    private val timeLimitMs: Long = 30_000,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : LocalServer(name) {

    override val tools = listOf(
        tool("roots", "Lists the folders the user has shared for file access.", emptyList(), emptyList()),
        tool(
            "list", "Lists the files and subfolders of a shared folder (without folder: the shared folders).",
            listOf(Triple("folder", "string", "Folder path, for example Documents/Invoices")), emptyList(),
        ),
        tool(
            "find",
            "Finds files by name with wildcards (* any characters, ? one character, ** any subfolders) in all subfolders " +
                "and lists path, size and date.",
            listOf(
                Triple("pattern", "string", "File name pattern, for example *.pdf or Invoice_2026-??.docx"),
                Triple("folder", "string", "Folder to search in; default: all shared folders"),
                Triple("limit", "integer", "Maximum number of results, default $DEFAULT_LIMIT, at most $MAX_LIMIT"),
            ),
            listOf("pattern"),
        ),
        tool("info", "Shows type, size and date of a file or folder.", listOf(Triple("path", "string", "Path of the file or folder")), listOf("path")),
        tool(
            "read", "Reads a text file, a part at a time.",
            listOf(
                Triple("path", "string", "Path of the file"),
                Triple("offset", "integer", "Character position to start at, default 0"),
                Triple("max_chars", "integer", "Number of characters, default $DEFAULT_CHARS, at most $MAX_CHARS"),
            ),
            listOf("path"),
        ),
    )

    override val handlers = mapOf<String, (Map<String, Any?>) -> String>(
        "roots" to { _ -> rootsTool() }, "list" to ::listTool, "find" to ::findTool, "info" to ::infoTool, "read" to ::readTool,
    )

    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    private fun formatTime(ms: Long): String = timeFormat.format(Instant.ofEpochMilli(ms).atZone(zone))

    private fun fileLine(shown: String, node: FileNode) = "$shown | ${humanSize(node.size)} | ${formatTime(node.modified)}"

    // --- Pfade -----------------------------------------------------------------------------------------

    private fun current(): List<FileRoot> = roots().also {
        if (it.isEmpty()) throw ToolError("No folders are shared. The user can share folders in the settings.")
    }

    private class Target(val node: FileNode?, val shown: String)

    /** "<Wurzel>/…" oder, bei nur einer Wurzel, relativ zu ihr. Liefert den Knoten (null = gibt es nicht) und den Anzeigepfad. */
    private fun resolve(raw: String): Target {
        val all = current()
        val parts = raw.trim().trim('"', '\'').replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty()) throw ToolError("A path is missing.")
        if (parts.any { it == ".." }) throw denied(all)
        val root = all.firstOrNull { it.name.equals(parts[0], ignoreCase = true) }
        val (base, rest) = when {
            root != null -> root to parts.drop(1)
            all.size == 1 -> all[0] to parts
            else -> throw ToolError("Unknown folder '${parts[0]}'. Paths start with a shared folder: ${all.joinToString(", ") { it.name }}.")
        }
        var node: FileNode? = base.node
        for (part in rest) {
            val dir = node ?: break
            if (!dir.isDirectory) {
                node = null
                break
            }
            val children = entries(dir)
            node = children.firstOrNull { it.name == part } ?: children.firstOrNull { it.name.equals(part, ignoreCase = true) }
        }
        return Target(node, (listOf(base.name) + rest).joinToString("/"))
    }

    private fun denied(all: List<FileRoot>) =
        ToolError("Access denied: only these shared folders can be used: ${all.joinToString(", ") { it.name }}.")

    private fun isProtected(shown: String) = shown.split('/').drop(1).any { isSecretName(it) }

    private fun sorted(nodes: List<FileNode>) = nodes.sortedWith(compareBy<FileNode>({ it.name.lowercase() }, { it.name }))

    private fun entries(node: FileNode): List<FileNode> = try {
        sorted(node.children())
    } catch (e: Exception) {
        emptyList()
    }

    // --- Werkzeuge -------------------------------------------------------------------------------------

    private fun rootsTool(): String = "Shared folders:\n" + current().joinToString("\n") { "- ${it.name} (${it.location})" }

    private fun listTool(arguments: Map<String, Any?>): String {
        val folder = arguments["folder"]?.toString().orEmpty().trim()
        if (folder.isEmpty()) return rootsTool()
        val target = resolve(folder)
        val shown = target.shown
        if (isProtected(shown)) throw ToolError("$shown may contain secrets and is not shown.")
        val node = target.node ?: throw ToolError("$shown does not exist.")
        if (!node.isDirectory) throw ToolError("$shown is a file, not a folder. Use info or read.")
        val all = entries(node)
        val dirs = all.filter { it.isDirectory }
        val files = all.filter { !it.isDirectory }
        var lines = dirs.map { "$shown/${it.name}/" } + files.map { fileLine("$shown/${it.name}", it) }
        val head = "Folder $shown (${dirs.size} folders, ${files.size} files)" + if (lines.isNotEmpty()) ":" else ", empty."
        if (lines.size > LIST_LIMIT) lines = lines.take(LIST_LIMIT) + "... and ${all.size - LIST_LIMIT} more."
        return (listOf(head) + lines).joinToString("\n")
    }

    private fun findTool(arguments: Map<String, Any?>): String {
        val pattern = arguments["pattern"]?.toString().orEmpty().trim()
        if (pattern.isEmpty()) throw ToolError("The search pattern is missing (for example *.pdf).")
        val limit = intArg(arguments, "limit", DEFAULT_LIMIT, 1, MAX_LIMIT)
        val regex = wildcardRegex(pattern)
        val folder = arguments["folder"]?.toString().orEmpty().trim()
        val starts: List<Pair<FileNode, String>>
        val shown: String
        if (folder.isNotEmpty()) {
            val target = resolve(folder)
            shown = target.shown
            if (isProtected(shown)) throw ToolError("$shown may contain secrets and is not searched.")
            val node = target.node ?: throw ToolError("$shown does not exist.")
            if (!node.isDirectory) throw ToolError("$shown is not a folder.")
            starts = listOf(node to shown)
        } else {
            val all = current()
            starts = all.map { it.node to it.name }
            shown = all.joinToString(", ") { it.name }
        }
        val found = mutableListOf<String>()
        var scanned = 0
        var stopped = false
        val deadline = System.currentTimeMillis() + timeLimitMs

        fun walk(node: FileNode, prefix: String): Boolean { // false = genug gefunden
            for (entry in entries(node)) {
                scanned++
                if (scanned > scanLimit || System.currentTimeMillis() > deadline) {
                    stopped = true
                    return false
                }
                val child = "$prefix/${entry.name}"
                if (entry.isDirectory) {
                    val low = entry.name.lowercase()
                    if (low.startsWith(".") || low in SKIP_DIRS || low in SECRET_DIRS) continue
                    if (!walk(entry, child)) return false
                } else if (regex.matches(child)) {
                    found += fileLine(child, entry)
                    if (found.size > limit) return false
                }
            }
            return true
        }

        for ((start, prefix) in starts) if (!walk(start, prefix)) break
        val more = found.size > limit
        val shownFound = found.take(limit)
        val head = when {
            shownFound.isEmpty() -> "No files match \"$pattern\" in $shown."
            more -> "More than $limit files match \"$pattern\" in $shown; the first $limit:"
            else -> "${shownFound.size} ${if (shownFound.size == 1) "file matches" else "files match"} \"$pattern\" in $shown:"
        }
        val lines = (listOf(head) + shownFound).toMutableList()
        if (more) lines += "Narrow the pattern or give a folder to see the rest."
        else if (stopped) lines += "The search stopped after ${minOf(scanned, scanLimit)} entries; give a folder to search the rest."
        return lines.joinToString("\n")
    }

    private fun infoTool(arguments: Map<String, Any?>): String {
        val target = resolve(arguments["path"]?.toString().orEmpty())
        val shown = target.shown
        val node = target.node ?: throw ToolError("$shown does not exist.")
        val lines = mutableListOf("Path: $shown")
        if (node.isDirectory) {
            lines += "Type: folder"
            if (!isProtected(shown)) {
                val all = entries(node)
                val dirs = all.count { it.isDirectory }
                lines += "Contains: $dirs folders, ${all.size - dirs} files"
            }
        } else {
            lines += "Type: " + if (isProtected(shown)) "file (may contain secrets, not readable)" else "file${extensionNote(node.name)}"
            lines += "Size: ${humanSize(node.size)} (${node.size} bytes)"
        }
        lines += "Modified: ${formatTime(node.modified)}"
        return lines.joinToString("\n")
    }

    private fun readTool(arguments: Map<String, Any?>): String {
        val target = resolve(arguments["path"]?.toString().orEmpty())
        val shown = target.shown
        val offset = intArg(arguments, "offset", 0, 0, 1_000_000_000)
        val maxChars = intArg(arguments, "max_chars", DEFAULT_CHARS, 100, MAX_CHARS)
        val node = target.node ?: throw ToolError("$shown does not exist.")
        if (node.isDirectory) throw ToolError("$shown is a folder. Use list.")
        if (isProtected(shown)) throw ToolError("$shown may contain secrets (passwords, keys, tokens) and is not shown. The user can open it themselves.")
        val data = try {
            node.read(READ_BYTES)
        } catch (e: Exception) {
            throw ToolError("$shown cannot be read (${e.message}).")
        }
        return readResult(shown, data, node.size, offset, maxChars)
    }

    companion object {
        const val DEFAULT_LIMIT = 50
        const val MAX_LIMIT = 200
        const val LIST_LIMIT = 200
        const val DEFAULT_CHARS = 2000
        const val MAX_CHARS = 10000
        const val READ_BYTES = 1024 * 1024
        const val BINARY_PROBE = 8192

        val SECRET_NAMES = setOf(
            ".env", ".netrc", ".npmrc", ".pypirc", ".git-credentials", ".pgpass", "credentials", "credentials.json",
            "secrets.json", "secrets.yaml", "secrets.yml", "mcp_servers.json", "id_rsa", "id_dsa", "id_ecdsa", "id_ed25519",
        )
        val SECRET_SUFFIXES = listOf(".pem", ".key", ".p12", ".pfx", ".jks", ".keystore", ".kdbx", ".ppk")
        val SECRET_DIRS = setOf(".ssh", ".gnupg", ".aws", ".azure", ".kube", ".password-store")
        val SKIP_DIRS = setOf("node_modules", "__pycache__", "appdata", "\$recycle.bin", "system volume information")

        private val SECRET_VALUE_RE = Regex(
            "(?i)((?:api[_-]?key|access[_-]?token|auth[_-]?token|token|secret|password|passwd|pwd)[\"']?\\s*[:=]\\s*[\"']?)([^\\s\"',;]{6,})",
        )
        private val BEARER_RE = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{10,}")
        private val PRIVATE_KEY_RE = Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----.*?(?:-----END [A-Z ]*PRIVATE KEY-----|$)", RegexOption.DOT_MATCHES_ALL)

        fun isSecretName(name: String): Boolean {
            val low = name.lowercase()
            return low in SECRET_NAMES || low.startsWith(".env.") || SECRET_SUFFIXES.any { low.endsWith(it) } || low in SECRET_DIRS
        }

        /** Macht Schlüssel, Token und Passwörter in Text unkenntlich. */
        fun redact(text: String): String {
            var out = PRIVATE_KEY_RE.replace(text, "[private key hidden]")
            out = BEARER_RE.replace(out, "$1[hidden]")
            return SECRET_VALUE_RE.replace(out, "$1[hidden]")
        }

        /** * = beliebig außer "/", ? = ein Zeichen, ** = auch über Ordner; ohne * und ? wird *Muster* daraus. Vergleich mit dem Pfadende. */
        fun wildcardRegex(raw: String): Regex {
            var pattern = raw.trim().replace('\\', '/').trim('/')
            if ('*' !in pattern && '?' !in pattern) pattern = "*$pattern*"
            val out = StringBuilder("(?:^|.*/)")
            var i = 0
            while (i < pattern.length) {
                when {
                    pattern.startsWith("**/", i) -> { out.append("(?:.*/)?"); i += 3 }
                    pattern.startsWith("**", i) -> { out.append(".*"); i += 2 }
                    else -> {
                        val c = pattern[i]
                        out.append(if (c == '*') "[^/]*" else if (c == '?') "[^/]" else Regex.escape(c.toString()))
                        i++
                    }
                }
            }
            return Regex(out.append("$").toString(), setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        }

        fun humanSize(size: Long): String {
            if (size < 1024) return "$size B"
            var value = size.toDouble()
            for (unit in listOf("KB", "MB", "GB", "TB")) {
                value /= 1024
                if (value < 1024 || unit == "TB") return String.format(Locale.ROOT, "%.1f %s", value, unit)
            }
            return "$size B"
        }

        private fun strictDecode(data: ByteArray, length: Int, charset: Charset): String? = try {
            charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(data, 0, length)).toString()
        } catch (e: CharacterCodingException) {
            null
        }

        /** Wie viele Bytes am Ende ein angefangenes UTF-8-Zeichen sind (die Datei wurde nach READ_BYTES abgeschnitten). */
        fun incompleteTail(data: ByteArray): Int {
            for (k in 1..minOf(3, data.size)) {
                val b = data[data.size - k].toInt() and 0xFF
                if (b and 0xC0 == 0x80) continue // Folgebyte: weiter nach vorn
                if (b >= 0xC0) {
                    val need = if (b < 0xE0) 2 else if (b < 0xF0) 3 else 4
                    return if (need > k) k else 0
                }
                return 0
            }
            return 0
        }

        /** UTF-8 (ohne BOM; ein am Ende abgeschnittenes Zeichen fällt weg), sonst Windows-1252; Zeilenenden werden zu \n. */
        fun decodeText(raw: ByteArray): String {
            val data = if (raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte()) raw.copyOfRange(3, raw.size) else raw
            val text = strictDecode(data, data.size - incompleteTail(data), Charsets.UTF_8) ?: String(data, Charset.forName("windows-1252"))
            return text.replace("\r\n", "\n").replace('\r', '\n')
        }

        private fun extensionNote(name: String): String {
            val ext = if ('.' in name) name.substringAfterLast('.').lowercase() else ""
            return if (ext.isNotEmpty()) " ($ext)" else ""
        }

        private fun intArg(arguments: Map<String, Any?>, key: String, default: Int, low: Int, high: Int): Int {
            val raw = arguments[key]?.toString()?.trim().orEmpty()
            if (raw.isEmpty()) return default
            val value = raw.toDoubleOrNull() ?: throw ToolError("'$key' must be a number.")
            return value.toLong().coerceIn(low.toLong(), high.toLong()).toInt()
        }

        /** Gemeinsamer Teil von read: Binärprüfung, Dekodieren, Ausschnitt, Schwärzen. */
        fun readResult(shown: String, data: ByteArray, size: Long, offset: Int, maxChars: Int): String {
            if ((0 until minOf(data.size, BINARY_PROBE)).any { data[it] == 0.toByte() }) {
                throw ToolError("$shown is not a text file (${humanSize(size)}). Only text files can be read.")
            }
            val text = decodeText(data)
            val cut = size > data.size
            if (offset >= text.length && text.isNotEmpty()) throw ToolError("Offset $offset is past the end of $shown (${text.length} characters).")
            val part = text.substring(minOf(offset, text.length), minOf(text.length, offset.toLong().plus(maxChars).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()))
            val end = offset + part.length
            val total = if (cut) "at least ${text.length}" else text.length.toString()
            val lines = mutableListOf("File $shown (characters $offset-$end of $total):", redact(part))
            if (end < text.length) lines += "[More text follows; continue with offset $end.]"
            else if (cut) lines += "[Only the first ${humanSize(data.size.toLong())} of this file can be read.]"
            return lines.joinToString("\n")
        }
    }
}
