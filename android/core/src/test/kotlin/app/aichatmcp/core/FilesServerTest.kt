package app.aichatmcp.core

import kotlinx.serialization.json.JsonObject
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Eingebauter Server "files" - spiegelt tests/test_files_mcp.py. */
class FilesServerTest {
    private val zone = ZoneId.systemDefault()
    private val stamp = LocalDateTime.of(2026, 11, 2, 14, 5).atZone(zone).toInstant().toEpochMilli()

    private fun makeTree(): File {
        val base = kotlin.io.path.createTempDirectory("files").toFile().resolve("home")
        val files = linkedMapOf(
            "Documents/a.txt" to "Hallo Welt\r\nZweite Zeile\n".toByteArray(),
            "Documents/Rechnung_2026-01.docx" to "PK".toByteArray() + ByteArray(1500) { 'x'.code.toByte() },
            "Documents/Rechnung_2026-12.docx" to "PK".toByteArray() + ByteArray(10) { 'y'.code.toByte() },
            "Documents/Rechnung_2025-01.docx" to "PK".toByteArray(),
            "Documents/sub/deep/report.pdf" to "%PDF-1.4".toByteArray(),
            "Documents/.env" to "TOKEN=abcdef123456".toByteArray(),
            "Documents/config.json" to """{"api_key": "sk-1234567890", "name": "x"}""".toByteArray(),
            "Documents/bin.dat" to byteArrayOf(0, 1, 2),
            "Documents/long.txt" to "0123456789".repeat(500).toByteArray(),
            ".hidden/x.pdf" to "%PDF".toByteArray(),
            "node_modules/y.pdf" to "%PDF".toByteArray(),
            ".ssh/id_rsa" to "-----BEGIN OPENSSH PRIVATE KEY-----".toByteArray(),
            "Musik/lied.mp3" to "ID3".toByteArray(),
        )
        for ((rel, data) in files) {
            val f = base.resolve(rel)
            f.parentFile.mkdirs()
            f.writeBytes(data)
            f.setLastModified(stamp)
        }
        return base
    }

    private val base = makeTree()
    private val server = FilesServer("files", { listOf(FileRoot("Home", base.path, LocalFileNode(base))) }, zone = zone)

    private fun call(s: FilesServer, tool: String, vararg args: Pair<String, Any?>): Pair<String, Boolean> = s.callTool(tool, args.toMap(), 5.0)
    private fun ok(tool: String, vararg args: Pair<String, Any?>, s: FilesServer = server): String =
        call(s, tool, *args).also { assertFalse(it.second, it.first) }.first
    private fun err(tool: String, vararg args: Pair<String, Any?>, s: FilesServer = server): String =
        call(s, tool, *args).also { assertTrue(it.second, it.first) }.first

    @Test
    fun wildcardPatterns() {
        val cases = listOf(
            Triple("*.pdf", "Home/Documents/sub/deep/report.pdf", true),
            Triple("*.pdf", "Home/Documents/report.pdfx", false),
            Triple("*.PDF", "Home/a.pdf", true),
            Triple("Rechnung_2026-??.docx", "Home/Documents/Rechnung_2026-01.docx", true),
            Triple("Rechnung_2026-??.docx", "Home/Documents/Rechnung_2026-1.docx", false),
            Triple("Documents/*.txt", "Home/Documents/a.txt", true),
            Triple("Documents/*.txt", "Home/Documents/sub/a.txt", false),
            Triple("Documents/**/*.pdf", "Home/Documents/sub/deep/report.pdf", true),
            Triple("Documents/**/*.pdf", "Home/Documents/report.pdf", true),
            Triple("rechnung", "Home/Documents/Rechnung_2026-01.docx", true),
            Triple("[2026].txt", "Home/[2026].txt", true),
            Triple("a+b.txt", "Home/aab.txt", false),
            Triple("Documents\\*.txt", "Home/Documents/a.txt", true),
            Triple("über*.txt", "Home/Übersicht.txt", true),
        )
        for ((pattern, path, expected) in cases) assertEquals(expected, FilesServer.wildcardRegex(pattern).matches(path), "$pattern ~ $path")
    }

    @Test
    fun helpers() {
        assertEquals(listOf("0 B", "1023 B", "1.0 KB", "1.5 KB", "5.0 MB"), listOf(0L, 1023L, 1024L, 1536L, 5L * 1024 * 1024).map(FilesServer::humanSize))
        assertEquals("""{"api_key": "[hidden]", "token": "abc"}""", FilesServer.redact("""{"api_key": "sk-1234567890", "token": "abc"}"""))
        assertEquals("Authorization: Bearer [hidden]", FilesServer.redact("Authorization: Bearer abcdefghijklmnop"))
        assertEquals("PASSWORD=[hidden]\nname=x", FilesServer.redact("PASSWORD=geheim123\nname=x"))
        assertEquals("a\n[private key hidden]\nb", FilesServer.redact("a\n-----BEGIN RSA PRIVATE KEY-----\nMIIE\n-----END RSA PRIVATE KEY-----\nb"))
        assertEquals("Grüße\n", FilesServer.decodeText(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Grüße\r\n".toByteArray()))
        assertEquals("Grüße", FilesServer.decodeText("Grüße".toByteArray(Charsets.ISO_8859_1)))
        assertEquals("Gr", FilesServer.decodeText("Grü".toByteArray().copyOf(3))) // halbes Zeichen am Ende
    }

    @Test
    fun findWithWildcardsIsRecursiveAndSkipsHidden() {
        assertEquals("1 file matches \"*.pdf\" in Home:\nHome/Documents/sub/deep/report.pdf | 8 B | 2026-11-02 14:05", ok("find", "pattern" to "*.pdf"))
        assertEquals(
            "2 files match \"Rechnung_2026-??.docx\" in Home:\n" +
                "Home/Documents/Rechnung_2026-01.docx | 1.5 KB | 2026-11-02 14:05\n" +
                "Home/Documents/Rechnung_2026-12.docx | 12 B | 2026-11-02 14:05",
            ok("find", "pattern" to "Rechnung_2026-??.docx"),
        )
        assertEquals("No files match \"*.xyz\" in Home.", ok("find", "pattern" to "*.xyz"))
    }

    @Test
    fun findLimitAndFolder() {
        val text = ok("find", "pattern" to "*.docx", "limit" to "2")
        assertEquals("More than 2 files match \"*.docx\" in Home; the first 2:", text.lines()[0])
        assertEquals(4, text.lines().size)
        assertTrue("Narrow the pattern" in text)
        assertTrue("1 file matches" in ok("find", "pattern" to "*", "folder" to "Home/Documents/sub"))
        assertTrue("in Home/Documents/sub:" in ok("find", "pattern" to "*", "folder" to "Documents/sub"))
        err("find", "pattern" to "")
    }

    @Test
    fun scanLimitIsReported() {
        val small = FilesServer("files", { listOf(FileRoot("Home", base.path, LocalFileNode(base))) }, scanLimit = 3, zone = zone)
        assertTrue("The search stopped after 3 entries" in ok("find", "pattern" to "*.mp3", s = small))
    }

    @Test
    fun accessStaysInsideTheRoots() {
        for (bad in listOf("Home/../..", "../x", "Fremd/x.txt")) err("read", "path" to bad)
        assertTrue(err("read", "path" to "Home/../x").startsWith("Access denied"))
    }

    @Test
    fun readTextInParts() {
        assertEquals("File Home/Documents/a.txt (characters 0-24 of 24):\nHallo Welt\nZweite Zeile\n", ok("read", "path" to "Home/Documents/a.txt"))
        val first = ok("read", "path" to "Documents/long.txt", "max_chars" to 1000)
        assertTrue(first.startsWith("File Home/Documents/long.txt (characters 0-1000 of 5000):"))
        assertTrue(first.endsWith("[More text follows; continue with offset 1000.]"))
        assertTrue(ok("read", "path" to "Documents/long.txt", "offset" to "4500").startsWith("File Home/Documents/long.txt (characters 4500-5000 of 5000):"))
        err("read", "path" to "Documents/long.txt", "offset" to 6000)
    }

    @Test
    fun secretsAndBinariesAreNotShown() {
        for (path in listOf("Home/Documents/.env", "Home/.ssh/id_rsa")) assertTrue("may contain secrets" in err("read", "path" to path), path)
        assertTrue("\"api_key\": \"[hidden]\"" in ok("read", "path" to "Documents/config.json"))
        assertTrue("not a text file" in err("read", "path" to "Documents/bin.dat"))
        assertTrue("may contain secrets" in err("list", "folder" to ".ssh"))
    }

    @Test
    fun listAndInfo() {
        assertEquals("Folder Home/Documents/sub (1 folders, 0 files):\nHome/Documents/sub/deep/", ok("list", "folder" to "Home/Documents/sub"))
        val listing = ok("list", "folder" to "Documents").lines()
        assertEquals("Folder Home/Documents (1 folders, 8 files):", listing[0])
        assertEquals("Home/Documents/sub/", listing[1])
        assertTrue("Home/Documents/a.txt | 25 B | 2026-11-02 14:05" in listing)
        assertEquals("Shared folders:\n- Home (${base.path})", ok("list"))
        assertEquals(
            "Path: Home/Documents/Rechnung_2026-01.docx\nType: file (docx)\nSize: 1.5 KB (1502 bytes)\nModified: 2026-11-02 14:05",
            ok("info", "path" to "Documents/Rechnung_2026-01.docx"),
        )
        assertTrue(ok("info", "path" to "Documents/sub").startsWith("Path: Home/Documents/sub\nType: folder\nContains: 1 folders, 0 files"))
        assertTrue("does not exist" in err("info", "path" to "Documents/fehlt.txt"))
    }

    @Test
    fun noRoots() {
        assertTrue("No folders are shared" in err("find", "pattern" to "*", s = FilesServer("files", { emptyList() })))
    }

    @Test
    fun twoRootsNeedTheRootName() {
        val other = kotlin.io.path.createTempDirectory("other").toFile()
        other.resolve("b.pdf").writeBytes("%PDF".toByteArray())
        val two = FilesServer("files", { listOf(FileRoot("Home", base.path, LocalFileNode(base)), FileRoot("Other", other.path, LocalFileNode(other))) }, zone = zone)
        assertTrue("Other/b.pdf" in ok("find", "pattern" to "*.pdf", s = two))
        assertTrue("in Home, Other:" in ok("find", "pattern" to "*.pdf", s = two))
        assertTrue("Unknown folder 'Documents'" in err("list", "folder" to "Documents", s = two))
    }

    @Test
    fun toolListMatchesPythonAndIsReadOnly() {
        val tools = server.listTools()
        assertEquals(listOf("roots", "list", "find", "info", "read"), tools.map { it.name })
        assertTrue(tools.all { it.readOnly })
        assertEquals(listOf("pattern", "folder", "limit"), (tools[2].inputSchema!!["properties"] as JsonObject).keys.toList())
    }

    @Test
    fun builtinServerWithDefaultAliases() {
        val file = listOf("../app/src/main/assets/default_mcp_servers.json", "app/src/main/assets/default_mcp_servers.json").map(::File).first { it.isFile }
        val defaults = AppJson.parseToJsonElement(file.readText()) as JsonObject
        val aliases = defaults["aliases"] as JsonObject
        val config = """{"servers": {"files": ${(defaults["servers"] as JsonObject)["files"]}}, "aliases": {${
            listOf("file-find", "file-list", "file-read", "file-info").joinToString(",") { "\"$it\": ${aliases[it]}" }
        }}}"""
        val registry = ToolRegistry()
        registry.startFromConfig(config, DefaultServerFactory(fileRoots = { listOf(FileRoot("Home", base.path, LocalFileNode(base))) }))
        assertEquals(emptyList(), registry.errors)
        assertEquals(listOf("file-find", "file-info", "file-list", "file-read"), registry.available())
        val found = registry.run(findCall("[[mcp:file-find|*.pdf]]")!!, listOf("file-find"))
        assertTrue(found.ok)
        assertTrue("Home/Documents/sub/deep/report.pdf" in found.text)
        assertFalse(registry.run(findCall("[[mcp:file-read|Home/Documents/.env]]")!!, listOf("file-read")).ok)
        assertEquals(true, registry.tools["file-read"]!!.confirm)
    }
}
