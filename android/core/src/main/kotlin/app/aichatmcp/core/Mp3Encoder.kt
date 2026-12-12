package app.aichatmcp.core

import de.sciss.jump3r.mp3.BRHist
import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.GetAudio
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.LameGlobalFlags
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Parse
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.VbrMode
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import java.io.OutputStream

/**
 * MP3-Kodierer (Mono, konstante Bitrate) über jump3r, einen Java-Port von LAME (LGPL 2.1+). Die bequeme Klasse `LameEncoder` von jump3r
 * braucht `javax.sound`, das es auf Android nicht gibt; deshalb werden die LAME-Module hier selbst zusammengesteckt (wie dort intern).
 * Kein ID3-Tag und kein Xing-Kopf von LAME: den Tag schreibt [Id3] davor. Nicht threadsicher; ein Kodierer je Datei.
 */
class Mp3Encoder(private val out: OutputStream, val sampleRate: Int, bitrateKbps: Int = DEFAULT_KBPS) {
    private val lame = Lame()
    private val flags: LameGlobalFlags
    private var buffer = ByteArray(16 * 1024)
    private var closed = false

    /** Anzahl der bisher kodierten Samples (für die Dauer). */
    var samples = 0L
        private set

    init {
        val ga = GainAnalysis()
        val bs = BitStream()
        val presets = Presets()
        val qupvt = QuantizePVT()
        val qu = Quantize()
        val vbr = VBRTag()
        val ver = Version()
        val id3 = ID3Tag()
        val rv = Reservoir()
        val tak = Takehiro()
        val parse = Parse()
        val mpg = MPGLib()
        val intf = Interface()
        val common = Common()
        BRHist() // wie in jump3r angelegt, wird nicht verdrahtet
        lame.setModules(ga, bs, presets, qupvt, qu, vbr, ver, id3, mpg)
        bs.setModules(ga, mpg, ver, vbr)
        id3.setModules(bs, ver)
        presets.setModules(lame)
        qu.setModules(bs, rv, qupvt, tak)
        qupvt.setModules(tak, rv, lame.enc.psy)
        rv.setModules(bs)
        tak.setModules(qupvt)
        vbr.setModules(lame, bs, ver)
        GetAudio().setModules(parse, mpg)
        parse.setModules(ver, id3, presets)
        mpg.setModules(intf, common)
        intf.setModules(vbr, common)

        flags = lame.lame_init()
        flags.num_channels = 1
        flags.in_samplerate = sampleRate
        flags.out_samplerate = sampleRate
        flags.mode = MPEGMode.MONO
        flags.VBR = VbrMode.vbr_off
        flags.brate = bitrateKbps
        flags.quality = 5 // LAME-Standard ("-q 5"): gutes Verhältnis von Tempo und Klang
        id3.id3tag_init(flags)
        flags.write_id3tag_automatic = false
        flags.bWriteVbrTag = false // der Xing-Kopf müsste nachträglich in die Datei geschrieben werden
        flags.findReplayGain = false
        val result = lame.lame_init_params(flags)
        check(result >= 0) { "MP3-Kodierer ließ sich nicht einrichten ($result)" }
    }

    /** Kodiert Samples im Bereich -1..1 (Mono, [sampleRate]). */
    fun write(pcm: FloatArray, from: Int = 0, count: Int = pcm.size - from) {
        check(!closed) { "Kodierer ist schon geschlossen" }
        var pos = from
        val end = from + count
        while (pos < end) {
            val n = minOf(CHUNK, end - pos)
            val ints = IntArray(n) { i -> toInt(pcm[pos + i]) }
            ensure(n * 5 / 4 + 7200)
            val bytes = lame.lame_encode_buffer_int(flags, ints, ints, n, buffer, 0, buffer.size)
            check(bytes >= 0) { "MP3-Kodierfehler ($bytes)" }
            out.write(buffer, 0, bytes)
            pos += n
        }
        samples += count
    }

    /** Stille anhängen. */
    fun silence(seconds: Double) {
        val n = (seconds * sampleRate).toInt()
        if (n > 0) write(FloatArray(n))
    }

    /** Schreibt den Rest aus dem Kodierer; danach ist er nicht mehr benutzbar. Schließt den Ausgabestrom nicht. */
    fun finish() {
        if (closed) return
        ensure(7200)
        val bytes = lame.lame_encode_flush(flags, buffer, 0, buffer.size)
        if (bytes > 0) out.write(buffer, 0, bytes)
        lame.lame_close(flags)
        closed = true
    }

    val seconds: Double get() = samples.toDouble() / sampleRate

    private fun ensure(size: Int) {
        if (buffer.size < size) buffer = ByteArray(size)
    }

    private fun toInt(f: Float): Int {
        val v = f.coerceIn(-1f, 1f) * Int.MAX_VALUE.toDouble()
        return v.toInt()
    }

    companion object {
        /** 64 kbit/s Mono bei 22,05 kHz: klare Sprache, etwa 29 MB je Stunde. */
        const val DEFAULT_KBPS = 64
        private const val CHUNK = 4608
    }
}
