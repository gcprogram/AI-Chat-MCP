package app.aichatmcp.audiobook

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.aichatmcp.MainActivity
import app.aichatmcp.ui.tNow

/**
 * Hält die App wach, solange ein MP3-Hörbuch entsteht, und zeigt den Fortschritt (Kapitel, Prozent, Restzeit) mit einem Knopf „Anhalten“.
 * Der Dienst rechnet nichts selbst; [AudiobookExport] startet, aktualisiert und beendet ihn.
 */
class AudiobookService : Service() {
    private var lock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            AudiobookExport.existing()?.cancel()
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        runCatching { startForeground(NOTIFICATION_ID, notification(this), type) }
        if (lock == null) {
            val pm = getSystemService(PowerManager::class.java)
            // Ein Buch kann viele Stunden dauern; die Grenze gibt die Sperre frei, falls der Dienst nie beendet würde
            lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aichat:audiobook").apply { acquire(12 * 60 * 60 * 1000L) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { lock?.takeIf { it.isHeld }?.release() }
        lock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "audiobook"
        private const val NOTIFICATION_ID = 4715
        private const val ACTION_STOP = "app.aichatmcp.audiobook.STOP"

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, AudiobookService::class.java)) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, AudiobookService::class.java)) }
        }

        /** Aktualisiert die Benachrichtigung (der Dienst läuft schon). */
        fun update(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (AudiobookExport.existing()?.running == true) runCatching { nm.notify(NOTIFICATION_ID, notification(context)) }
        }

        private fun notification(context: Context): Notification {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, tNow("MP3 audiobook", "MP3-Hörbuch"), NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val stop = PendingIntent.getService(
                context, 1, Intent(context, AudiobookService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val export = AudiobookExport.existing()
            val p = export?.progress
            val text = if (p == null) tNow("Preparing…", "Vorbereitung…") else
                tNow("Chapter ${p.chapter} of ${p.chapters}: ${p.chapterTitle}", "Kapitel ${p.chapter} von ${p.chapters}: ${p.chapterTitle}") +
                    (export.remainingSeconds.takeIf { it >= 0 }?.let { " · " + tNow("about ${duration(it)} left", "noch etwa ${duration(it)}") } ?: "")
            return NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(tNow("Writing MP3 audiobook", "MP3-Hörbuch entsteht"))
                .setContentText(text)
                .setProgress(1000, ((p?.fraction ?: 0f) * 1000).toInt(), p == null)
                .addAction(0, tNow("Stop", "Anhalten"), stop)
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS).build()
        }

        /** "1 h 05 min", "12 min", "40 s". */
        fun duration(seconds: Long): String = when {
            seconds >= 3600 -> "${seconds / 3600} h ${"%02d".format((seconds % 3600) / 60)} min"
            seconds >= 60 -> "${(seconds + 30) / 60} min"
            else -> "$seconds s"
        }
    }
}
