package app.callift

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Sound files the user added, copied into the app so they keep working after the original is moved. */
object MusicLib {
    private const val MAX_BYTES = 80L * 1024 * 1024

    private fun dir(c: Context) = File(c.filesDir, "music").apply { mkdirs() }

    fun file(c: Context, id: String): File? =
        if (id.matches(Regex("[a-z0-9]{4,24}"))) dir(c).listFiles()?.firstOrNull { it.nameWithoutExtension == id } else null

    fun delete(c: Context, id: String) { file(c, id)?.delete() }

    /** Copies a picked or shared audio/video file. Returns {id, t} or null. */
    fun import(c: Context, uri: Uri): JSONObject? = runCatching {
        var name = "Sound"
        var size = -1L
        c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { q ->
            if (q.moveToFirst()) {
                q.getString(0)?.let { name = it }
                if (!q.isNull(1)) size = q.getLong(1)
            }
        }
        if (size > MAX_BYTES) return null
        val ext = name.substringAfterLast('.', "m4a").lowercase().filter { it.isLetterOrDigit() }.take(5).ifEmpty { "m4a" }
        val id = "m" + System.currentTimeMillis().toString(36) + (100..999).random()
        val out = File(dir(c), "$id.$ext")
        var copied = 0L
        c.contentResolver.openInputStream(uri)!!.use { input ->
            out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    copied += n
                    if (copied > MAX_BYTES) { o.close(); out.delete(); return null }
                    o.write(buf, 0, n)
                }
            }
        }
        JSONObject().put("id", id).put("t", name.substringBeforeLast('.').take(80).ifBlank { "Sound" })
    }.getOrNull()

    /**
     * TikTok has no official way to get a sound's audio, so a link is saved with its title and creator
     * (from TikTok's public oEmbed service) and plays in TikTok's own embedded player.
     */
    fun tiktok(link: String): JSONObject {
        val res = JSONObject().put("url", link)
        runCatching {
            // Short links (vm.tiktok.com) redirect to the full video address.
            var url = link
            for (hop in 0 until 4) {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false; connectTimeout = 8000; readTimeout = 8000
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) CalLiftX")
                }
                val code = conn.responseCode; val loc = conn.getHeaderField("Location"); conn.disconnect()
                if (code in 300..399 && loc != null) url = URL(URL(url), loc).toString() else break
            }
            if (!Regex("^https://([a-z0-9-]+\\.)*tiktok\\.com/").containsMatchIn(url)) return res
            res.put("url", url.substringBefore('?'))
            Regex("/video/(\\d+)").find(url)?.let { res.put("vid", it.groupValues[1]) }
            val api = "https://www.tiktok.com/oembed?url=" + URLEncoder.encode(url.substringBefore('?'), "UTF-8")
            val conn = (URL(api).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000 }
            if (conn.responseCode == 200) {
                val o = JSONObject(conn.inputStream.bufferedReader().readText())
                res.put("title", o.optString("title").take(90))
                res.put("author", o.optString("author_name").take(40))
                val pid = o.optString("embed_product_id")
                if (pid.all { it.isDigit() } && pid.isNotEmpty()) res.put("vid", pid)
            }
            conn.disconnect()
        }
        return res
    }
}

/**
 * Background music: a media session service, so sounds keep playing with the screen off and
 * show play / pause / skip on the lock screen and in the notification shade.
 * Volume past 100% uses Android's LoudnessEnhancer (built-in compressor), up to +10 dB.
 */
class MusicService : MediaSessionService() {
    private var session: MediaSession? = null
    private var enhancer: LoudnessEnhancer? = null

    companion object {
        var instance: MusicService? = null
        fun volume(c: Context) = Store.get(c, "mvol")?.toIntOrNull()?.coerceIn(0, 200) ?: 100
    }

    override fun onCreate() {
        super.onCreate()
        val sid = getSystemService(AudioManager::class.java).generateAudioSessionId()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.setAudioSessionId(sid)
        enhancer = runCatching { LoudnessEnhancer(sid) }.getOrNull()
        val open = PendingIntent.getActivity(
            this, 30, Intent(this, MainActivity::class.java).putExtra("tab", "me"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, player).setSessionActivity(open).build()
        instance = this
        setVolume(volume(this))
    }

    /** 0–200. Up to 100 is the player's own volume; above that, a gentle loudness boost. */
    fun setVolume(v: Int) {
        val x = v.coerceIn(0, 200)
        session?.player?.volume = minOf(x, 100) / 100f
        enhancer?.let { e ->
            val gain = if (x > 100) (x - 100) * 10 else 0 // millibels: 200% = +10 dB
            runCatching { e.setTargetGain(gain); e.enabled = gain > 0 }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        instance = null
        enhancer?.release(); enhancer = null
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}
