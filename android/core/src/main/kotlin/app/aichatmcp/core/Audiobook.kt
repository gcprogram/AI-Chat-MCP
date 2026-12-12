package app.aichatmcp.core

import app.aichatmcp.core.studio.AudioMath
import java.io.ByteArrayOutputStream

/** Titel und Autor eines Buches (aus den Metadaten der Datei oder dem Dateinamen); leer = unbekannt. */
data class BookMeta(val title: String = "", val author: String = "") {
    companion object {
        /**
         * Aus dem Dateinamen: "Autor - Titel.epub" wird zu Autor und Titel, sonst ist der Name ohne Endung der Titel. Was schon aus den
         * Metadaten bekannt ist ([known]), hat Vorrang.
         */
        fun guess(fileName: String, known: BookMeta = BookMeta()): BookMeta {
            val base = fileName.substringBeforeLast('.').replace('_', ' ').replace(Regex("\\s+"), " ").trim()
            val parts = base.split(" - ", " – ", limit = 2)
            val (author, title) = if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) parts[0].trim() to parts[1].trim() else "" to base
            return BookMeta(known.title.ifBlank { title }, known.author.ifBlank { author })
        }
    }
}

/** Ein Kapitel des Hörbuchs: Nummer (ab 1), Titel und die Absätze (Rohtext, so wie sie im Dokument stehen). */
data class AudioChapter(val number: Int, val title: String, val paragraphs: List<String>) {
    val chars: Int get() = paragraphs.sumOf { it.length }
}

/**
 * Teilt ein Dokument in Kapitel für das Hörbuch (eine MP3-Datei je Kapitel). Ein Kapitel beginnt
 *  - bei EPUB mit jeder Kapiteldatei (Spine),
 *  - überall an einer Überschrift: Markdown `#`/`##`/`###` oder ein kurzer Absatz wie „Kapitel 3“, „Chapter Two“, „Teil II“, „Prolog“.
 * Sehr kurze Stücke (Titelei, Widmung, Inhaltsverzeichnis) kommen zum folgenden Kapitel, ein kurzer Rest am Ende zum vorigen.
 */
object AudiobookChapters {
    const val MIN_CHARS = 600
    const val MIN_STRONG_CHARS = 150
    private const val MAX_HEADING = 70

    private val NUMBERED = Regex(
        """(?i)^(?:kapitel|chapter|teil|part|buch|book|akt|act|abschnitt|chapitre|capítulo|capitulo|capitolo)[ \t]+(?:\d{1,3}|[ivxlc]{1,7}|[a-zäöüéèàíó]{3,14})\b.*$""",
    )
    private val NAMED = Regex("""(?i)^(?:prolog|prologue|epilog|epilogue|vorwort|nachwort|einleitung|einführung|preface|foreword|afterword|introduction|interlude|zwischenspiel)\b[^.!?]*$""")
    private val NUMBER_ONLY = Regex("""(?i)^(?:kapitel|chapter|teil|part|buch|book|akt|act|abschnitt|chapitre|capítulo|capitulo|capitolo)[ \t]+\S+[.:]?$""")
    private val MD_HEADING = Regex("""^#{1,3}[ \t]+(.+?)[ \t#]*$""")

    /** Ist der Absatz eine Kapitelüberschrift? Liefert den Titel (ohne `#`) oder null. */
    fun heading(paragraph: String): String? {
        val p = paragraph.trim()
        if (p.isEmpty() || p.contains('\n')) return null
        MD_HEADING.matchEntire(p)?.let { return it.groupValues[1].trim() }
        if (p.length > MAX_HEADING) return null
        if (NUMBERED.matches(p) || NAMED.matches(p)) return p.trimEnd('.', ':').trim()
        return null
    }

    fun split(doc: DocText, fallbackTitle: String): List<AudioChapter> {
        // Einheiten: bei EPUB die Kapiteldateien, sonst der ganze Text
        val units: List<List<String>> = when {
            doc.kind == DocKind.EPUB && doc.readable != null -> doc.readable.pages.map { page -> page.filterIsInstance<Block.Para>().map { it.text } }
            doc.readable != null -> listOf(doc.readable.pages.flatten().filterIsInstance<Block.Para>().map { it.text })
            else -> listOf(rawParagraphs(doc.text))
        }
        // strong = Überschrift nach Muster erkannt (bleibt auch als kurzes Kapitel eigenständig)
        class Draft(var title: String, val paragraphs: MutableList<String>, val strong: Boolean)

        val drafts = mutableListOf<Draft>()
        for (unit in units) {
            if (unit.none { it.isNotBlank() }) continue
            var current: Draft? = null
            var i = 0
            while (i < unit.size) {
                val p = unit[i].trim()
                i++
                if (p.isEmpty()) continue
                val title = heading(p)
                if (title != null && (current == null || current.paragraphs.any { it.isNotBlank() })) {
                    // "Kapitel 3" + kurzer Untertitel im nächsten Absatz: "Kapitel 3: Der Sturm"
                    var full = title
                    val next = unit.getOrNull(i)?.trim().orEmpty()
                    if (NUMBER_ONLY.matches(p) && next.isNotEmpty() && next.length <= 60 && heading(next) == null && next.last() !in ".!?…,;\"“”»«") {
                        full = "$title: ${next.trimEnd(':')}"
                        current = Draft(full, mutableListOf(MD_HEADING.matchEntire(p)?.groupValues?.get(1) ?: p, next), true)
                        i++
                    } else {
                        current = Draft(full, mutableListOf(MD_HEADING.matchEntire(p)?.groupValues?.get(1)?.trim() ?: p), true)
                    }
                    drafts += current
                    continue
                }
                if (current == null) {
                    // Kapiteldatei ohne erkannte Überschrift: ein kurzer erster Absatz ohne Satzende gilt als Titel
                    val looksLikeTitle = p.length <= MAX_HEADING && p.last() !in ".!?…,;\"“”»«"
                    current = Draft(if (looksLikeTitle) p.trimEnd(':') else "", mutableListOf(), false)
                    drafts += current
                }
                current.paragraphs += p
            }
        }
        // zu kurze Stücke zusammenlegen: vorn an das folgende Kapitel, am Ende an das vorige
        val merged = mutableListOf<Draft>()
        var carry = mutableListOf<String>()
        for ((k, d) in drafts.withIndex()) {
            val size = d.paragraphs.sumOf { it.length }
            val keep = d.strong && size >= MIN_STRONG_CHARS // kurzes, echtes Kapitel; nur die Überschrift (Inhaltsverzeichnis) zählt nicht
            if (size < MIN_CHARS && !keep && k < drafts.lastIndex) {
                carry += d.paragraphs
                continue
            }
            if (carry.isNotEmpty()) {
                d.paragraphs.addAll(0, carry)
                carry = mutableListOf()
            }
            if (size < MIN_CHARS && !keep && merged.isNotEmpty()) merged.last().paragraphs += d.paragraphs else merged += d
        }
        if (carry.isNotEmpty()) {
            if (merged.isNotEmpty()) merged.last().paragraphs += carry else merged += Draft("", carry, false)
        }
        return merged.mapIndexed { i, d ->
            val title = d.title.ifBlank { if (merged.size == 1) fallbackTitle.ifBlank { "Kapitel 1" } else "Kapitel ${i + 1}" }
            AudioChapter(i + 1, title, d.paragraphs.toList())
        }
    }

    /** Absätze eines Textes ohne Seiten: Leerzeilen trennen; gibt es (fast) keine, ist jede Zeile ein Absatz (wie [DialogueText.paragraphs]). */
    private fun rawParagraphs(raw: String): List<String> {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n')
        val blocks = text.split(Regex("\\n[ \\t]*\\n")).map { it.trim() }.filter { it.isNotEmpty() }
        if (blocks.size < 3) return text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        // Überschriften, die nur durch einen einfachen Zeilenumbruch vom Text getrennt sind, abtrennen
        return blocks.flatMap { b ->
            val first = b.substringBefore('\n')
            if (b.contains('\n') && heading(first) != null) listOf(first, b.substringAfter('\n').replace(Regex("[ \\t]*\\n[ \\t]*"), " "))
            else listOf(b.replace(Regex("(\\p{L})-\\n(\\p{L})"), "$1$2").replace(Regex("[ \\t]*\\n[ \\t]*"), " "))
        }
    }
}

/** Datei- und Ordnernamen fürs Hörbuch, auf allen Systemen gültig. */
object AudiobookNames {
    private val BAD = Regex("""[\\/:*?"<>|\u0000-\u001F]""")

    fun clean(name: String, max: Int = 80): String {
        val c = name.replace(Regex("\\s*:\\s+"), " - ").replace(BAD, " ").replace(Regex("\\s+"), " ").trim().trimEnd('.', ' ')
        return (if (c.length > max) c.take(max).trimEnd('.', ' ') else c).ifEmpty { "Hörbuch" }
    }

    /** Unterordner „Autor - Buchtitel“ (ohne Autor nur der Titel). */
    fun folder(meta: BookMeta): String = clean(if (meta.author.isBlank()) meta.title else "${meta.author} - ${meta.title}", 120)

    /** „03 - Der Sturm.mp3“; die Nummer hat so viele Stellen wie die größte, damit die Dateien richtig sortiert stehen. */
    fun file(chapter: AudioChapter, total: Int): String {
        val digits = maxOf(2, total.toString().length)
        return "${chapter.number.toString().padStart(digits, '0')} - ${clean(chapter.title, 80)}.mp3"
    }
}

/** ID3v2.3-Tag (UTF-16 mit BOM, von allen gängigen Spielern gelesen). */
object Id3 {
    data class Tags(
        val title: String,
        val album: String,
        val artist: String,
        val track: Int,
        val trackTotal: Int,
        /** Klartext der Stimmen, z. B. „Erzähler: thorsten; Männer: …; Frauen: …“. */
        val voices: String,
        val genre: String = "Audiobook",
        val year: String = "",
    )

    fun encode(tags: Tags): ByteArray {
        val frames = ByteArrayOutputStream()
        fun text(id: String, value: String) {
            if (value.isBlank()) return
            frame(frames, id, byteArrayOf(1) + utf16(value))
        }
        text("TIT2", tags.title)
        text("TALB", tags.album)
        text("TPE1", tags.artist)
        text("TPE2", tags.artist)
        text("TRCK", if (tags.trackTotal > 0) "${tags.track}/${tags.trackTotal}" else tags.track.toString())
        text("TCON", tags.genre)
        text("TYER", tags.year)
        if (tags.voices.isNotBlank()) {
            // Kommentar (Sprache "deu", leere Beschreibung) und ein eigenes Feld VOICES, das Tag-Programme getrennt zeigen
            frame(frames, "COMM", byteArrayOf(1) + "deu".toByteArray(Charsets.ISO_8859_1) + utf16("") + utf16(tags.voices))
            frame(frames, "TXXX", byteArrayOf(1) + utf16("VOICES") + utf16(tags.voices))
        }
        val body = frames.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(3, 0, 0)) // Version 2.3.0, keine Flags
        out.write(synchsafe(body.size))
        out.write(body)
        return out.toByteArray()
    }

    /** UTF-16 mit BOM (FF FE) und abschließender Null (zwei Bytes). */
    private fun utf16(s: String): ByteArray = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + s.toByteArray(Charsets.UTF_16LE) + byteArrayOf(0, 0)

    private fun frame(out: ByteArrayOutputStream, id: String, data: ByteArray) {
        out.write(id.toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf((data.size ushr 24).toByte(), (data.size ushr 16).toByte(), (data.size ushr 8).toByte(), data.size.toByte()))
        out.write(byteArrayOf(0, 0))
        out.write(data)
    }

    private fun synchsafe(n: Int): ByteArray = byteArrayOf(((n ushr 21) and 0x7F).toByte(), ((n ushr 14) and 0x7F).toByte(), ((n ushr 7) and 0x7F).toByte(), (n and 0x7F).toByte())
}

/** Erzeugt Audio für eine Stimme (Piper); null = Stimme fehlt. Wird nur auf dem Arbeitsfaden des Schreibers aufgerufen. */
fun interface VoiceRenderer {
    fun render(voice: String, text: String, speed: Float): Pair<FloatArray, Int>?
}

/** Die Stimmen fürs Hörbuch (Piper-Kennungen, schon auf Sprache und Installation geprüft) und ihre Anzeigenamen für den Tag. */
data class AudiobookVoices(
    val narrator: String,
    val male: String,
    val female: String,
    /** Anzeigenamen je Kennung (z. B. mit dem Namen des Sprechers); fehlt einer, wird er aus dem Ordnernamen gebildet. */
    val names: Map<String, String> = emptyMap(),
) {
    fun label(voice: String): String = names[voice] ?: if (PiperPick.isSystem(voice)) "System: " + voice.removePrefix(PiperPick.SYSTEM).ifEmpty { "Standard" } else (PiperNames.title(PiperNames.nameOf(voice)) + voice.substringAfter('#', "").let { if (it.isEmpty()) "" else " #$it" })

    /** Klartext für den ID3-Tag; Rollenstimmen nur, wenn sie benutzt werden ([dialogue]) und sich vom Erzähler unterscheiden. */
    fun describe(dialogue: Boolean): String = buildString {
        append("Erzähler: ").append(label(narrator))
        if (dialogue && male != narrator) append("; Männer: ").append(label(male))
        if (dialogue && female != narrator) append("; Frauen: ").append(label(female))
    }
}

/** Ein Auftrag: welches Buch, welche Stimmen, wohin. */
class AudiobookJob(
    val meta: BookMeta,
    val chapters: List<AudioChapter>,
    val voices: AudiobookVoices,
    val languageTag: String?,
    /** Wörtliche Rede mit Männer- und Frauenstimme (wie beim Vorlesen). */
    val dialogue: Boolean,
    val speed: Float = 1f,
    val year: String = "",
)

/** Stand beim Schreiben (für Fortschrittsanzeige und Benachrichtigung). */
data class AudiobookProgress(
    val chapter: Int,
    val chapters: Int,
    val chapterTitle: String,
    /** Fertige Zeichen und alle Zeichen des Buches. */
    val doneChars: Long,
    val totalChars: Long,
    /** Geschriebene Hörzeit in Sekunden. */
    val audioSeconds: Double,
    /** Übersprungene Kapitel (Datei gab es schon). */
    val skipped: Int = 0,
) {
    val fraction: Float get() = if (totalChars <= 0) 0f else (doneChars.toFloat() / totalChars).coerceIn(0f, 1f)
}

/** Abbruch durch den Nutzer. */
class AudiobookCancelled : Exception("abgebrochen")

/**
 * Schreibt ein Hörbuch: eine MP3-Datei je Kapitel in [out] (den Ordner „Autor - Titel“), mit ID3-Tag (Kapitelnummer, Kapiteltitel, Buch,
 * Autor, Stimmen). Die Stimmen werden verteilt wie beim Vorlesen: [ReadPlan.of] mit `dialogue` zerlegt jeden Abschnitt in Erzähler- und
 * Rede-Stücke. Jedes Kapitel entsteht erst als `.part` und wird am Ende umbenannt; ein Kapitel, dessen Datei es schon gibt, wird
 * übersprungen (so geht es nach einem Abbruch weiter).
 */
class AudiobookWriter(
    private val renderer: VoiceRenderer,
    private val out: FileStore,
    private val sampleRate: Int = OUT_RATE,
    private val bitrateKbps: Int = Mp3Encoder.DEFAULT_KBPS,
) {
    /** Liefert die geschriebenen Dateinamen. [cancelled] wird zwischen den Stücken gefragt. */
    fun write(job: AudiobookJob, progress: (AudiobookProgress) -> Unit = {}, cancelled: () -> Boolean = { false }): List<String> {
        val total = job.chapters.sumOf { it.chars.toLong() }
        var done = 0L
        var audio = 0.0
        var skipped = 0
        val written = mutableListOf<String>()
        val voicesText = job.voices.describe(job.dialogue)
        for (chapter in job.chapters) {
            if (cancelled()) throw AudiobookCancelled()
            val name = AudiobookNames.file(chapter, job.chapters.size)
            if (out.size(name) > 0) { // schon fertig (früherer Lauf)
                done += chapter.chars
                skipped++
                written += name
                progress(AudiobookProgress(chapter.number, job.chapters.size, chapter.title, done, total, audio, skipped))
                continue
            }
            progress(AudiobookProgress(chapter.number, job.chapters.size, chapter.title, done, total, audio, skipped))
            val part = "$name.part"
            out.delete(part)
            var ok = false
            try {
                out.write(part).buffered(256 * 1024).use { stream ->
                    stream.write(
                        Id3.encode(
                            Id3.Tags(chapter.title, job.meta.title, job.meta.author, chapter.number, job.chapters.size, voicesText, year = job.year),
                        ),
                    )
                    val encoder = Mp3Encoder(stream, sampleRate, bitrateKbps)
                    val base = done
                    writeChapter(job, chapter, encoder, cancelled) { chars ->
                        progress(AudiobookProgress(chapter.number, job.chapters.size, chapter.title, base + chars, total, audio + encoder.seconds, skipped))
                    }
                    encoder.finish()
                    audio += encoder.seconds
                }
                ok = true
            } finally {
                if (!ok) out.delete(part)
            }
            out.delete(name)
            if (!out.rename(part, name)) throw IllegalStateException("Datei $name ließ sich nicht anlegen.")
            done += chapter.chars
            written += name
            progress(AudiobookProgress(chapter.number, job.chapters.size, chapter.title, done, total, audio, skipped))
        }
        return written
    }

    private fun writeChapter(job: AudiobookJob, chapter: AudioChapter, encoder: Mp3Encoder, cancelled: () -> Boolean, chars: (Long) -> Unit) {
        val doc = DocText(chapter.title, DocKind.TEXT, chapter.paragraphs.joinToString("\n\n"), ReadableDoc(listOf(chapter.paragraphs.map { Block.Para(it) })))
        val plan = ReadPlan.of(doc, dialogue = job.dialogue)
        val speeches = plan.items.filterIsInstance<ReadItem.Speech>()
        val totalInPlan = speeches.sumOf { it.text.length }.coerceAtLeast(1)
        var spoken = 0L
        encoder.silence(LEAD_IN_SECONDS)
        for ((k, item) in speeches.withIndex()) {
            if (cancelled()) throw AudiobookCancelled()
            if (k > 0) encoder.silence(if (item.paragraphStart) PARAGRAPH_PAUSE else PIECE_PAUSE)
            for (segment in segments(job, item)) {
                if (cancelled()) throw AudiobookCancelled()
                val (samples, rate) = renderer.render(segment.first, segment.second, job.speed)
                    ?: throw IllegalStateException(
                        if (PiperPick.isSystem(segment.first)) "Systemstimme '${segment.first.removePrefix(PiperPick.SYSTEM).ifEmpty { job.languageTag }}' liefert keinen Ton."
                        else "Piper-Stimme '${PiperNames.nameOf(segment.first)}' fehlt.",
                    )
                encoder.write(if (rate == sampleRate) samples else AudioMath.resample(samples, rate, sampleRate))
            }
            if (k == 0 && item.text.length <= HEADING_CHARS) encoder.silence(HEADING_PAUSE) // nach der Kapitelüberschrift kurz absetzen
            spoken += item.text.length
            chars(spoken * chapter.chars / totalInPlan)
        }
        encoder.silence(TAIL_SECONDS)
    }

    /** Stücke eines Abschnitts mit ihrer Stimme; benachbarte Stücke derselben Stimme werden zusammengelegt (wie beim Vorlesen). */
    internal fun segments(job: AudiobookJob, item: ReadItem.Speech): List<Pair<String, String>> {
        val parts = if (job.dialogue && item.parts.isNotEmpty()) item.parts else listOf(Utterance(item.text, Role.NARRATOR))
        val out = mutableListOf<Pair<String, String>>()
        for (p in parts) {
            val text = Speech.forSpeech(p.text, job.languageTag).text.trim()
            if (text.none { it.isLetterOrDigit() }) continue
            val voice = when (p.role) {
                Role.MALE -> job.voices.male
                Role.FEMALE -> job.voices.female
                Role.NARRATOR -> job.voices.narrator
            }
            val last = out.lastOrNull()
            if (last != null && last.first == voice) out[out.lastIndex] = voice to (last.second + " " + text) else out += voice to text
        }
        return out
    }

    companion object {
        /** Wie der AudioTrack beim Vorlesen: alle Stimmen werden auf diese Rate gebracht. */
        const val OUT_RATE = 22050
        private const val LEAD_IN_SECONDS = 0.4
        private const val TAIL_SECONDS = 1.5
        private const val PARAGRAPH_PAUSE = 0.45
        private const val PIECE_PAUSE = 0.15
        private const val HEADING_PAUSE = 0.8
        private const val HEADING_CHARS = 80
    }
}

/** Grobe Hörzeit eines Textes (für die Anzeige vor dem Start): etwa 14 Zeichen je Sekunde bei Tempo 1. */
fun estimatedAudioSeconds(chars: Long, speed: Float): Double = chars / 14.0 / speed.coerceAtLeast(0.3f)

/** Ordner eines Dokuments im Storage Access Framework (Kennungen wie `primary:Bücher/Fantasy/x.epub`), ohne Android-Abhängigkeit. */
object SafPaths {
    /**
     * Die Ordner vom freigegebenen Ordner [treeDocId] bis zum Ordner des Dokuments [docId], z. B. `primary:Bücher` und
     * `primary:Bücher/Fantasy/x.epub` -> ["Fantasy"]; liegt es direkt darin, eine leere Liste; liegt es nicht darunter, null.
     */
    fun relativeDir(docId: String, treeDocId: String): List<String>? {
        val parent = docId.substringBeforeLast('/', "").ifEmpty { if (docId.contains(':')) docId.substringBefore(':') + ":" else return null }
        val root = treeDocId.trimEnd('/')
        val rest = when {
            parent.trimEnd('/') == root -> ""
            root.endsWith(":") && parent.startsWith(root) -> parent.removePrefix(root)
            parent.startsWith("$root/") -> parent.removePrefix("$root/")
            else -> return null
        }
        return rest.split('/').filter { it.isNotEmpty() }
    }
}

/** Welche Piper-Stimme zu einer gewählten Stimme und Sprache gehört (gleiche Regel fürs Vorlesen und fürs Hörbuch). */
object PiperPick {
    /**
     * Kennung der Piper-Stimme (`ordner` oder `ordner#sid`), mit der [voiceName] in [languageTag] spricht: nur wenn es eine Piper-Stimme ist, sie
     * installiert ist und zur Sprache passt (ein französischer Text wird nicht mit einer deutschen Stimme gelesen); sonst null = Systemstimme.
     * Eine Sprechernummer, die die Stimme nicht hat, wird zu 0.
     */
    fun resolve(voiceName: String, languageTag: String, installed: List<PiperVoice>): String? {
        if (!PiperNames.isPiper(voiceName)) return null
        val name = PiperNames.nameOf(voiceName)
        val voice = installed.firstOrNull { it.name == name } ?: return null
        if (voice.language != null && !Speech.voiceFitsLanguage(voice.language, languageTag)) return null
        val sid = PiperNames.speakerOf(voiceName).takeIf { s -> voice.speakers.isEmpty() || voice.speakers.any { it.second == s } } ?: 0
        return if (voiceName.contains('#')) "$name#$sid" else name
    }

    /** Präfix der Hörbuch-Kennung einer Systemstimme (Android-Sprachausgabe): `system:` + Name der Stimme, leer = Standardstimme der Sprache. */
    const val SYSTEM = "system:"

    fun isSystem(id: String) = id.startsWith(SYSTEM)

    /**
     * Hörbuch-Kennung für die gewählte Stimme [voiceName]: Piper-Stimme wie [resolve]; sonst die Systemstimme (`system:Name`). Eine Piper-Stimme,
     * die fehlt oder nicht zur Sprache passt, wird wie beim Vorlesen zur Standard-Systemstimme der Sprache (`system:`).
     */
    fun resolveAny(voiceName: String, languageTag: String, installed: List<PiperVoice>): String =
        resolve(voiceName, languageTag, installed) ?: (SYSTEM + if (PiperNames.isPiper(voiceName)) "" else voiceName)

    /**
     * Die Hörbuch-Stimmen aus den Standardstimmen ([Config.defaultVoice]) für [languageTag]: Erzähler (bei einem Ich-Erzähler nach [narratorGender]),
     * Männer und Frauen (fehlt eine, spricht der Erzähler). Piper- und Systemstimmen dürfen gemischt sein: Beim Schreiben in Dateien lässt sich auch
     * die Systemstimme für jedes Stück wechseln. Zweiter Wert: wörtliche Rede bekommt eigene Stimmen.
     */
    fun audiobook(config: Config, languageTag: String, narratorGender: Gender?, installed: List<PiperVoice>): Pair<AudiobookVoices?, Boolean> {
        val narrator = resolveAny(config.defaultVoice(languageTag, narratorGender), languageTag, installed)
        val male = config.defaultVoice(languageTag, Gender.MALE).let { if (it.isEmpty()) narrator else resolveAny(it, languageTag, installed) }
        val female = config.defaultVoice(languageTag, Gender.FEMALE).let { if (it.isEmpty()) narrator else resolveAny(it, languageTag, installed) }
        val names = listOf(narrator, male, female).associateWith { id ->
            if (isSystem(id)) return@associateWith "System: " + id.removePrefix(SYSTEM).ifEmpty { "Standard ($languageTag)" }
            val title = PiperNames.title(PiperNames.nameOf(id))
            val speaker = if (id.contains('#')) installed.firstOrNull { it.name == PiperNames.nameOf(id) }?.speakers?.firstOrNull { it.second == PiperNames.speakerOf(id) }?.first else null
            if (speaker != null) "$title – $speaker" else title
        }
        val dialogue = config.dialogueVoices && (male != narrator || female != narrator)
        return AudiobookVoices(narrator, male, female, names) to dialogue
    }
}

/** Liest WAV-Dateien (wie sie die Android-Sprachausgabe mit synthesizeToFile schreibt): PCM 8/16/24/32 Bit oder Float, mehrkanalig wird gemischt. */
object Wav {
    /** Samples (−1..1, mono) und Abtastrate, oder null, wenn es keine lesbare WAV-Datei ist. */
    fun decode(bytes: ByteArray): Pair<FloatArray, Int>? {
        if (bytes.size < 12 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" || String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        fun u16(i: Int) = (bytes[i].toInt() and 0xFF) or ((bytes[i + 1].toInt() and 0xFF) shl 8)
        fun i32(i: Int) = u16(i) or (u16(i + 2) shl 16)
        var format = -1
        var channels = 1
        var rate = 0
        var bits = 16
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = i32(pos + 4)
            val body = pos + 8
            if (id == "fmt " && body + 16 <= bytes.size) {
                format = u16(body)
                channels = u16(body + 2).coerceAtLeast(1)
                rate = i32(body + 4)
                bits = u16(body + 14)
                if (format == 0xFFFE && size >= 26 && body + 26 <= bytes.size) format = u16(body + 24) // WAVE_FORMAT_EXTENSIBLE: Untertyp
            } else if (id == "data") {
                if (format < 0 || rate <= 0) return null
                // Länge 0 oder zu groß (beim Streamen nicht nachgetragen): bis zum Dateiende lesen
                val end = if (size <= 0 || body + size.toLong() > bytes.size) bytes.size else body + size
                return samples(bytes, body, end, format, channels, bits)?.let { it to rate }
            }
            if (size < 0) return null
            pos = body + size + (size and 1)
        }
        return null
    }

    private fun samples(b: ByteArray, start: Int, end: Int, format: Int, channels: Int, bits: Int): FloatArray? {
        val width = bits / 8
        if (width !in 1..4 || (format != 1 && format != 3) || (format == 3 && width != 4)) return null
        val frames = (end - start) / (width * channels)
        val out = FloatArray(frames)
        for (f in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) {
                val i = start + (f * channels + c) * width
                sum += when {
                    format == 3 -> java.lang.Float.intBitsToFloat((b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or ((b[i + 2].toInt() and 0xFF) shl 16) or (b[i + 3].toInt() shl 24))
                    width == 1 -> ((b[i].toInt() and 0xFF) - 128) / 128f
                    width == 2 -> ((b[i].toInt() and 0xFF) or (b[i + 1].toInt() shl 8)) / 32768f
                    width == 3 -> ((b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or (b[i + 2].toInt() shl 16)) / 8388608f
                    else -> ((b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or ((b[i + 2].toInt() and 0xFF) shl 16) or (b[i + 3].toInt() shl 24)) / 2147483648f
                }
            }
            out[f] = sum / channels
        }
        return out
    }
}
