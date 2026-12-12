package app.aichatmcp

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.aichatmcp.core.PiperStore
import app.aichatmcp.speech.PiperSpeaker
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * „Anhören“ zweimal hintereinander (Einstellungen → Standardstimmen): Jeder Auftrag muss bis zum Ende gespielt werden, auch wenn derselbe Satz mit
 * derselben, schon geladenen Stimme gleich danach oder mitten im ersten noch einmal kommt. Fast stumm (0,02). Braucht Stimmen in `files/piper`.
 */
@RunWith(AndroidJUnit4::class)
class PiperRepeatOnDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = PiperStore(File(context.filesDir, "piper"))
    private val sample = "Hallo, so klingt meine Stimme."

    @Test
    fun sameVoiceTwiceIsPlayedBothTimes() {
        val voices = store.list().filter { it.language == "de" }.ifEmpty { store.list() }
        if (voices.isEmpty()) { Log.i(TAG, "Keine Piper-Stimme: übersprungen"); return }
        val latches = ConcurrentHashMap<String, CountDownLatch>()
        val doneAt = ConcurrentHashMap<String, Long>()
        val speaker = PiperSpeaker(store, { 4 }, { id -> doneAt[id] = System.nanoTime(); latches[id]?.countDown() }, { id -> Log.w(TAG, "fehlgeschlagen: $id") }, { VOLUME })
        fun say(voice: String, id: String): Long {
            latches[id] = CountDownLatch(1)
            val start = System.nanoTime()
            speaker.speak(voice, sample, id, true, 1.2f) { Log.w(TAG, it) }
            return start
        }
        fun heard(id: String, start: Long): Double {
            assertTrue("Keine Rückmeldung für $id", latches[id]!!.await(20, TimeUnit.SECONDS))
            return (doneAt[id]!! - start) / 1e9
        }
        try {
            for (v in voices) {
                // erstes Mal (Stimme wird geladen), dann gleich noch einmal, dann ein drittes Mal mitten im vierten
                val a = heard("${v.name}-1", say(v.name, "${v.name}-1"))
                val b = heard("${v.name}-2", say(v.name, "${v.name}-2"))
                say(v.name, "${v.name}-3")
                Thread.sleep(400)
                val d = heard("${v.name}-4", say(v.name, "${v.name}-4"))
                Log.i(TAG, "%s: 1. %.2f s, 2. %.2f s, 4. (unterbrochen) %.2f s".format(v.name, a, b, d))
                assertTrue("${v.name}: zweites Mal zu kurz ($b s): nichts gespielt", b > 1.0)
                assertTrue("${v.name}: nach Unterbrechung zu kurz ($d s): nichts gespielt", d > 1.0)
            }
        } finally {
            speaker.release()
        }
    }

    companion object {
        private const val TAG = "AiChatPiper"

        // sehr leise statt stumm: OnePlus hält eine Spur mit Lautstärke 0 offenbar an (die Abspielposition läuft dann nicht weiter)
        private const val VOLUME = 0.02f
    }
}
