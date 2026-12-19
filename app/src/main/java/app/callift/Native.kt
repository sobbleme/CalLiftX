package app.callift

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Small native store shared by the timer, reminders, widget and backup. */
object Store {
    private fun sp(c: Context) = c.getSharedPreferences("callift_native", Context.MODE_PRIVATE)
    fun get(c: Context, k: String): String? = sp(c).getString(k, null)
    fun put(c: Context, k: String, v: String?) = sp(c).edit().apply { if (v == null) remove(k) else putString(k, v) }.apply()
    fun data(c: Context): JSONObject = runCatching { JSONObject(get(c, "data") ?: "{}") }.getOrDefault(JSONObject())
}

/** Lets receivers talk to the page while the app is open. */
object Page {
    var activity: WeakReference<MainActivity>? = null
    fun js(code: String) { activity?.get()?.runJs(code) }
}

private fun channels(c: Context) {
    val nm = c.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("rest", "Rest timer", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
    nm.createNotificationChannel(NotificationChannel("rest_done", "Rest finished", NotificationManager.IMPORTANCE_HIGH).apply {
        enableVibration(true); vibrationPattern = longArrayOf(0, 300, 150, 300)
    })
    nm.createNotificationChannel(NotificationChannel("remind", "Reminders", NotificationManager.IMPORTANCE_DEFAULT))
}

private fun openApp(c: Context, req: Int) = PendingIntent.getActivity(
    c, req, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
)

private fun broadcast(c: Context, action: String, req: Int) = PendingIntent.getBroadcast(
    c, req, Intent(c, NativeReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
)

private fun canNotify(c: Context) = NotificationManagerCompat.from(c).areNotificationsEnabled()

/** Rest timer on the lock screen: a live countdown with +15s and Skip, and an alert when it ends. */
object RestTimer {
    private const val ID = 41
    private const val DONE_ID = 42

    fun sync(c: Context, endMs: Long, label: String) {
        val am = c.getSystemService(AlarmManager::class.java)
        val done = broadcast(c, NativeReceiver.REST_DONE, 1)
        am.cancel(done)
        val nm = NotificationManagerCompat.from(c)
        if (endMs <= System.currentTimeMillis()) { nm.cancel(ID); Store.put(c, "restEnd", null); return }
        Store.put(c, "restEnd", endMs.toString()); Store.put(c, "restLabel", label)
        if (!canNotify(c)) return
        channels(c)
        nm.cancel(DONE_ID)
        val n = NotificationCompat.Builder(c, "rest")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Rest · $label")
            .setContentText("Next set when the timer ends")
            .setUsesChronometer(true).setChronometerCountDown(true).setWhen(endMs).setShowWhen(true)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openApp(c, 2))
            .addAction(0, "+15s", broadcast(c, NativeReceiver.REST_ADD, 3))
            .addAction(0, "Skip", broadcast(c, NativeReceiver.REST_SKIP, 4))
            .build()
        runCatching { nm.notify(ID, n) }
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, endMs, done)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, endMs, done)
    }

    fun finished(c: Context) {
        val nm = NotificationManagerCompat.from(c)
        nm.cancel(ID); Store.put(c, "restEnd", null)
        if (!canNotify(c)) return
        channels(c)
        val n = NotificationCompat.Builder(c, "rest_done")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Rest over! 💪").setContentText("Time for your next set of ${Store.get(c, "restLabel") ?: "your exercise"}.")
            .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true).setTimeoutAfter(60_000).setContentIntent(openApp(c, 5)).build()
        runCatching { nm.notify(DONE_ID, n) }
    }
}

/** Daily reminders: workout (on planned days, if not trained yet) and food (if nothing logged). */
object Reminders {
    private fun at(hhmm: String?, def: String): LocalTime = runCatching { LocalTime.parse(hhmm ?: def) }.getOrDefault(LocalTime.parse(def))

    fun schedule(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        val rem = Store.data(c).optJSONObject("rem") ?: JSONObject()
        for ((kind, on, time, req) in listOf(
            Quad("w", rem.optBoolean("w"), at(rem.optString("wt", ""), "17:00"), 10),
            Quad("f", rem.optBoolean("f"), at(rem.optString("ft", ""), "20:30"), 11)
        )) {
            val pi = PendingIntent.getBroadcast(c, req, Intent(c, NativeReceiver::class.java).setAction(NativeReceiver.REMIND).putExtra("kind", kind),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            am.cancel(pi)
            if (!on) continue
            var next = LocalDateTime.of(LocalDate.now(), time)
            if (!next.isAfter(LocalDateTime.now())) next = next.plusDays(1)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), pi)
        }
    }

    fun fire(c: Context, kind: String) {
        val d = Store.data(c)
        val isToday = d.optString("day") == LocalDate.now().toString()
        val dow = LocalDate.now().dayOfWeek.value % 7 // 0 = Sunday, like JavaScript
        val text = when (kind) {
            "w" -> {
                val plan = d.optJSONObject("plan")?.optString(dow.toString(), "") ?: ""
                if (plan.isEmpty() || (isToday && d.optBoolean("trained"))) null else "You planned $plan today. Let's go! 💪"
            }
            else -> if (isToday && d.optBoolean("food")) null else "Haven't logged food today? Tap to add it."
        }
        if (text != null && canNotify(c)) {
            channels(c)
            val n = NotificationCompat.Builder(c, "remind").setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(if (kind == "w") "Workout time" else "Food log").setContentText(text)
                .setAutoCancel(true).setContentIntent(openApp(c, 12)).build()
            runCatching { NotificationManagerCompat.from(c).notify(if (kind == "w") 51 else 52, n) }
        }
        schedule(c)
    }

    private data class Quad(val a: String, val b: Boolean, val c: LocalTime, val d: Int)
}

class NativeReceiver : BroadcastReceiver() {
    companion object {
        const val REST_DONE = "app.callift.REST_DONE"
        const val REST_ADD = "app.callift.REST_ADD"
        const val REST_SKIP = "app.callift.REST_SKIP"
        const val REMIND = "app.callift.REMIND"
    }

    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            REST_DONE -> RestTimer.finished(c)
            REST_ADD -> {
                val end = (Store.get(c, "restEnd")?.toLongOrNull() ?: return) + 15_000
                RestTimer.sync(c, end, Store.get(c, "restLabel") ?: "Rest")
                Page.js("window.onRestAction&&window.onRestAction('add15')")
            }
            REST_SKIP -> { RestTimer.sync(c, 0, ""); Page.js("window.onRestAction&&window.onRestAction('skip')") }
            REMIND -> Reminders.fire(c, i.getStringExtra("kind") ?: "f")
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Reminders.schedule(c)
        }
    }
}

/** Home-screen widget: calories left, protein and streaks. */
class CalLiftWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = paint(c, m, ids)

    companion object {
        fun refresh(c: Context) {
            val m = AppWidgetManager.getInstance(c)
            paint(c, m, m.getAppWidgetIds(ComponentName(c, CalLiftWidget::class.java)))
        }

        private fun paint(c: Context, m: AppWidgetManager, ids: IntArray) {
            if (ids.isEmpty()) return
            val d = Store.data(c)
            val fresh = d.optString("day") == LocalDate.now().toString()
            val v = RemoteViews(c.packageName, R.layout.widget)
            if (d.has("target")) {
                val left = if (fresh) d.optInt("left") else d.optInt("target")
                v.setTextViewText(R.id.w_big, "%,d".format(kotlin.math.abs(left)))
                v.setTextViewText(R.id.w_unit, if (left >= 0) "kcal left" else "kcal over")
                v.setTextViewText(R.id.w_protein, "${if (fresh) d.optInt("protein") else 0} / ${d.optInt("ptarget")} g protein")
                v.setTextViewText(R.id.w_streak, "🔥 ${d.optInt("streak")} days · ${d.optString("rank")}")
            } else {
                v.setTextViewText(R.id.w_big, "—"); v.setTextViewText(R.id.w_unit, "Open CalLift once")
                v.setTextViewText(R.id.w_protein, ""); v.setTextViewText(R.id.w_streak, "")
            }
            v.setOnClickPendingIntent(R.id.w_root, openApp(c, 20))
            m.updateAppWidget(ids, v)
        }
    }
}
