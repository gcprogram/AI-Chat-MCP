package app.aichatmcp.speech

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import app.aichatmcp.core.PiperNames
import app.aichatmcp.core.PiperStore
import app.aichatmcp.core.studio.AudioMath
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Sprachausgabe mit Piper-Stimmen (sherpa-onnx, komplett auf dem Gerät). Ein Arbeitsfaden erzeugt Satz für Satz Audio und legt es in eine
 * Warteschlange; ein Abspielfaden füllt daraus einen dauerhaften [AudioTrack], aber nur [AHEAD_SECONDS] voraus. Ein dritter Faden meldet über
 * die Abspielposition, wann ein Auftrag *gehört* wurde (nicht nur erzeugt), damit der Vorleser genau dann weiterschaltet.
 *
 * [stop] leert die Warteschlange und schaltet die Spur stumm, bis der schon geschriebene Rest (höchstens [AHEAD_SECONDS]) durchgelaufen ist.
 * Die Spur wird dabei nie angehalten, geleert oder ersetzt: Auf dem OnePlus blendet das System eine angehaltene/gestoppte Spur aus
 * („oplusAudioFade“), und eine gleich danach (an)gespielte Spur blieb stumm (zweites „Anhören“, Wechsel der Stimme mitten im Satz).
 * Erst nach [IDLE_RELEASE_MS] Ruhe wird die Spur freigegeben.
 *
 * Ein Auftrag kann aus mehreren [Segment]s mit verschiedenen Stimmen bestehen (Erzähler und wörtliche Rede). Bis zu [MAX_ENGINES] Stimmen
 * bleiben geladen, damit ein Wechsel nichts kostet; alles wird auf [OUT_RATE] gebracht, weil ein AudioTrack nur eine Abtastrate hat.
 *
 * [onDone] und [onFailed] kommen auf Hintergrundfäden; der Aufrufer reicht sie an den Hauptthread weiter.
 */
class PiperSpeaker(
    private val store: PiperStore,
    private val threads: () -> Int,
    private val onDone: (String) -> Unit,
    private val onFailed: (String) -> Unit,
    private val volume: () -> Float = { 1f },
    /** Schwankung der Stimme: (noise_scale, noise_scale_w). Gilt beim Laden einer Stimme; eine Änderung lädt die Stimmen neu. */
    private val noise: () -> Pair<Float, Float> = { DEFAULT_NOISE },
) {
    /** Ein Stück Text mit der Piper-Stimme, die es sprechen soll. */
    class Segment(val voice: String, val text: String)

    private class Job(val segments: List<Segment>, val id: String, val speed: Float, val generation: Int)

    /** Eintrag der Warteschlange: Samples ([OUT_RATE]) oder, mit [endOf], das Ende eines Auftrags. */
    private class Chunk(val samples: FloatArray?, val endOf: String?, val generation: Int)

    @Volatile private var generation = 0
    @Volatile private var released = false
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "piper-synth").apply { isDaemon = true } }
    private val watcher: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { Thread(it, "piper-watch").apply { isDaemon = true } }
    private val lock = Object() // schützt queue, queuedFrames, track, written, mutedUntil, lastActivity
    private val queue = ArrayDeque<Chunk>()
    private var queuedFrames = 0L
    private var track: AudioTrack? = null
    private var written = 0L // Frames seit Anlegen des AudioTrack (Mono: Frames = Samples)
    private var mutedUntil = -1L // stumm, bis der Kopf diese Position erreicht (Rest eines abgebrochenen Auftrags); -1 = nicht stumm
    private var lastActivity = System.currentTimeMillis()
    private var startFrames = 0 // so viele Frames braucht die Spur, bevor sie zu spielen beginnt
    private val ends = ConcurrentLinkedQueue<Pair<String, Long>>()
    private val engines = PiperEngines(store, threads, noise, MAX_ENGINES)
    private val player = Thread({ playLoop() }, "piper-play").apply { isDaemon = true; start() }

    init {
        watcher.scheduleWithFixedDelay({ checkPlayed(); releaseWhenIdle() }, 40, 40, TimeUnit.MILLISECONDS)
    }

    /** Hängt [text] an (oder ersetzt mit [flush] alles Laufende). [onProblem] meldet Ladefehler (Text für die Statuszeile). */
    fun speak(voice: String, text: String, id: String, flush: Boolean, speed: Float, onProblem: (String) -> Unit) =
        speakSegments(listOf(Segment(voice, text)), id, flush, speed, onProblem)

    /** Wie [speak], aber mit mehreren Stücken und Stimmen; die Rückmeldung für [id] kommt erst, wenn das letzte Stück gehört wurde. */
    fun speakSegments(segments: List<Segment>, id: String, flush: Boolean, speed: Float, onProblem: (String) -> Unit) {
        if (flush) stop()
        val job = Job(segments, id, speed, generation)
        worker.execute {
            try {
                run(job)
            } catch (e: Throwable) {
                if (job.generation == generation) {
                    Log.w(TAG, "Piper-Fehler: ${e.message}", e)
                    onProblem("Piper-Stimme: ${e.message ?: e.javaClass.simpleName}")
                    onFailed(job.id)
                }
            }
        }
    }

    /** Bricht Erzeugung und Wiedergabe ab. Offene Aufträge werden nicht mehr gemeldet. */
    fun stop() {
        synchronized(lock) {
            generation++
            ends.clear()
            queue.clear()
            queuedFrames = 0
            val t = track
            if (t != null && head(t) < written) { // noch Ton in der Spur: stumm, bis er durch ist
                runCatching { t.setVolume(0f) }
                mutedUntil = written
            }
            lock.notifyAll()
        }
    }

    fun release() {
        stop()
        released = true
        synchronized(lock) { dropTrack(); lock.notifyAll() }
        player.interrupt()
        watcher.shutdownNow()
        worker.execute { engines.release() }
        worker.shutdown()
    }

    /** Erzeugt Audio ohne es abzuspielen (für Tests): Samples und Abtastrate, oder null bei unvollständiger Stimme. */
    fun render(voice: String, text: String, speed: Float = 1f): Pair<FloatArray, Int>? = engines.render(voice, text, speed)

    private fun run(job: Job) {
        for (segment in job.segments) {
            if (job.generation != generation) return
            val tts = engines.engineFor(segment.voice) ?: throw IllegalStateException(engines.problem(segment.voice))
            if (job.generation != generation) return
            val rate = tts.sampleRate()
            // Ein ausdrückliches Objekt statt einer Lambda: der native Code ruft invoke([F)Ljava/lang/Integer; auf, und diese Signatur
            // gibt es nach dem Umbau der Lambdas durch D8 nur bei einer echten Klasse (sonst Absturz mit NoSuchMethodError).
            val callback = object : (FloatArray) -> Int {
                override fun invoke(samples: FloatArray): Int {
                    if (job.generation != generation) return 0
                    val out = if (rate == OUT_RATE) samples.copyOf() else AudioMath.resample(samples, rate, OUT_RATE) // andere Stimme, andere Rate
                    return if (enqueue(Chunk(out, null, job.generation))) 1 else 0
                }
            }
            tts.generateWithCallback(segment.text, sid = PiperNames.speakerOf(segment.voice), speed = job.speed, callback = callback)
        }
        enqueue(Chunk(null, job.id, job.generation))
    }

    /** Legt [chunk] in die Warteschlange; wartet, solange schon [MAX_QUEUED_SECONDS] vorliegen. false = Auftrag abgebrochen. */
    private fun enqueue(chunk: Chunk): Boolean = synchronized(lock) {
        while (chunk.generation == generation && !released && queuedFrames > MAX_QUEUED_SECONDS * OUT_RATE) lock.wait(100)
        if (chunk.generation != generation || released) return false
        queue.addLast(chunk)
        queuedFrames += chunk.samples?.size ?: 0
        lock.notifyAll()
        true
    }

    /** Abspielfaden: nimmt Stücke aus der Warteschlange und schreibt sie, höchstens [AHEAD_SECONDS] vor dem Abspielkopf. */
    private fun playLoop() {
        try {
            while (!released) {
                val chunk = synchronized(lock) {
                    while (queue.isEmpty() && !released) lock.wait(200)
                    if (released) return
                    queue.peekFirst()
                }
                val samples = chunk.samples
                if (samples == null) { // Ende eines Auftrags: gehört, wenn der Kopf hier ist
                    synchronized(lock) {
                        if (queue.peekFirst() === chunk) queue.pollFirst()
                        if (chunk.generation == generation) {
                            ends.add(chunk.endOf!! to written)
                            if (track == null) watcher.execute { checkPlayed() } // nichts erzeugt (z. B. nur Satzzeichen)
                        }
                    }
                    continue
                }
                var off = 0
                while (off < samples.size) {
                    val n = synchronized(lock) {
                        if (chunk.generation != generation || released) return@synchronized -1
                        val t = trackFor()
                        val h = head(t)
                        if (mutedUntil >= 0) {
                            if (h < mutedUntil) return@synchronized 0 // Rest des abgebrochenen Auftrags läuft noch (stumm)
                            runCatching { t.setVolume(volume()) }
                            mutedUntil = -1
                        }
                        // mindestens die Puffergröße: eine Stream-Spur beginnt erst zu spielen, wenn ihr Puffer (bzw. die Startschwelle) gefüllt ist
                        val ahead = maxOf((AHEAD_SECONDS * OUT_RATE).toLong(), startFrames.toLong())
                        val room = (ahead - (written - h)).coerceAtMost((samples.size - off).toLong()).toInt()
                        if (room <= 0) return@synchronized 0
                        val w = try { t.write(samples, off, room, AudioTrack.WRITE_NON_BLOCKING) } catch (_: IllegalStateException) { -1 }
                        if (w > 0) { written += w; lastActivity = System.currentTimeMillis() }
                        w
                    }
                    if (n < 0) break
                    off += n
                    if (n == 0) Thread.sleep(10)
                }
                synchronized(lock) {
                    if (queue.peekFirst() === chunk) { queue.pollFirst(); queuedFrames -= samples.size }
                    lock.notifyAll()
                }
            }
        } catch (_: InterruptedException) {
        }
    }

    /** Abspielposition in Frames. */
    private fun head(t: AudioTrack): Long = runCatching { t.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)

    /** Muss unter [lock] aufgerufen werden. */
    private fun trackFor(): AudioTrack {
        track?.let { return it }
        val minBytes = AudioTrack.getMinBufferSize(OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(OUT_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setBufferSizeInBytes(minBytes) // klein: gefüllt wird nur AHEAD_SECONDS (bzw. der Puffer)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        startFrames = t.bufferSizeInFrames
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            runCatching { t.startThresholdInFrames = minOf(t.bufferSizeInFrames, (0.1 * OUT_RATE).toInt()) }
            startFrames = runCatching { t.startThresholdInFrames }.getOrDefault(startFrames)
        }
        Log.i(TAG, "Spur angelegt: Puffer ${t.bufferSizeInFrames} Frames, Start ab $startFrames")
        t.setVolume(volume())
        t.play()
        track = t
        written = 0
        mutedUntil = -1
        lastActivity = System.currentTimeMillis()
        return t
    }

    /** Muss unter [lock] aufgerufen werden. */
    private fun dropTrack() {
        track?.let { runCatching { it.release() } }
        track = null
        written = 0
        mutedUntil = -1
    }

    /** Gibt die Spur nach längerer Ruhe frei (nichts in der Warteschlange, alles gespielt). */
    private fun releaseWhenIdle() {
        synchronized(lock) {
            val t = track ?: return
            if (queue.isEmpty() && ends.isEmpty() && head(t) >= written && System.currentTimeMillis() - lastActivity > IDLE_RELEASE_MS) dropTrack()
        }
    }

    /** Meldet Aufträge, deren Audio bis zum Ende abgespielt wurde. */
    private fun checkPlayed() {
        val t = synchronized(lock) { track }
        val head = if (t != null) head(t) else Long.MAX_VALUE
        while (true) {
            val next = ends.peek() ?: return
            if (t != null && next.second > head) return
            if (ends.remove(next)) onDone(next.first)
        }
    }

    companion object {
        private const val TAG = "AiChatPiper"

        /** Erzähler, männliche und weibliche Stimme gleichzeitig geladen. */
        const val MAX_ENGINES = PiperEngines.MAX_ENGINES

        /** Abtastrate des AudioTrack; Stimmen mit anderer Rate (low/x_low: 16 kHz) werden angeglichen. */
        const val OUT_RATE = 22050

        /** So viel Ton steht höchstens in der Spur (= Verzögerung nach einem Abbruch). */
        private const val AHEAD_SECONDS = 0.3

        /** So viel erzeugter Ton wartet höchstens in der Warteschlange (Speicher: 88 KB je Sekunde). */
        private const val MAX_QUEUED_SECONDS = 30

        /** Nach so langer Ruhe wird die Spur freigegeben (eine neue Spur gleich nach einer freigegebenen blieb auf dem OnePlus stumm). */
        private const val IDLE_RELEASE_MS = 30_000L

        /** Vorgabewerte von Piper/sherpa-onnx für noise_scale und noise_scale_w. */
        val DEFAULT_NOISE = 0.667f to 0.8f
    }
}
