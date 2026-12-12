package app.aichatmcp.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Liest einen ID3v2.3-Tag zurück (nur Textrahmen, COMM und TXXX), damit die Tests den Inhalt prüfen können. */
private fun readId3(bytes: ByteArray): Map<String, String> {
    assertEquals("ID3", String(bytes, 0, 3, Charsets.ISO_8859_1))
    assertEquals(3, bytes[3].toInt())
    val size = (bytes[6].toInt() shl 21) or (bytes[7].toInt() shl 14) or (bytes[8].toInt() shl 7) or bytes[9].toInt()
    val out = LinkedHashMap<String, String>()
    var pos = 10
    fun utf16(data: ByteArray, from: Int): List<String> {
        // Folge von UTF-16-Zeichenketten mit BOM, jeweils mit 00 00 beendet
        val list = mutableListOf<String>()
        var i = from
        while (i < data.size) {
            var end = i + 2
            while (end + 1 < data.size && !(data[end] == 0.toByte() && data[end + 1] == 0.toByte())) end += 2
            list += String(data, i + 2, end - i - 2, Charsets.UTF_16LE)
            i = end + 2
        }
        return list
    }
    while (pos < 10 + size) {
        val id = String(bytes, pos, 4, Charsets.ISO_8859_1)
        val len = ((bytes[pos + 4].toInt() and 0xFF) shl 24) or ((bytes[pos + 5].toInt() and 0xFF) shl 16) or ((bytes[pos + 6].toInt() and 0xFF) shl 8) or (bytes[pos + 7].toInt() and 0xFF)
        val data = bytes.copyOfRange(pos + 10, pos + 10 + len)
        assertEquals(1, data[0].toInt(), "Kodierung UTF-16 in $id")
        out[id] = when (id) {
            "COMM" -> utf16(data, 4).last()
            "TXXX" -> utf16(data, 1).joinToString("=")
            else -> utf16(data, 1).first()
        }
        pos += 10 + len
    }
    return out
}

/** MPEG-Rahmen hinter dem Tag: Anzahl, Version, Rate und Kanäle aus den Rahmenköpfen. */
private data class Mp3Info(val frames: Int, val mpeg2: Boolean, val rate: Int, val mono: Boolean, val bitrate: Int)

private fun mp3Info(bytes: ByteArray, start: Int): Mp3Info {
    val bitrates = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160) // MPEG-2 Layer III
    var pos = start
    var frames = 0
    var info: Mp3Info? = null
    while (pos + 4 <= bytes.size) {
        val b1 = bytes[pos + 1].toInt() and 0xFF
        val b2 = bytes[pos + 2].toInt() and 0xFF
        val b3 = bytes[pos + 3].toInt() and 0xFF
        assertTrue(bytes[pos] == 0xFF.toByte() && (b1 and 0xE0) == 0xE0, "Rahmenkopf bei $pos")
        val mpeg2 = (b1 shr 3) and 3 == 2
        assertEquals(1, (b1 shr 1) and 3, "Layer III")
        val br = bitrates[b2 shr 4]
        val rate = intArrayOf(22050, 24000, 16000)[(b2 shr 2) and 3]
        val padding = (b2 shr 1) and 1
        val mono = (b3 shr 6) == 3
        if (info == null) info = Mp3Info(0, mpeg2, rate, mono, br)
        pos += 72 * br * 1000 / rate + padding // MPEG-2 Layer III: 576 Samples je Rahmen
        frames++
    }
    return info!!.copy(frames = frames)
}

private fun sine(seconds: Double, hz: Double, rate: Int): FloatArray = FloatArray((seconds * rate).toInt()) { (0.3 * sin(2 * PI * hz * it / rate)).toFloat() }

/** Unechte Piper-Stimme: ein Ton je Stimme, Länge nach Textlänge; merkt sich, welche Stimme was sprechen sollte. */
private class FakeVoices(val rate: Int = 22050) : VoiceRenderer {
    val calls = mutableListOf<Pair<String, String>>()
    override fun render(voice: String, text: String, speed: Float): Pair<FloatArray, Int>? {
        if (voice == "fehlt") return null
        calls += voice to text
        return sine(0.02 * text.length, 200.0 + voice.length * 30, rate) to rate
    }
}

private fun tempStore(): Pair<File, DirStore> {
    val dir = Files.createTempDirectory("hoerbuch").toFile()
    return dir to DirStore(dir)
}

private fun epubOf(opfMeta: String, vararg chapters: String): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        fun put(name: String, text: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
        put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""")
        val items = chapters.indices.joinToString("") { """<item id="c$it" href="c$it.xhtml" media-type="application/xhtml+xml"/>""" }
        val refs = chapters.indices.joinToString("") { """<itemref idref="c$it"/>""" }
        put("OEBPS/content.opf", """<package><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">$opfMeta</metadata><manifest>$items</manifest><spine>$refs</spine></package>""")
        chapters.forEachIndexed { i, html -> put("OEBPS/c$i.xhtml", "<html><body>$html</body></html>") }
    }
    return out.toByteArray()
}

private val LONG = "Es war ein ruhiger Morgen, und niemand ahnte, was der Tag bringen würde. ".repeat(12)

class AudiobookTest {
    @Test
    fun id3TagCarriesChapterBookAuthorAndVoices() {
        val tag = Id3.encode(Id3.Tags("Der Sturm", "Das Meer", "Anna Beispiel", 3, 12, "Erzähler: Thorsten; Frauen: Eva"))
        val f = readId3(tag)
        assertEquals("Der Sturm", f["TIT2"])
        assertEquals("Das Meer", f["TALB"])
        assertEquals("Anna Beispiel", f["TPE1"])
        assertEquals("Anna Beispiel", f["TPE2"])
        assertEquals("3/12", f["TRCK"])
        assertEquals("Audiobook", f["TCON"])
        assertEquals("Erzähler: Thorsten; Frauen: Eva", f["COMM"])
        assertEquals("VOICES=Erzähler: Thorsten; Frauen: Eva", f["TXXX"])
    }

    @Test
    fun encoderWritesMonoMpeg2FramesOfTheRightLength() {
        val out = ByteArrayOutputStream()
        val enc = Mp3Encoder(out, 22050)
        enc.write(sine(2.0, 440.0, 22050))
        enc.finish()
        val info = mp3Info(out.toByteArray(), 0)
        assertTrue(info.mpeg2)
        assertEquals(22050, info.rate)
        assertTrue(info.mono)
        assertEquals(64, info.bitrate)
        val seconds = info.frames * 576.0 / 22050
        assertTrue(seconds in 2.0..2.2, "Dauer $seconds s")
        assertEquals(2.0, enc.seconds, 0.001)
    }

    @Test
    fun chaptersFollowEpubFilesAndHeadings() {
        val epub = epubOf(
            "<dc:title>Das Meer</dc:title><dc:creator opf:role=\"aut\">Anna Beispiel</dc:creator>",
            "<h1>Das Meer</h1><p>Anna Beispiel</p>", // Titelei: zu kurz, kommt zum ersten Kapitel
            "<h2>Inhalt</h2><p>Kapitel 1</p><p>Kapitel 2</p>", // Inhaltsverzeichnis: keine eigenen Kapitel
            "<h2>Kapitel 1</h2><p>Der Aufbruch</p><p>$LONG</p>",
            "<h2>Kapitel 2</h2><p>$LONG</p><h2>Kapitel 3</h2><p>$LONG</p>", // zwei Kapitel in einer Datei
            "<h2>Nachwort</h2><p>Kurz, aber ein echtes Kapitel mit einer Überschrift und genug Text, um als eigenes Kapitel zu gelten, auch wenn es knapp ist. Danke fürs Zuhören.</p>",
        )
        val doc = Documents.read("buch.epub", DocKind.EPUB, epub) { emptyList() }
        assertEquals(BookMeta("Das Meer", "Anna Beispiel"), doc.bookMeta)
        val chapters = AudiobookChapters.split(doc, "Das Meer")
        assertEquals(listOf("Kapitel 1: Der Aufbruch", "Kapitel 2", "Kapitel 3", "Nachwort"), chapters.map { it.title })
        assertEquals(listOf(1, 2, 3, 4), chapters.map { it.number })
        assertEquals("Das Meer", chapters[0].paragraphs.first()) // die Titelei wird mitgelesen
    }

    @Test
    fun chaptersInPlainTextAndMarkdown() {
        val txt = "Vorspann, der kurz ist.\n\nKapitel 1\n\n$LONG\n\nKAPITEL ZWEI\n\n$LONG\n\nEnde."
        val t = AudiobookChapters.split(Documents.read("x.txt", DocKind.TEXT, txt.toByteArray()) { emptyList() }, "X")
        assertEquals(listOf("Kapitel 1", "KAPITEL ZWEI"), t.map { it.title })
        assertTrue(t.last().paragraphs.last() == "Ende.") // kurzer Rest hängt am letzten Kapitel

        val md = "# Erster Teil\n$LONG\n\n## Zweiter Teil\n\n$LONG\n\nnoch ein Absatz"
        val m = AudiobookChapters.split(Documents.read("x.md", DocKind.MARKDOWN, md.toByteArray()) { emptyList() }, "X")
        assertEquals(listOf("Erster Teil", "Zweiter Teil"), m.map { it.title })
        assertEquals("Erster Teil", m[0].paragraphs[0]) // ohne "#", damit es nicht vorgelesen wird

        val plain = AudiobookChapters.split(Documents.read("y.txt", DocKind.TEXT, LONG.toByteArray()) { emptyList() }, "Mein Buch")
        assertEquals(listOf("Mein Buch"), plain.map { it.title })
    }

    @Test
    fun headingDetection() {
        assertEquals("Kapitel 12", AudiobookChapters.heading("Kapitel 12"))
        assertEquals("Chapter Two", AudiobookChapters.heading("Chapter Two."))
        assertEquals("Prolog", AudiobookChapters.heading("Prolog"))
        assertEquals("Titel", AudiobookChapters.heading("## Titel"))
        assertEquals(null, AudiobookChapters.heading("Kapitel 3 war das schönste. Danach kam nichts mehr, und alle gingen schlafen, weil es spät war."))
        assertEquals(null, AudiobookChapters.heading("Der Prolog war lang."))
    }

    @Test
    fun namesAndMetaFromFileName() {
        assertEquals(BookMeta("Das Meer", "Anna Beispiel"), BookMeta.guess("Anna Beispiel - Das Meer.epub"))
        assertEquals(BookMeta("Das Meer", ""), BookMeta.guess("Das_Meer.pdf"))
        assertEquals(BookMeta("Echter Titel", "Anna Beispiel"), BookMeta.guess("Anna Beispiel - Das Meer.epub", BookMeta("Echter Titel")))
        assertEquals("Anna Beispiel - Das Meer", AudiobookNames.folder(BookMeta("Das Meer", "Anna Beispiel")))
        assertEquals("Das Meer", AudiobookNames.folder(BookMeta("Das Meer", "")))
        assertEquals("A B - Wer Was", AudiobookNames.folder(BookMeta("Wer? Was:", "A/B")))
        assertEquals("003 - Der Sturm.mp3", AudiobookNames.file(AudioChapter(3, "Der Sturm", emptyList()), 120))
        assertEquals("01 - Kapitel 1 - Der Leuchtturm.mp3", AudiobookNames.file(AudioChapter(1, "Kapitel 1: Der Leuchtturm", emptyList()), 3))
        assertEquals("03 - Hörbuch.mp3", AudiobookNames.file(AudioChapter(3, "???", emptyList()), 12))
    }

    @Test
    fun docxMetaIsRead() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write("<w:document><w:body><w:p><w:r><w:t>Hallo Welt</w:t></w:r></w:p></w:body></w:document>".toByteArray())
            zip.putNextEntry(ZipEntry("docProps/core.xml"))
            zip.write("<cp:coreProperties><dc:title>Mein Titel</dc:title><dc:creator>Eva &amp; Tom</dc:creator></cp:coreProperties>".toByteArray())
        }
        val doc = Documents.read("datei.docx", DocKind.DOCX, out.toByteArray()) { emptyList() }
        assertEquals(BookMeta("Mein Titel", "Eva & Tom"), doc.bookMeta)
    }

    @Test
    fun writerMakesOneTaggedMp3PerChapterWithRoleVoices() {
        val (dir, store) = tempStore()
        val voices = FakeVoices()
        val chapters = listOf(
            AudioChapter(1, "Der Anfang", listOf("Kapitel 1", "„Kommst du heute Abend?“, fragte sie. „Ja“, sagte er leise.")),
            AudioChapter(2, "Das Ende", listOf("Kapitel 2", "Dann gingen sie nach Hause.")),
        )
        val job = AudiobookJob(BookMeta("Das Meer", "Anna Beispiel"), chapters, AudiobookVoices("erz", "mann", "frau"), "de-DE", dialogue = true)
        val seen = mutableListOf<AudiobookProgress>()
        val files = AudiobookWriter(voices, store).write(job, { seen += it })
        assertEquals(listOf("01 - Der Anfang.mp3", "02 - Das Ende.mp3"), files)
        assertEquals(files, dir.list()!!.sorted())
        // Rollen wie beim Vorlesen
        assertTrue("frau" to "Kommst du heute Abend?" in voices.calls, voices.calls.toString())
        assertTrue("mann" to "Ja" in voices.calls, voices.calls.toString())
        assertTrue(voices.calls.any { it.first == "erz" && it.second.startsWith("fragte sie") })

        val bytes = File(dir, files[0]).readBytes()
        val tags = readId3(bytes)
        assertEquals("Der Anfang", tags["TIT2"])
        assertEquals("1/2", tags["TRCK"])
        assertEquals("Das Meer", tags["TALB"])
        assertEquals("Anna Beispiel", tags["TPE1"])
        assertEquals("Erzähler: Erz; Männer: Mann; Frauen: Frau", tags["COMM"])
        val tagSize = 10 + ((bytes[6].toInt() shl 21) or (bytes[7].toInt() shl 14) or (bytes[8].toInt() shl 7) or bytes[9].toInt())
        val info = mp3Info(bytes, tagSize)
        assertTrue(info.frames > 50 && info.mono)
        assertEquals(1f, seen.last().fraction)
        assertEquals(2, seen.last().chapter)
    }

    @Test
    fun withoutDialogueEverythingIsNarratedAndOtherRatesAreResampled() {
        val (dir, store) = tempStore()
        val voices = FakeVoices(rate = 16000) // x_low/low-Stimmen
        val job = AudiobookJob(BookMeta("T", ""), listOf(AudioChapter(1, "Eins", listOf("„Ja“, sagte sie."))), AudiobookVoices("erz", "mann", "frau"), "de-DE", dialogue = false)
        AudiobookWriter(voices, store).write(job)
        assertEquals(setOf("erz"), voices.calls.map { it.first }.toSet())
        val bytes = File(dir, "01 - Eins.mp3").readBytes()
        assertEquals("Erzähler: Erz", readId3(bytes)["COMM"])
    }

    @Test
    fun existingChaptersAreSkippedAndCancelLeavesNoPart() {
        val (dir, store) = tempStore()
        val chapters = (1..3).map { AudioChapter(it, "K$it", listOf("Text $it. Noch ein Satz.")) }
        val job = AudiobookJob(BookMeta("T", "A"), chapters, AudiobookVoices("e", "e", "e"), "de-DE", dialogue = true)
        File(dir, "01 - K1.mp3").writeBytes(byteArrayOf(1, 2, 3)) // aus einem früheren Lauf
        var count = 0
        assertFailsWith<AudiobookCancelled> {
            AudiobookWriter(FakeVoices(), store).write(job, cancelled = { ++count > 3 }) // mitten im zweiten Kapitel
        }
        val names = dir.list()!!.sorted()
        assertEquals(listOf("01 - K1.mp3"), names)
        assertFalse(names.any { it.endsWith(".part") }, names.toString())
        assertEquals(3, File(dir, "01 - K1.mp3").length()) // nicht neu geschrieben

        val voices = FakeVoices()
        val progress = mutableListOf<AudiobookProgress>()
        AudiobookWriter(voices, store).write(job, { progress += it })
        assertEquals(listOf("01 - K1.mp3", "02 - K2.mp3", "03 - K3.mp3"), dir.list()!!.sorted())
        assertTrue(voices.calls.none { it.second.contains("Text 1") })
        assertEquals(1, progress.last().skipped)
    }

    @Test
    fun missingVoiceFailsWithoutLeavingFiles() {
        val (dir, store) = tempStore()
        val job = AudiobookJob(BookMeta("T", "A"), listOf(AudioChapter(1, "K", listOf("Hallo."))), AudiobookVoices("fehlt", "fehlt", "fehlt"), null, dialogue = false)
        assertFailsWith<IllegalStateException> { AudiobookWriter(FakeVoices(), store).write(job) }
        assertEquals(0, dir.list()!!.size)
    }
}

class SafPathsTest {
    @Test
    fun documentFolderInsideAGrantedTree() {
        assertEquals(listOf("Fantasy"), SafPaths.relativeDir("primary:Bücher/Fantasy/x.epub", "primary:Bücher"))
        assertEquals(emptyList(), SafPaths.relativeDir("primary:Bücher/x.epub", "primary:Bücher"))
        assertEquals(listOf("Bücher", "Fantasy"), SafPaths.relativeDir("primary:Bücher/Fantasy/x.epub", "primary:"))
        assertEquals(emptyList(), SafPaths.relativeDir("primary:x.epub", "primary:"))
        assertEquals(null, SafPaths.relativeDir("primary:Bücherei/x.epub", "primary:Bücher"))
        assertEquals(null, SafPaths.relativeDir("primary:Musik/x.epub", "primary:Bücher"))
        assertEquals(null, SafPaths.relativeDir("msf:1234", "primary:Download"))
    }
}

/**
 * Prüflauf mit echten Piper-Stimmen am PC (sonst übersprungen): `AUDIOBOOK_BOOK` = Buch, `AUDIOBOOK_OUT` = Zielordner, `AUDIOBOOK_PIPER` = Befehl eines
 * Unterprozesses, der je Zeile JSON {voice, text, speed} Audio liefert (int32 Rate, int32 Anzahl, float32-Samples; sherpa-onnx wie in der App), Stimmen
 * `narrator`, `male`, `female`. Schreibt das Hörbuch wie die App (Kapitel, Rollen, Tags); Ergebnis mit einem Tag-Leser kontrollieren.
 */
class AudiobookPiperCheck {
    @Test
    fun writeRealAudiobook() {
        val book = System.getenv("AUDIOBOOK_BOOK") ?: return
        val outDir = File(System.getenv("AUDIOBOOK_OUT") ?: return)
        val command = System.getenv("AUDIOBOOK_PIPER") ?: return
        val process = ProcessBuilder(command.split('|')).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val input = process.outputStream.bufferedWriter()
        val output = java.io.DataInputStream(process.inputStream.buffered())
        fun int(): Int = Integer.reverseBytes(output.readInt())
        val renderer = VoiceRenderer { voice, text, speed ->
            val json = kotlinx.serialization.json.buildJsonObject {
                put("voice", kotlinx.serialization.json.JsonPrimitive(voice)); put("text", kotlinx.serialization.json.JsonPrimitive(text)); put("speed", kotlinx.serialization.json.JsonPrimitive(speed))
            }
            input.write(json.toString() + "\n")
            input.flush()
            val rate = int()
            val n = int()
            FloatArray(n) { java.lang.Float.intBitsToFloat(int()) } to rate
        }
        val file = File(book)
        val doc = Documents.read(file.name, Documents.kindOf(file.name)!!, file.readBytes()) { emptyList() }
        val meta = doc.bookMeta
        val chapters = AudiobookChapters.split(doc, meta.title)
        val tag = LanguageDetect.detect(doc.text)?.tag
        val job = AudiobookJob(meta, chapters, AudiobookVoices("narrator", "male", "female", mapOf("narrator" to "Meine Stimme", "male" to "Meine Stimme", "female" to "Eva K · x low")), tag, dialogue = true, speed = 1.0f)
        val folder = DirStore(outDir).sub(AudiobookNames.folder(meta))!!
        val started = System.currentTimeMillis()
        val files = AudiobookWriter(renderer, folder).write(job, { println("Fortschritt: Kapitel ${it.chapter}/${it.chapters} ${(it.fraction * 100).toInt()} % ${"%.1f".format(it.audioSeconds)} s") })
        input.close()
        process.waitFor()
        println("Sprache $tag, ${chapters.size} Kapitel ${chapters.map { it.title }}, Dateien $files in ${folder.label}, ${(System.currentTimeMillis() - started) / 1000} s")
        assertEquals(chapters.size, files.size)
    }
}

class PiperPickTest {
    private val installed = listOf(
        PiperVoice("vits-piper-de_DE-thorsten-medium", "de"),
        PiperVoice("vits-piper-de_DE-thorsten_emotional-medium", "de", listOf("amused" to 0, "angry" to 1, "disgusted" to 2)),
        PiperVoice("vits-piper-de_DE-eva_k-x_low", "de"),
        PiperVoice("vits-piper-en_GB-cori-medium", "en"),
    )

    @Test
    fun voiceMustBeInstalledAndFitTheLanguage() {
        assertEquals("vits-piper-de_DE-thorsten-medium", PiperPick.resolve("piper:vits-piper-de_DE-thorsten-medium", "de-DE", installed))
        assertEquals(null, PiperPick.resolve("piper:vits-piper-de_DE-thorsten-medium", "en-US", installed))
        assertEquals(null, PiperPick.resolve("piper:vits-piper-de_DE-ramona-low", "de-DE", installed)) // nicht installiert
        assertEquals(null, PiperPick.resolve("de-de-x-deb-local", "de-DE", installed)) // Systemstimme
        assertEquals("vits-piper-de_DE-thorsten_emotional-medium#1", PiperPick.resolve("piper:vits-piper-de_DE-thorsten_emotional-medium#1", "de", installed))
        assertEquals("vits-piper-de_DE-thorsten_emotional-medium#0", PiperPick.resolve("piper:vits-piper-de_DE-thorsten_emotional-medium#9", "de", installed))
    }

    @Test
    fun audiobookVoicesPerLanguage() {
        val config = Config()
            .withDefaultVoice("de", "narrator", "piper:vits-piper-de_DE-thorsten-medium")
            .withDefaultVoice("de", "male", "piper:vits-piper-de_DE-thorsten_emotional-medium#1")
            .withDefaultVoice("de", "female", "piper:vits-piper-de_DE-eva_k-x_low")
            .withDefaultVoice("en", "narrator", "piper:vits-piper-en_GB-cori-medium")
        val (de, deDialogue) = PiperPick.audiobook(config, "de-DE", null, installed)
        assertEquals(AudiobookVoices("vits-piper-de_DE-thorsten-medium", "vits-piper-de_DE-thorsten_emotional-medium#1", "vits-piper-de_DE-eva_k-x_low"), de!!.copy(names = emptyMap()))
        assertTrue(deDialogue)
        assertEquals("Erzähler: Thorsten · medium; Männer: Thorsten Emotional · medium – angry; Frauen: Eva K · x low", de.describe(true))
        // Ich-Erzählerin: Erzählerstimme = Frauenstimme
        assertEquals("vits-piper-de_DE-eva_k-x_low", PiperPick.audiobook(config, "de-DE", Gender.FEMALE, installed).first!!.narrator)
        val (en, enDialogue) = PiperPick.audiobook(config, "en-GB", null, installed)
        assertEquals("vits-piper-en_GB-cori-medium", en!!.narrator)
        assertFalse(enDialogue) // keine eigenen Rollenstimmen
        // keine Piper-Stimme für Französisch: Standard-Systemstimme
        assertEquals(AudiobookVoices("system:", "system:", "system:"), PiperPick.audiobook(config, "fr-FR", null, installed).first!!.copy(names = emptyMap()))
    }

    @Test
    fun systemVoicesAndMixedVoices() {
        val config = Config()
            .withDefaultVoice("de", "narrator", "de-de-x-deb-local")
            .withDefaultVoice("de", "male", "piper:vits-piper-de_DE-thorsten-medium")
            .withDefaultVoice("de", "female", "piper:vits-piper-de_DE-ramona-low") // nicht installiert -> Systemstimme
        val (v, dialogue) = PiperPick.audiobook(config, "de-DE", null, installed)
        assertEquals("system:de-de-x-deb-local", v!!.narrator)
        assertEquals("vits-piper-de_DE-thorsten-medium", v.male)
        assertEquals("system:", v.female)
        assertTrue(dialogue)
        assertEquals("Erzähler: System: de-de-x-deb-local; Männer: Thorsten · medium; Frauen: System: Standard (de-DE)", v.describe(true))
        // nur ein Erzähler eingestellt: Rollen sprechen wie der Erzähler, kein Wechsel
        val (only, d2) = PiperPick.audiobook(Config().withDefaultVoice("de", "narrator", "de-de-x-deb-local"), "de-DE", null, installed)
        assertEquals("system:de-de-x-deb-local", only!!.male)
        assertFalse(d2)
    }

    @Test
    fun wavDecoding() {
        fun wav(format: Int, channels: Int, rate: Int, bits: Int, data: ByteArray, dataSize: Int = data.size): ByteArray {
            val b = java.nio.ByteBuffer.allocate(44 + data.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVE".toByteArray())
            b.put("fmt ".toByteArray()).putInt(16).putShort(format.toShort()).putShort(channels.toShort()).putInt(rate)
                .putInt(rate * channels * bits / 8).putShort((channels * bits / 8).toShort()).putShort(bits.toShort())
            b.put("data".toByteArray()).putInt(dataSize).put(data)
            return b.array()
        }
        val pcm16 = java.nio.ByteBuffer.allocate(6).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort(0).putShort(16384).putShort(-32768).array()
        val (s, r) = Wav.decode(wav(1, 1, 24000, 16, pcm16))!!
        assertEquals(24000, r)
        assertEquals(listOf(0f, 0.5f, -1f), s.toList())
        // Länge nicht nachgetragen (0): bis zum Ende
        assertEquals(3, Wav.decode(wav(1, 1, 24000, 16, pcm16, dataSize = 0))!!.first.size)
        // Stereo wird gemischt
        assertEquals(listOf(0.25f), Wav.decode(wav(1, 2, 16000, 16, pcm16.copyOfRange(0, 4)))!!.first.toList())
        val f32 = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(0.25f).putFloat(-0.75f).array()
        assertEquals(listOf(0.25f, -0.75f), Wav.decode(wav(3, 1, 22050, 32, f32))!!.first.toList())
        assertEquals(null, Wav.decode("kein wav".toByteArray()))
    }
}

/** Prüft die Stimmenwahl gegen die Stimmen und die Konfiguration eines Geräts (Ordner `AUDIOBOOK_DEVICE_VOICES`, Datei `AUDIOBOOK_DEVICE_CONFIG`; sonst übersprungen). */
class DeviceVoicesCheck {
    @Test
    fun voicesOfTheDevice() {
        val dir = System.getenv("AUDIOBOOK_DEVICE_VOICES") ?: return
        val installed = PiperStore(File(dir)).list()
        installed.forEach { println("Stimme ${it.name}: Sprache ${it.language}, Sprecher ${it.speakers.map { s -> s.first }}") }
        val config = Config.fromJson(System.getenv("AUDIOBOOK_DEVICE_CONFIG")?.let { File(it).readText() })
        println("Standardstimmen: ${config.defaultVoices}")
        for (tag in listOf("de-DE", "en-GB", "en-US")) {
            for (g in listOf(null, Gender.FEMALE, Gender.MALE)) {
                val (v, dialogue) = PiperPick.audiobook(config, tag, g, installed)
                println("$tag Ich-Erzähler=$g: " + (v?.describe(dialogue) ?: "kein Piper-Erzähler"))
            }
        }
    }
}
