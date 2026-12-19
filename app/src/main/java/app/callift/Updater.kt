package app.callift

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app updates from the repo's GitHub releases.
 * check() asks GitHub for the latest release and tells the page through window.onUpdate.
 * start() downloads the APK into the app's cache (always the same file, so nothing piles up)
 * and opens Android's own "Update" screen. Progress goes to window.onUpdateState(state, pct).
 */
class Updater(private val act: ComponentActivity, private val js: (String) -> Unit) {
    private companion object {
        const val API = "https://api.github.com/repos/sobbleme/CalLiftX/releases/latest"
        const val ASSET = "CalLiftX.apk"
    }

    private var apkUrl: String? = null
    private var latest = 0L
    private var busy = false
    private var waitingForPermission = false
    private val file get() = File(act.cacheDir, "updates/$ASSET")

    fun current(): Long {
        val info = act.packageManager.getPackageInfo(act.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    fun versionName(): String = act.packageManager.getPackageInfo(act.packageName, 0).versionName ?: ""

    fun check() {
        act.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val c = URL(API).openConnection() as HttpURLConnection
                    c.setRequestProperty("Accept", "application/vnd.github+json")
                    c.setRequestProperty("User-Agent", "CalLiftX-app")
                    c.connectTimeout = 10_000; c.readTimeout = 10_000
                    try {
                        if (c.responseCode != 200) error("HTTP ${c.responseCode}")
                        JSONObject(c.inputStream.bufferedReader().readText())
                    } finally { c.disconnect() }
                }.getOrNull()
            }
            val cur = current()
            if (res == null) { send(cur, 0, false); return@launch }
            val n = res.optString("tag_name").removePrefix("build-").toLongOrNull() ?: 0
            val assets = res.optJSONArray("assets")
            var url: String? = null
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name") == ASSET) url = a.optString("browser_download_url")
            }
            latest = n; apkUrl = url
            val available = url != null && n > cur
            if (!available) file.delete() // already up to date: remove any leftover download
            send(cur, n, available)
        }
    }

    private fun send(cur: Long, n: Long, available: Boolean) {
        val o = JSONObject().put("cur", cur).put("latest", n).put("available", available).put("name", versionName())
        js("window.onUpdate&&window.onUpdate($o)")
    }

    private fun state(s: String, pct: Int = 0) = js("window.onUpdateState&&window.onUpdateState(${JSONObject.quote(s)},$pct)")

    fun start() {
        if (busy) return
        if (apkUrl == null) { state("error"); return }
        // Android asks once for permission to install updates from this app.
        if (!act.packageManager.canRequestPackageInstalls()) {
            waitingForPermission = true
            state("permission")
            act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
            return
        }
        download()
    }

    /** Call from onResume: continues after the user comes back from the permission screen. */
    fun resume() {
        if (!waitingForPermission) return
        waitingForPermission = false
        if (act.packageManager.canRequestPackageInstalls()) download() else state("denied")
    }

    private fun download() {
        val url = apkUrl ?: return
        busy = true
        state("downloading", 0)
        act.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    file.parentFile?.mkdirs()
                    val tmp = File(file.parentFile, "$ASSET.part")
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.setRequestProperty("User-Agent", "CalLiftX-app")
                    c.connectTimeout = 15_000; c.readTimeout = 30_000
                    try {
                        if (c.responseCode != 200) error("HTTP ${c.responseCode}")
                        val total = c.contentLengthLong
                        var got = 0L; var last = -1
                        c.inputStream.use { input ->
                            tmp.outputStream().use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val r = input.read(buf); if (r < 0) break
                                    out.write(buf, 0, r); got += r
                                    if (total > 0) {
                                        val p = (got * 100 / total).toInt()
                                        if (p != last) { last = p; withContext(Dispatchers.Main) { state("downloading", p) } }
                                    }
                                }
                            }
                        }
                    } finally { c.disconnect() }
                    // Make sure it is really a newer CalLift X before handing it to Android.
                    val info = act.packageManager.getPackageArchiveInfo(tmp.path, 0) ?: error("not an APK")
                    val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
                    if (info.packageName != act.packageName || code <= current()) error("not newer")
                    file.delete(); tmp.renameTo(file)
                }.isSuccess
            }
            busy = false
            if (!ok) { state("error"); return@launch }
            state("installing", 100)
            val uri = FileProvider.getUriForFile(act, "${act.packageName}.updates", file)
            act.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }
}
