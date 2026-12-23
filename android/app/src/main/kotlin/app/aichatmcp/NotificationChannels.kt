package app.aichatmcp

import android.app.NotificationChannel
import android.app.NotificationManager

/**
 * Kanal für Meldungen, die nicht als Zahl am App-Symbol zählen (Downloads, Hörbuch, Tagesupdate …): Dort stehen nur ungelesene Nachrichten der Companions.
 * Bei einem bestehenden Kanal lässt sich das nicht mehr ändern, deshalb neue Kennungen; der [old] Kanal entfällt, seine Wichtigkeit (auch „aus“) gilt weiter.
 */
fun NotificationManager.channelWithoutBadge(old: String, id: String, name: String, importance: Int) {
    val before = getNotificationChannel(old)
    createNotificationChannel(NotificationChannel(id, name, before?.importance ?: importance).apply { setShowBadge(false) })
    if (before != null) deleteNotificationChannel(old)
}
