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

private fun openApp(c: Context, req: Int, tab: String? = null) = PendingIntent.getActivity(
    c, req, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .apply { if (tab != null) putExtra("tab", tab) },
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

/**
 * Daily reminders, Duolingo style: each item has its own time and only fires if that thing
 * isn't done yet today. Messages rotate and get cheekier after a few days away.
 */
object Reminders {
    private data class Kind(val key: String, val timeKey: String, val def: String, val tab: String, val title: String, val req: Int, val id: Int)

    private val KINDS = listOf(
        Kind("w", "wt", "17:00", "lift", "Workout time", 10, 51),
        Kind("f", "ft", "20:30", "day", "Food log", 11, 52),
        Kind("p", "pt", "19:30", "day", "Protein", 13, 53),
        Kind("h", "ht", "15:00", "day", "Water", 14, 54),
        Kind("c", "ct", "18:00", "rank", "Weekly challenges", 15, 55),
        Kind("s", "st", "21:00", "day", "Streak", 16, 56),
    )

    private val LINES = mapOf(
        "w" to listOf(
            "🥊 %s is on today's card, pal! Them weights ain't gonna lift themselves.",
            "🎺 Ding ding! Round one: %s. Lace up!",
            "💪 Your muscles sent a telegram: \"Where's %s?\"",
            "🏋️ The barbell's been waitin' all day for %s. Don't stand it up!",
            "⭐ Stars and EXP are on the line. %s, let's go!"
        ),
        "f" to listOf(
            "🍽️ Your belly's got a story to tell. Log it before bedtime!",
            "📝 Psst! Today's food log is lookin' mighty empty.",
            "🥪 What'd you munch today? Two taps and you're done.",
            "🎩 A gentleman logs his supper. So does a lady. Tap here!"
        ),
        "p" to listOf(
            "🥚 %s g of protein still to go. Your muscles are hungry!",
            "🍗 Protein check! %s g left. A shake would do the trick.",
            "💪 Gains need fuel: %s g of protein to hit your goal."
        ),
        "h" to listOf(
            "💧 Glug glug! You're %s ml behind on water.",
            "🚰 Even cartoon heroes need water. %s ml to go!",
            "🥤 Your water bottle's feelin' lonely. %s ml left today."
        ),
        "c" to listOf(
            "🎯 %s weekly challenge(s) left, and the week ends Sunday. Stars are waitin'!",
            "⭐ Don't leave Stars on the table! %s challenge(s) to finish this week.",
            "🎯 Tick tock! %s challenge(s) left before Monday resets 'em."
        ),
        "s" to listOf(
            "🔥 Your %s-day streak is hangin' by a thread! Log something today.",
            "😱 Yikes! That %s-day streak ends at midnight unless you log food.",
            "🔥 Don't let the %s-day flame go out, champ!"
        ),
    )

    private val AWAY = listOf(
        "👀 We haven't seen you in %s days... The dumbbells are gettin' dusty!",
        "🎻 Cue the sad violin. It's been %s days. Come back, champ!",
        "🥊 %s days off? Even the boss is laughin'. Show 'em who's boss!"
    )

    private fun at(hhmm: String?, def: String): LocalTime = runCatching { LocalTime.parse(hhmm ?: def) }.getOrDefault(LocalTime.parse(def))

    private fun intent(c: Context, k: Kind) = PendingIntent.getBroadcast(
        c, k.req, Intent(c, NativeReceiver::class.java).setAction(NativeReceiver.REMIND).putExtra("kind", k.key),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun schedule(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        val rem = Store.data(c).optJSONObject("rem") ?: JSONObject()
        for (k in KINDS) {
            val pi = intent(c, k)
            am.cancel(pi)
            if (!rem.optBoolean(k.key)) continue
            var next = LocalDateTime.of(LocalDate.now(), at(rem.optString(k.timeKey, ""), k.def))
            if (!next.isAfter(LocalDateTime.now())) next = next.plusDays(1)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), pi)
        }
    }

    /** The nudge text, or null when it's already done today (smart timing). */
    private fun text(c: Context, key: String): String? {
        val d = Store.data(c)
        val now = LocalDate.now()
        val fresh = d.optString("day") == now.toString()
        val dow = now.dayOfWeek.value % 7 // 0 = Sunday, like JavaScript
        val pick = { list: List<String>, arg: Any? -> list[(now.dayOfYear + key.hashCode()).mod(list.size)].format(arg) }
        val away = runCatching { java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(d.optString("last")), now) }.getOrDefault(0L)
        val lines = LINES.getValue(key)
        return when (key) {
            "w" -> {
                val plan = d.optJSONObject("plan")?.optString(dow.toString(), "") ?: ""
                when {
                    plan.isEmpty() || (fresh && d.optBoolean("trained")) -> null
                    away >= 3 -> pick(AWAY, away)
                    else -> pick(lines, plan)
                }
            }
            "f" -> if (fresh && d.optBoolean("food")) null else if (away >= 3) pick(AWAY, away) else pick(lines, null)
            "p" -> {
                val goal = d.optInt("ptarget"); val got = if (fresh) d.optInt("protein") else 0
                if (goal <= 0 || got >= goal * 0.9 || !(fresh && d.optBoolean("food"))) null else pick(lines, goal - got)
            }
            "h" -> {
                val goal = d.optInt("wgoal"); val got = if (fresh) d.optInt("water") else 0
                if (goal <= 0 || got >= goal * 0.75) null else pick(lines, goal - got)
            }
            "c" -> {
                if (dow != 5 && dow != 6 && dow != 0) null // Friday to Sunday only
                else {
                    val monday = now.minusDays(((now.dayOfWeek.value + 6) % 7).toLong()).toString()
                    val left = if (d.optString("chWeek") == monday) d.optInt("chLeft") else 3
                    if (left <= 0) null else pick(lines, left)
                }
            }
            "s" -> {
                val st = d.optInt("streak")
                if (st <= 0 || (fresh && d.optBoolean("safe")) || away >= 2) null else pick(lines, st)
            }
            else -> null
        }
    }

    fun fire(c: Context, key: String) {
        val k = KINDS.firstOrNull { it.key == key }
        val text = if (k != null) text(c, key) else null
        if (k != null && text != null && canNotify(c)) {
            channels(c)
            val n = NotificationCompat.Builder(c, "remind").setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(k.title).setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true).setContentIntent(openApp(c, 60 + k.req, k.tab)).build()
            runCatching { NotificationManagerCompat.from(c).notify(k.id, n) }
        }
        schedule(c)
    }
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
