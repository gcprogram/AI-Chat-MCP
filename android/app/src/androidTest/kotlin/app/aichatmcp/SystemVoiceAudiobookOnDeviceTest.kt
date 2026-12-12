package app.aichatmcp

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.aichatmcp.audiobook.SystemVoiceRenderer
import app.aichatmcp.core.AudioChapter
import app.aichatmcp.core.AudiobookJob
import app.aichatmcp.core.AudiobookVoices
import app.aichatmcp.core.AudiobookWriter
import app.aichatmcp.core.BookMeta
import app.aichatmcp.core.DirStore
import app.aichatmcp.core.PiperPick
import app.aichatmcp.core.PiperStore
import app.aichatmcp.core.VoiceRenderer
import app.aichatmcp.speech.PiperEngines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Hörbuch mit Systemstimmen (Android-Sprachausgabe, synthesizeToFile) auf dem Gerät: Ton kommt an, Stimmen wechseln je Rolle, gemischt mit Piper.
 * Die MP3-Dateien bleiben in `files/audiobook-test` (zum Anhören/Prüfen per `run-as … cat`). Log-Tag: AiChatAudiobook.
 */
@RunWith(AndroidJUnit4::class)
class SystemVoiceAudiobookOnDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun systemVoicesRenderAndMixWithPiper() {
        val system = SystemVoiceRenderer(context, "de-DE")
        val engines = PiperEngines(PiperStore(File(context.filesDir, "piper")), { 4 }, { 0.667f to 0.8f })
        try {
            assertEquals(null, system.problem())
            val (samples, rate) = system.render(PiperPick.SYSTEM, "Hallo, so klingt die Systemstimme.", 1f) ?: error("kein Ton von der Systemstimme")
            val seconds = samples.size / rate.toDouble()
            Log.i(TAG, "Systemstimme Standard: %.2f s bei %d Hz, Spitze %.2f".format(seconds, rate, samples.maxOf { kotlin.math.abs(it) }))
            assertTrue("zu kurz: $seconds s", seconds > 1.0)
            assertTrue("stumm", samples.maxOf { kotlin.math.abs(it) } > 0.05f)

            // eine benannte Stimme (die erste installierte deutsche), sonst Standard
            val tts = android.speech.tts.TextToSpeech(context) {}
            Thread.sleep(1500)
            val named = tts.voices.orEmpty().filter { it.locale.language == "de" && "notInstalled" !in it.features && !it.isNetworkConnectionRequired && !it.name.endsWith("-language") }
                .map { it.name }.sorted()
            tts.shutdown()
            Log.i(TAG, "Deutsche Systemstimmen offline: $named")
            val male = named.firstOrNull()?.let { PiperPick.SYSTEM + it } ?: PiperPick.SYSTEM
            val piper = PiperStore(File(context.filesDir, "piper")).list().firstOrNull { it.language == "de" }?.name
            val female = piper ?: PiperPick.SYSTEM
            val renderer = VoiceRenderer { v, t, s -> if (PiperPick.isSystem(v)) system.render(v, t, s) else engines.render(v, t, s) }
            val out = File(context.filesDir, "audiobook-test").apply { deleteRecursively(); mkdirs() }
            val job = AudiobookJob(
                BookMeta("Systemprobe", "Testautor"),
                listOf(AudioChapter(1, "Kapitel 1", listOf("Kapitel 1", "„Komm mit“, sagte er. „Gern“, sagte sie. Dann gingen beide zum Hafen."))),
                AudiobookVoices(PiperPick.SYSTEM, male, female), "de-DE", dialogue = true,
            )
            val started = System.currentTimeMillis()
            val files = AudiobookWriter(renderer, DirStore(out)).write(job)
            val mp3 = File(out, files.single())
            Log.i(TAG, "MP3 ${mp3.name}: ${mp3.length()} Bytes in ${System.currentTimeMillis() - started} ms; Stimmen: ${job.voices.describe(true)}")
            assertTrue(mp3.length() > 10_000)
        } finally {
            system.release()
            engines.release()
        }
    }

    companion object {
        private const val TAG = "AiChatAudiobook"
    }
}
