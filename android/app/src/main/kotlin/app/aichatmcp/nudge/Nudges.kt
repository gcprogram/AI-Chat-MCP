package app.aichatmcp.nudge

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import app.aichatmcp.MainActivity
import app.aichatmcp.core.BACKEND_LOCAL
import app.aichatmcp.core.CancelToken
import app.aichatmcp.core.Config
import app.aichatmcp.core.Nudge
import app.aichatmcp.core.NudgeBook
import app.aichatmcp.core.NudgeState
import app.aichatmcp.core.Persona
import app.aichatmcp.core.Providers
import app.aichatmcp.core.StreamEvent
import app.aichatmcp.core.ThinkSplitter
import app.aichatmcp.openStorage
import app.aichatmcp.reminder.DailyReminder
import app.aichatmcp.ui.tNow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.ZoneId

/**
 * „Nudge me“ auf dem Gerät: Stand (`files/nudge.json`), Alarm und Benachrichtigung; die Regeln stehen in [Nudge].
 *
 * Ein einziger, absichtlich nicht exakter Alarm gilt dem Companion, der als Nächster dran ist (wie [DailyReminder]). Er startet einen [NudgeJob], der den Text
 * vom Server-Modell holt. Die Nachricht kommt nicht direkt in die Chat-Datei, sondern in einen Eingang: Den laufenden Chat hält das ViewModel im Speicher
 * und würde eine von außen geänderte Datei überschreiben. Es holt den Eingang ab, sobald der Companion offen ist ([take]).
 */
object Nudges {
    const val EXTRA_PERSONA = "open_persona"
    private const val CHANNEL = "nudges"
    private const val REQUEST_ALARM = 21
    private const val NOTIFICATION_BASE = 480_000
    private const val TAG = "AiChat"

    private val arrivals = MutableSharedFlow<String>(extraBufferCapacity = 16)

    /** Kennung des Companions, für den gerade eine Nachricht eingetroffen ist. */
    val arrived = arrivals.asSharedFlow()

    /** Ist die App gerade zu sehen, darin die Chat-Seite, und wessen Chat ist offen? Dann genügt die Nachricht im Chat. */
    @Volatile var appVisible = false
    @Volatile var chatVisible = false
    @Volatile var openPersona = ""

    private fun onScreen(id: String) = appVisible && chatVisible && id.isNotEmpty() && openPersona == id

    private fun file(context: Context) = File(context.filesDir, "nudge.json")

    @Synchronized
    fun load(context: Context): NudgeBook = NudgeBook.fromJson(file(context).takeIf { it.isFile }?.readText())

    @Synchronized
    private fun change(context: Context, action: (NudgeBook) -> NudgeBook) {
        val before = load(context)
        val after = action(before)
        if (after == before) return
        val temp = File(context.filesDir, "nudge.json.tmp")
        temp.writeText(after.toJson())
        if (!temp.renameTo(file(context))) file(context).writeText(after.toJson())
    }

    /** Der Nutzer hat diesem Companion geschrieben: neu zählen, eine alte Benachrichtigung verschwindet. */
    fun userWrote(context: Context, id: String) {
        if (id.isEmpty()) return
        change(context) { it.userWrote(id, System.currentTimeMillis()) }
        dismiss(context, id)
        schedule(context)
    }

    fun forget(context: Context, id: String) {
        change(context) { it.forget(id) }
        dismiss(context, id)
        schedule(context)
    }

    /** Holt die wartenden Nachrichten eines Companions ab (danach gehören sie dem Chat). */
    @Synchronized
    fun take(context: Context, id: String): List<String> {
        val texts = load(context).inbox[id].orEmpty()
        if (texts.isNotEmpty()) change(context) { it.taken(id) }
        return texts
    }

    /** Der offene Chat ist zu sehen: Seine Nachrichten sind gelesen, Benachrichtigung und Zahl am App-Symbol verschwinden. */
    fun markSeen(context: Context) {
        val id = openPersona
        if (!onScreen(id) || id !in load(context).unread) return
        change(context) { it.read(id) }
        dismiss(context, id)
    }

    private fun hoursOf(context: Context): (String) -> Int {
        val personas = openStorage(context).personas
        val known = personas.list().toSet()
        return { id -> if (id in known) personas.load(id).nudgeHours else 0 }
    }

    /** Setzt den Alarm auf den nächsten fälligen Companion oder entfernt ihn. Nach jeder Änderung, nach Neustart und nach einem App-Update aufrufen. */
    fun schedule(context: Context) {
        val pending = PendingIntent.getBroadcast(
            context, REQUEST_ALARM, Intent(context, NudgeReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val alarms = context.getSystemService(AlarmManager::class.java)
        val next = load(context).next(ZoneId.systemDefault(), hoursOf(context))
        if (next == null) {
            alarms.cancel(pending)
            pending.cancel()
            return
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(next.second, System.currentTimeMillis() + 1000), pending)
        Log.i(TAG, "Nudge geplant: ${next.first} um ${java.time.Instant.ofEpochMilli(next.second)}")
    }

    /** Der fällige Companion, falls gerade wirklich einer dran ist. */
    internal fun due(context: Context): String? =
        load(context).next(ZoneId.systemDefault(), hoursOf(context))?.takeIf { it.second <= System.currentTimeMillis() }?.first

    internal suspend fun deliver(context: Context, id: String) {
        val storage = openStorage(context)
        val persona = storage.personas.load(id)
        val state = load(context).states[id] ?: return
        val history = storage.loadChat(id)?.messages.orEmpty()
        if (!Nudge.started(history)) { // Chat gelöscht oder nie begonnen
            change(context) { it.forget(id) }
            return
        }
        val config = storage.loadConfig()
        val attempt = state.count + 1
        val silent = (attempt * persona.nudgeHours).coerceAtLeast(1)
        val fromModel = withTimeoutOrNull(MODEL_TIMEOUT_MS) { ask(config, persona, history, attempt, silent) }.orEmpty()
        val text = fromModel.ifEmpty { Nudge.fallback(persona, config.userName, attempt, id.hashCode().toLong()) }
        // Inzwischen kann der Nutzer geschrieben haben: dann nicht mehr dazwischenreden
        if (load(context).states[id] != state) return
        change(context) { it.nudged(id, text, System.currentTimeMillis(), seen = onScreen(id)) }
        Log.i(TAG, "Nudge ${attempt}/${Nudge.MAX_NUDGES} von $id (${if (fromModel.isEmpty()) "vorbereiteter Satz" else "Modell"})")
        arrivals.tryEmit(id)
        val unread = load(context).unread[id] ?: 0
        if (unread > 0) notify(context, persona, storage.avatarFile(persona), text, unread)
    }

    private const val MODEL_TIMEOUT_MS = 55_000L

    /**
     * Den Text vom Server-Modell holen; leer, wenn keines erreichbar ist. Das Modell auf dem Handy wird im Hintergrund nicht geladen (mehrere GB, Akku).
     * Läuft auf dem eigenen Server gerade ein anderes Modell als eingestellt, antwortet dieses: Ein Nudge soll kein Modell wechseln lassen.
     */
    private suspend fun ask(config: Config, persona: Persona, history: List<app.aichatmcp.core.Message>, attempt: Int, silentHours: Int): String {
        if (config.backend == BACKEND_LOCAL || config.baseUrl.isBlank()) return ""
        val cancel = CancelToken()
        return try { kotlinx.coroutines.coroutineScope {
            // Die Netzabfrage blockiert ihren Thread: Beim Ablauf der Zeit muss die Verbindung getrennt werden, sonst wartet withTimeout auf sie
            val guard = launch { try { kotlinx.coroutines.awaitCancellation() } finally { cancel.stop() } }
            val client = Providers.client(config.baseUrl, config.apiKey, config.caPem)
            val model = client.activeModel() ?: config.model
            val splitter = ThinkSplitter()
            val out = StringBuilder()
            if (model.isNotEmpty()) client.streamChat(model, Nudge.prompt(persona, history, config.userName, attempt, silentHours), 0.9, Nudge.MAX_TOKENS, cancel = cancel).collect { event ->
                if (event is StreamEvent.Content) splitter.feed(event.text).filter { !it.reasoning }.forEach { out.append(it.text) }
            }
            guard.cancel()
            Nudge.clean(out.toString(), persona, config.userName)
        } } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "Nudge ohne Modell: ${e.message}")
            ""
        }
    }

    private fun notificationId(id: String) = NOTIFICATION_BASE + (id.hashCode() and 0xFFFF)

    private fun dismiss(context: Context, id: String) = context.getSystemService(NotificationManager::class.java).cancel(notificationId(id))

    /** Wie eine Chat-Nachricht: Bild und Name des Companions, Antippen öffnet seinen Chat. Auf dem Sperrbildschirm steht nur, wer geschrieben hat.
     * [unread] ist die Zahl der ungelesenen Nachrichten dieses Companions; der Startbildschirm zählt die Benachrichtigungen aller Companions am App-Symbol zusammen
     * (ob als Zahl oder Punkt, entscheiden Launcher und Systemeinstellung). Alle anderen Kanäle der App zählen nicht mit ([channelWithoutBadge]).
     */
    private fun notify(context: Context, p: Persona, avatar: File?, text: String, unread: Int) {
        if (!DailyReminder.canNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, tNow("Companions writing first", "Companions melden sich"), NotificationManager.IMPORTANCE_DEFAULT).apply {
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(true)
            },
        )
        val id = notificationId(p.id)
        val open = PendingIntent.getActivity(
            context, id,
            Intent(context, MainActivity::class.java).putExtra(EXTRA_PERSONA, p.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun builder() = Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle(p.name).setContentIntent(open).setAutoCancel(true)
            .setNumber(unread).setBadgeIconType(Notification.BADGE_ICON_SMALL)
        val hidden = builder().setContentText(tNow("New message", "Neue Nachricht")).build()
        val shown = builder().setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(hidden)
        avatar?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }?.let { shown.setLargeIcon(it) }
        manager.notify(id, shown.build())
    }
}

/** Der Alarm ist da: die Arbeit an den [NudgeJob] geben (ein Empfänger darf nur wenige Sekunden laufen). */
class NudgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, NudgeJob::class.java))
        if (Build.VERSION.SDK_INT >= 31) job.setExpedited(true) else job.setOverrideDeadline(0)
        context.getSystemService(JobScheduler::class.java).schedule(job.build())
    }

    private companion object {
        const val JOB_ID = 4820
    }
}

/** Holt für jeden fälligen Companion einen Text und stellt danach den nächsten Alarm. */
class NudgeJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            try {
                Nudges.due(applicationContext)?.let { Nudges.deliver(applicationContext, it) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AiChat", "Nudge fehlgeschlagen", e)
            }
            Nudges.schedule(applicationContext) // der Nächste (auch ein zweiter, der jetzt schon dran wäre)
            jobFinished(params, false)
        }
        return true
    }

    /** Android bricht ab (Zeitgrenze, Energiesparen): später noch einmal versuchen. */
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }
}
