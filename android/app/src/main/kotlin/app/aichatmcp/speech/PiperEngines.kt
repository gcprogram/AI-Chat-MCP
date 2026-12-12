package app.aichatmcp.speech

import android.util.Log
import app.aichatmcp.core.PiperNames
import app.aichatmcp.core.PiperStore
import app.aichatmcp.core.VoiceRenderer
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig

/**
 * Geladene Piper-Stimmen (sherpa-onnx), höchstens [max] auf einmal (die am längsten ungenutzte wird freigegeben). Gemeinsam benutzt vom
 * Vorlesen ([PiperSpeaker]) und vom Hörbuch-Export; jeder hat seine eigene Instanz, weil eine Stimme nicht gleichzeitig von zwei Fäden
 * rechnen darf. Als [VoiceRenderer] erzeugt sie Audio ohne Wiedergabe.
 */
class PiperEngines(
    private val store: PiperStore,
    private val threads: () -> Int,
    /** Schwankung (noise_scale, noise_scale_w); eine Änderung lädt die Stimmen neu. */
    private val noise: () -> Pair<Float, Float>,
    private val max: Int = MAX_ENGINES,
) : VoiceRenderer {
    private val engines = LinkedHashMap<String, OfflineTts>(4, 0.75f, true) // Zugriffsreihenfolge: das am längsten ungenutzte steht vorn
    private var loadedNoise: Pair<Float, Float>? = null

    /** Die Stimme zur Kennung (ein angehängter Sprecher `#4` teilt sich das Modell); null, wenn sie fehlt oder unvollständig ist. */
    fun engineFor(voiceWithSpeaker: String): OfflineTts? = synchronized(engines) {
        val voice = PiperNames.nameOf(voiceWithSpeaker)
        val wanted = noise()
        if (wanted != loadedNoise) { // Schwankung geändert: die Werte stecken in der geladenen Stimme, also neu laden
            releaseAll()
            loadedNoise = wanted
        }
        engines[voice]?.let { return it }
        val files = store.files(voice) ?: return null
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = files.onnx.path, tokens = files.tokens.path, dataDir = files.espeakData.path,
                    noiseScale = wanted.first, noiseScaleW = wanted.second,
                ),
                numThreads = threads().coerceIn(1, 8),
                debug = false,
                provider = "cpu",
            ),
            maxNumSentences = 1,
        )
        val started = System.currentTimeMillis()
        val tts = OfflineTts(config = config)
        Log.i(TAG, "Piper-Stimme '$voice' geladen in ${System.currentTimeMillis() - started} ms, ${tts.sampleRate()} Hz")
        engines[voice] = tts
        while (engines.size > max) {
            val oldest = engines.entries.first()
            runCatching { oldest.value.release() }
            engines.remove(oldest.key)
        }
        tts
    }

    /** Fehlertext zu einer Stimme, die sich nicht laden lässt. */
    fun problem(voice: String): String = store.problem(PiperNames.nameOf(voice)) ?: "Stimme '${PiperNames.nameOf(voice)}' nicht gefunden"

    override fun render(voice: String, text: String, speed: Float): Pair<FloatArray, Int>? {
        val tts = engineFor(voice) ?: return null
        val audio = tts.generate(text, sid = PiperNames.speakerOf(voice), speed = speed)
        return audio.samples to audio.sampleRate
    }

    fun release() = synchronized(engines) { releaseAll() }

    private fun releaseAll() {
        engines.values.forEach { runCatching { it.release() } }
        engines.clear()
    }

    companion object {
        private const val TAG = "AiChatPiper"

        /** Erzähler, männliche und weibliche Stimme gleichzeitig geladen. */
        const val MAX_ENGINES = 3
    }
}
