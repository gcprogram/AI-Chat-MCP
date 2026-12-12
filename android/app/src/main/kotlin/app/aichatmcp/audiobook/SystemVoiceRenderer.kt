package app.aichatmcp.audiobook

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import app.aichatmcp.core.PiperPick
import app.aichatmcp.core.Speech
import app.aichatmcp.core.VoiceRenderer
import app.aichatmcp.core.Wav
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Systemstimmen (Android-Sprachausgabe) fürs Hörbuch: Jedes Stück wird mit `synthesizeToFile` in eine WAV-Datei gesprochen und gelesen.
 * Anders als beim Vorlesen lässt sich die Stimme dabei für jedes Stück wechseln (Erzähler, Männer, Frauen). Eine eigene [TextToSpeech]-Instanz,
 * damit das Vorlesen daneben ungestört bleibt. Blockiert; nur auf einem Hintergrundfaden aufrufen. Kennung: `system:Name` (leer = Standardstimme).
 */
class SystemVoiceRenderer(context: Context, private val languageTag: String) : VoiceRenderer {
    private val dir = File(context.cacheDir, "audiobook-tts").apply { mkdirs() }
    private val waits = ConcurrentHashMap<String, CountDownLatch>()
    private val errors = ConcurrentHashMap<String, Int>()
    @Volatile private var ready = false
    private val tts: TextToSpeech
    private var counter = 0

    init {
        val init = CountDownLatch(1)
        tts = TextToSpeech(context.applicationContext) { status -> ready = status == TextToSpeech.SUCCESS; init.countDown() }
        init.await(15, TimeUnit.SECONDS)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {}
            override fun onDone(utteranceId: String) { waits[utteranceId]?.countDown() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) { errors[utteranceId] = -1; waits[utteranceId]?.countDown() }
            override fun onError(utteranceId: String, errorCode: Int) { errors[utteranceId] = errorCode; waits[utteranceId]?.countDown() }
        })
    }

    /** Fehlertext, wenn die Sprachausgabe nicht bereitsteht, sonst null. */
    fun problem(): String? = if (ready) null else "Die Sprachausgabe des Systems startet nicht."

    override fun render(voice: String, text: String, speed: Float): Pair<FloatArray, Int>? {
        if (!ready) return null
        val locale = Locale.forLanguageTag(languageTag)
        tts.setLanguage(locale)
        val name = voice.removePrefix(PiperPick.SYSTEM)
        if (name.isNotEmpty()) {
            val chosen = tts.voices.orEmpty().firstOrNull { it.name == name && "notInstalled" !in it.features }
            if (chosen != null) tts.setVoice(chosen) else Log.w(TAG, "Systemstimme '$name' nicht gefunden, Standardstimme von $languageTag")
        }
        tts.setSpeechRate(speed)
        // lange Absätze in Stücke unter der Höchstlänge der Sprachausgabe teilen
        val max = (TextToSpeech.getMaxSpeechInputLength() - 100).coerceAtLeast(500)
        val parts = Speech.chunks(text, max)
        var rate = 0
        val all = ArrayList<FloatArray>()
        for (part in parts) {
            val (samples, r) = speakToFile(part) ?: return null
            if (rate != 0 && r != rate) return null // sollte nicht vorkommen: gleiche Stimme, gleiche Rate
            rate = r
            all += samples
        }
        if (all.isEmpty()) return FloatArray(0) to 22050
        val out = FloatArray(all.sumOf { it.size })
        var pos = 0
        for (a in all) { a.copyInto(out, pos); pos += a.size }
        return out to rate
    }

    private fun speakToFile(text: String): Pair<FloatArray, Int>? {
        val id = "ab-${counter++}"
        val file = File(dir, "$id.wav")
        val latch = CountDownLatch(1)
        waits[id] = latch
        try {
            if (tts.synthesizeToFile(text, Bundle(), file, id) != TextToSpeech.SUCCESS) return null
            // großzügig: eine Netzwerkstimme kann langsam sein
            if (!latch.await(60L + text.length / 10, TimeUnit.SECONDS)) { Log.w(TAG, "Systemstimme: keine Antwort für $id"); return null }
            errors.remove(id)?.let { Log.w(TAG, "Systemstimme: Fehler $it bei $id"); return null }
            return Wav.decode(file.readBytes())
        } finally {
            waits.remove(id)
            file.delete()
        }
    }

    fun release() {
        runCatching { tts.stop(); tts.shutdown() }
        dir.listFiles()?.forEach { it.delete() }
    }

    companion object {
        private const val TAG = "AiChatAudiobook"
    }
}
