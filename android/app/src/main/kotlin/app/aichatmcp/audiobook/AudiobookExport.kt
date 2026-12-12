package app.aichatmcp.audiobook

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.DocumentsContract
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.aichatmcp.TreeStore
import app.aichatmcp.core.AudiobookCancelled
import app.aichatmcp.core.AudiobookJob
import app.aichatmcp.core.AudiobookNames
import app.aichatmcp.core.AudiobookProgress
import app.aichatmcp.core.AudiobookWriter
import app.aichatmcp.core.FileStore
import app.aichatmcp.core.PiperStore
import app.aichatmcp.core.SafPaths
import app.aichatmcp.core.PiperPick
import app.aichatmcp.core.VoiceRenderer
import app.aichatmcp.speech.PiperEngines
import app.aichatmcp.ui.tNow

/**
 * Schreibt Bücher als MP3-Hörbuch (ein Kapitel je Datei), im Hintergrund und unabhängig vom Vorlesen: eigene Piper-Stimmen, eigener Faden,
 * ein Vordergrunddienst ([AudiobookService]) hält die App wach und zeigt den Fortschritt. Eine Instanz je Prozess ([shared]), damit der
 * Export das Schließen der Oberfläche übersteht. Zustand nur auf dem Hauptthread ändern (Compose liest ihn).
 */
class AudiobookExport private constructor(private val app: Application) {
    var running by mutableStateOf(false)
        private set
    var progress by mutableStateOf<AudiobookProgress?>(null)
        private set

    /** Letzte Meldung (fertig, Fehler, abgebrochen); leer während des Laufs. */
    var message by mutableStateOf("")
        private set

    /** Zielordner für die Anzeige. */
    var folder by mutableStateOf("")
        private set

    /** Rechenzeit je Sekunde Hörzeit (0,3 = dreimal schneller als Sprechen); 0 = noch unbekannt. */
    var factor by mutableStateOf(0.0)
        private set

    /** Geschätzte Restzeit in Sekunden; -1 = unbekannt. */
    var remainingSeconds by mutableStateOf(-1L)
        private set

    @Volatile private var cancel = false
    private val main = Handler(Looper.getMainLooper())

    /**
     * Startet den Export von [job] nach [out]. [background]: läuft neben dem Vorlesen (niedrigere Priorität und weniger Rechenfäden, damit das
     * Vorlesen nicht stockt). Liefert false, wenn schon ein Export läuft.
     */
    fun start(job: AudiobookJob, out: FileStore, folderLabel: String, piper: PiperStore, threads: Int, noise: Pair<Float, Float>, background: Boolean): Boolean {
        if (running) return false
        running = true
        cancel = false
        progress = null
        message = ""
        folder = folderLabel
        factor = 0.0
        remainingSeconds = -1
        startedChars = -1
        AudiobookService.start(app)
        Thread({
            if (background) Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val engines = PiperEngines(piper, { if (background) (threads / 2).coerceAtLeast(1) else threads }, { noise })
            // Systemstimmen nur anlegen, wenn eine gebraucht wird (eigene TextToSpeech-Instanz)
            val usesSystem = listOf(job.voices.narrator, job.voices.male, job.voices.female).any { PiperPick.isSystem(it) }
            val system = if (usesSystem) SystemVoiceRenderer(app, job.languageTag ?: java.util.Locale.getDefault().toLanguageTag()) else null
            val renderer = VoiceRenderer { voice, text, speed ->
                if (PiperPick.isSystem(voice)) system?.render(voice, text, speed) else engines.render(voice, text, speed)
            }
            val started = System.currentTimeMillis()
            var lastPost = 0L
            var result: String
            try {
                system?.problem()?.let { throw IllegalStateException(it) }
                val files = AudiobookWriter(renderer, out).write(job, { p ->
                    val now = System.currentTimeMillis()
                    if (now - lastPost >= 700 || p.fraction >= 1f) {
                        lastPost = now
                        val elapsed = (now - started) / 1000.0
                        // nur die in diesem Lauf geschriebenen Zeichen zählen (übersprungene Kapitel kosteten nichts)
                        val f = if (p.audioSeconds > 5) elapsed / p.audioSeconds else 0.0
                        main.post {
                            progress = p
                            factor = f
                            remainingSeconds = remaining(p, elapsed)
                            AudiobookService.update(app)
                        }
                    }
                }, { cancel })
                result = tNow("MP3 audiobook finished: ${files.size} files in $folderLabel.", "MP3-Hörbuch fertig: ${files.size} Dateien in $folderLabel.")
            } catch (_: AudiobookCancelled) {
                result = tNow("MP3 export stopped. Finished chapters stay; starting again continues with the next one.", "MP3-Export angehalten. Fertige Kapitel bleiben; ein neuer Start macht beim nächsten weiter.")
            } catch (e: Throwable) {
                Log.w(TAG, "Hörbuch-Export fehlgeschlagen", e)
                result = tNow("MP3 export failed: ", "MP3-Export fehlgeschlagen: ") + (e.message ?: e.javaClass.simpleName)
            } finally {
                engines.release()
                system?.release()
            }
            main.post {
                running = false
                message = result
                remainingSeconds = -1
                AudiobookService.stop(app)
            }
        }, "audiobook").apply { isDaemon = true }.start()
        return true
    }

    fun cancel() {
        cancel = true
    }

    private var startedChars = -1L

    private fun remaining(p: AudiobookProgress, elapsedSeconds: Double): Long {
        if (startedChars < 0 || p.doneChars < startedChars) startedChars = p.doneChars
        val doneHere = p.doneChars - startedChars
        if (doneHere <= 500 || elapsedSeconds < 10) return -1
        return ((p.totalChars - p.doneChars) * elapsedSeconds / doneHere).toLong()
    }

    companion object {
        private const val TAG = "AiChatAudiobook"

        @Volatile private var instance: AudiobookExport? = null

        fun shared(app: Application): AudiobookExport = instance ?: synchronized(this) { instance ?: AudiobookExport(app).also { instance = it } }

        /** Nur wenn es die Instanz schon gibt (für den Dienst). */
        fun existing(): AudiobookExport? = instance

        /**
         * Der Ordner „Autor - Titel“ neben dem Dokument [docUri], wenn die App für den Ordner des Dokuments (oder einen darüber) eine dauerhafte
         * Schreibfreigabe hat; sonst null (dann fragt die Oberfläche einmal nach dem Ordner). [tree]: der gerade gewählte Ordner; liegt das
         * Dokument nicht darin, kommt das Hörbuch direkt in diesen Ordner.
         */
        fun folderFor(context: Context, docUri: String, folderName: String, tree: Uri? = null): Pair<FileStore, String>? {
            val doc = runCatching { Uri.parse(docUri) }.getOrNull()
            val docId = doc?.takeIf { runCatching { DocumentsContract.isDocumentUri(context, it) }.getOrDefault(false) }
                ?.let { runCatching { DocumentsContract.getDocumentId(it) }.getOrNull() }
            val grants = context.contentResolver.persistedUriPermissions.filter { it.isWritePermission && runCatching { DocumentsContract.getTreeDocumentId(it.uri) }.isSuccess }
            val candidates = (listOfNotNull(tree) + grants.map { it.uri }).distinct()
            if (docId != null && doc != null) {
                for (t in candidates) {
                    if (t.authority != doc.authority) continue
                    val treeId = DocumentsContract.getTreeDocumentId(t)
                    val path = SafPaths.relativeDir(docId, treeId) ?: continue
                    var store: FileStore? = TreeStore(context, t)
                    for (segment in path) store = store?.sub(segment, create = false)
                    val target = store?.sub(folderName, create = true) ?: continue
                    return target to target.label
                }
            }
            // Dokument nicht in einem freigegebenen Ordner (z. B. aus „Downloads“ mit eigener Kennung): der gewählte Ordner selbst
            if (tree != null) {
                val target = TreeStore(context, tree).sub(folderName, create = true) ?: return null
                return target to target.label
            }
            return null
        }

        fun folderName(meta: app.aichatmcp.core.BookMeta) = AudiobookNames.folder(meta)
    }
}
