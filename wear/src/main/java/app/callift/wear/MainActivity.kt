package app.callift.wear

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private var timer: CountDownTimer? = null
    private var left = 0L
    private lateinit var label: TextView
    private lateinit var title: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(0xFF1A1410.toInt())
        }
        title = TextView(this).apply { textSize = 13f; setTextColor(0xFFF2B33D.toInt()); gravity = Gravity.CENTER }
        label = TextView(this).apply { textSize = 40f; setTextColor(0xFFF4E4C1.toInt()); gravity = Gravity.CENTER }
        root.addView(title)
        root.addView(label)
        root.addView(row("60" to { run(60_000) }, "90" to { run(90_000) }, "120" to { run(120_000) }))
        root.addView(row("-15" to { bump(-15_000) }, "+15" to { bump(15_000) }, "Stop" to { timer?.cancel(); show(0) }))
        // Logs the next set in the phone app (when the phone app is open).
        root.addView(row("Set done ✓" to { RestState.sendDone(this); title.text = "Sent to phone ✓" }))
        setContentView(root)
        show(0)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        RestState.onChange = { runOnUiThread { follow() } }
        follow()
    }

    override fun onPause() {
        super.onPause()
        RestState.onChange = null
    }

    /** Mirrors the phone's rest timer. */
    private fun follow() {
        val ms = RestState.end - System.currentTimeMillis()
        title.text = RestState.label
        if (ms > 0) run(ms) else if (RestState.end == 0L && left > 0) { timer?.cancel(); show(0) }
    }

    private fun row(vararg items: Pair<String, () -> Unit>) = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        items.forEach { (text, action) ->
            addView(Button(this@MainActivity).apply { this.text = text; textSize = 11f; setOnClickListener { action() } })
        }
    }

    private fun show(ms: Long) {
        val s = (ms + 999) / 1000
        label.text = "%d:%02d".format(s / 60, s % 60)
    }

    private fun bump(ms: Long) { if (timer != null && left > 0) run(maxOf(1_000L, left + ms)) }

    private fun run(ms: Long) {
        timer?.cancel(); left = ms
        timer = object : CountDownTimer(ms, 250) {
            override fun onTick(m: Long) { left = m; show(m) }
            override fun onFinish() {
                left = 0; show(0)
                (getSystemService(VIBRATOR_SERVICE) as Vibrator).vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300), -1))
            }
        }.start()
    }
}
