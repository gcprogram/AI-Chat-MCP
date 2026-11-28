package app.aichatmcp.core.translate

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SessionFileTest {
    private fun sample() = SessionFileData(
        documentName = "Buch.epub", langSource = "en", langTarget = "de", total = 5, glossary = "Orc: Ork\nElf: Elf",
        sections = listOf(
            SessionSection(1, "Hello “world”.\n\nSecond.", "Hallo „Welt“.\n\nZweite.", listOf("Repariert: x")),
            SessionSection(2, "[[Bild 1]]\n\nText.", "[[Bild 1]]\n\nText."),
        ),
        pending = listOf(Chunk(3, "Three."), Chunk(4, "Four.\n\nMore.")),
        images = mapOf(1 to ImageAsset(byteArrayOf(1, 2, 3, 4), "image/png"), 7 to ImageAsset(byteArrayOf(9, 8), "image/jpeg")),
    )

    private fun bytes(data: SessionFileData) = ByteArrayOutputStream().also { writeSessionFile(data, it) }.toByteArray()

    @Test
    fun roundTripKeepsEverything() {
        val back = readSessionFile(bytes(sample()))
        val original = sample()
        assertEquals(original.copy(images = emptyMap()), back.copy(images = emptyMap()))
        assertEquals(setOf(1, 7), back.images.keys)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), back.images.getValue(1).bytes)
        assertEquals("image/jpeg", back.images.getValue(7).mime)
    }

    @Test
    fun emptySessionRoundTrips() {
        assertEquals(SessionFileData(), readSessionFile(bytes(SessionFileData())))
    }

    private fun rejected(bytes: ByteArray): String = try {
        readSessionFile(bytes); fail("erwartet: Ablehnung"); ""
    } catch (e: IllegalArgumentException) {
        e.message.orEmpty()
    }

    @Test
    fun foreignAndBrokenFilesAreRejectedWithAClearMessage() {
        assertTrue(rejected("kein zip".toByteArray()).contains("keine Sicherungsdatei"))
        val otherZip = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { it.putNextEntry(ZipEntry("x.txt")); it.write(1); it.closeEntry() } }.toByteArray()
        assertTrue(rejected(otherZip).contains("keine Sicherungsdatei"))
        val broken = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { it.putNextEntry(ZipEntry("session.json")); it.write("{nope".toByteArray()); it.closeEntry() } }.toByteArray()
        assertTrue(rejected(broken).contains("beschädigt"))
        val wrongFormat = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { it.putNextEntry(ZipEntry("session.json")); it.write("""{"format":"x"}""".toByteArray()); it.closeEntry() } }.toByteArray()
        assertTrue(rejected(wrongFormat).contains("keine Sicherungsdatei"))
        val newer = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { it.putNextEntry(ZipEntry("session.json")); it.write("""{"format":"$SESSION_FORMAT","version":99}""".toByteArray()); it.closeEntry() } }.toByteArray()
        assertTrue(rejected(newer).contains("neueren Version"))
    }

    @Test
    fun readsAFileWrittenByTheDesktopTranslator() {
        val bytes = javaClass.getResourceAsStream("/session_from_desktop.aitrans.zip")!!.readBytes()
        val data = readSessionFile(bytes)
        assertEquals("Vom Desktop.epub", data.documentName)
        assertEquals(3, data.total)
        assertEquals("Orc: Ork", data.glossary)
        assertEquals(listOf(SessionSection(1, "Hello “world”.", "Hallo „Welt“.", listOf("Repariert: x"))), data.sections)
        assertEquals(listOf(Chunk(2, "Two."), Chunk(3, "Three.")), data.pending)
        assertArrayEquals(byteArrayOf(1, 2, 3), data.images.getValue(1).bytes)
    }
}
