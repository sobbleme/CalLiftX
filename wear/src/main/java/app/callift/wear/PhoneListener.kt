package app.callift.wear

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService

/** Rest timer state shared by the service, the notification and the screen. */
object RestState {
    var end = 0L
    var label = ""
    var onChange: (() -> Unit)? = null

    fun sendDone(c: Context) {
        Wearable.getNodeClient(c).connectedNodes.addOnSuccessListener { nodes ->
            nodes.forEach { n -> Wearable.getMessageClient(c).sendMessage(n.id, "/callift/done", ByteArray(0)) }
        }
    }

    /** Ongoing countdown notification with a "Set done" action, so it works without opening the app. */
    fun notify(c: Context) {
        val nm = NotificationManagerCompat.from(c)
        if (end <= System.currentTimeMillis()) { nm.cancel(7); return }
        if (!nm.areNotificationsEnabled()) return
        c.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("rest", "Rest timer", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val done = PendingIntent.getBroadcast(c, 2, Intent(c, DoneReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(c, "rest")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(label.ifEmpty { "Rest" })
            .setUsesChronometer(true).setChronometerCountDown(true).setWhen(end)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Set done ✓", done)
            .build()
        runCatching { nm.notify(7, n) }
    }
}

class PhoneListener : WearableListenerService() {
    override fun onMessageReceived(e: MessageEvent) {
        if (e.path != "/callift/rest") return
        val parts = String(e.data).split("|", limit = 2)
        RestState.end = parts.getOrNull(0)?.toLongOrNull() ?: 0
        RestState.label = parts.getOrNull(1) ?: ""
        RestState.notify(this)
        RestState.onChange?.invoke()
    }
}

class DoneReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        RestState.sendDone(c)
        RestState.end = 0; RestState.notify(c); RestState.onChange?.invoke()
    }
}
