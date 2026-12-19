package app.callift

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.tanh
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

    /** Builds the player queue from the page's {items:[{id,t,by}], start}. Skips missing files. */
    fun queue(c: Context, o: JSONObject): Pair<List<MediaItem>, Int> {
        val arr = o.optJSONArray("items") ?: return emptyList<MediaItem>() to 0
        val items = ArrayList<MediaItem>()
        var start = 0
        val wanted = o.optInt("start")
        for (i in 0 until arr.length()) {
            val it = arr.optJSONObject(i) ?: continue
            val f = file(c, it.optString("id")) ?: continue
            if (i == wanted) start = items.size
            items.add(
                MediaItem.Builder().setMediaId(it.optString("id")).setUri(Uri.fromFile(f))
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(it.optString("t")).setArtist(it.optString("by").ifEmpty { "CalLift X" }).build())
                    .build()
            )
        }
        return items to start
    }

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
        // Keep just the sound from videos: smaller, and nothing for the player to trip over.
        var final = out
        if (hasVideo(out)) {
            val m4a = File(dir(c), "$id.m4a.tmp")
            val full = durationMs(out)
            if (extractAudio(out, m4a) && durationMs(m4a) >= full - 1500) {
                final = File(dir(c), "$id.m4a"); out.delete(); m4a.renameTo(final)
            } else m4a.delete()
        }
        JSONObject().put("id", id).put("t", name.substringBeforeLast('.').take(80).ifBlank { "Sound" })
            .put("d", (durationMs(final) / 1000).toInt())
    }.getOrNull()

    private fun durationMs(f: File): Long = runCatching {
        android.media.MediaMetadataRetriever().run {
            try { setDataSource(f.path); extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L } finally { release() }
        }
    }.getOrDefault(0L)

    private fun hasVideo(f: File): Boolean = runCatching {
        val ex = android.media.MediaExtractor()
        try { ex.setDataSource(f.path); (0 until ex.trackCount).any { ex.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true } }
        finally { ex.release() }
    }.getOrDefault(false)

    /** Copies the AAC sound track of a video into an .m4a file, without re-encoding. */
    private fun extractAudio(src: File, dst: File): Boolean {
        val ex = android.media.MediaExtractor()
        var mux: android.media.MediaMuxer? = null
        return runCatching {
            ex.setDataSource(src.path)
            val idx = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME) == "audio/mp4a-latm"
            } ?: return@runCatching false
            val fmt = ex.getTrackFormat(idx)
            ex.selectTrack(idx)
            val m = android.media.MediaMuxer(dst.path, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { mux = it }
            val track = m.addTrack(fmt)
            m.start()
            val size = if (fmt.containsKey(android.media.MediaFormat.KEY_MAX_INPUT_SIZE)) fmt.getInteger(android.media.MediaFormat.KEY_MAX_INPUT_SIZE) else 0
            val buf = java.nio.ByteBuffer.allocate(maxOf(size, 256 * 1024))
            val info = android.media.MediaCodec.BufferInfo()
            var offset = Long.MIN_VALUE
            var last = -1L
            var samples = 0
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                if (offset == Long.MIN_VALUE) offset = minOf(0L, ex.sampleTime)
                val t = maxOf(ex.sampleTime - offset, last + 1)
                info.set(0, n, t, 0)
                m.writeSampleData(track, buf, info)
                last = t; samples++
                ex.advance()
            }
            m.stop()
            samples > 0
        }.getOrDefault(false).also {
            runCatching { mux?.release() }
            ex.release()
        }
    }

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
    private val boost = BoostProcessor()

    companion object {
        var instance: MusicService? = null
        fun volume(c: Context) = Store.get(c, "mvol")?.toIntOrNull()?.coerceIn(0, 200) ?: 100
    }

    override fun onCreate() {
        super.onCreate()
        // Our own boost stage in the audio pipeline, so it works the same on every phone.
        val factory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(boost)).build()
        }
        val player = ExoPlayer.Builder(this, factory)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        // Sounds only: never decode the picture of videos saved from TikTok. Some phones can't decode
        // TikTok's video format, and a video decoder error would stop the sound partway through.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .setTrackTypeDisabled(C.TRACK_TYPE_IMAGE, true)
            .build()
        val open = PendingIntent.getActivity(
            this, 30, Intent(this, MainActivity::class.java).putExtra("tab", "me"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        // Remember where we are, so a headphone button press can pick up here even after the app was closed.
        player.addListener(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) savePlace(p)
            }
        })
        session = MediaSession.Builder(this, player).setSessionActivity(open).setCallback(object : MediaSession.Callback {
            // Called when a headphone or Bluetooth button asks CalLift to play while nothing is loaded.
            override fun onPlaybackResumption(s: MediaSession, c: MediaSession.ControllerInfo): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                val ctx = this@MusicService
                val last = Store.get(ctx, "mlast")?.let { runCatching { JSONObject(it) }.getOrNull() }
                    ?: return Futures.immediateFailedFuture(UnsupportedOperationException("nothing to resume"))
                val (items, start) = MusicLib.queue(ctx, last)
                if (items.isEmpty()) return Futures.immediateFailedFuture(UnsupportedOperationException("nothing to resume"))
                val cur = items.indexOfFirst { it.mediaId == Store.get(ctx, "mcur") }
                val pos = if (cur >= 0) Store.get(ctx, "mpos")?.toLongOrNull() ?: 0L else 0L
                s.player.repeatMode = Store.get(ctx, "mrep")?.toIntOrNull() ?: Player.REPEAT_MODE_ALL
                s.player.shuffleModeEnabled = Store.get(ctx, "mshuf") == "1"
                return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(items, if (cur >= 0) cur else start, pos))
            }
        }).build()
        instance = this
        setVolume(volume(this))
    }

    /** 0–200. Up to 100 is the player's own volume; above that, up to +18 dB (about 8x) through the limiter. */
    fun setVolume(v: Int) {
        val x = v.coerceIn(0, 200)
        session?.player?.volume = minOf(x, 100) / 100f
        boost.gain = if (x > 100) Math.pow(10.0, (x - 100) * 0.18 / 20).toFloat() else 1f
    }

    private fun savePlace(p: Player) {
        Store.put(this, "mcur", p.currentMediaItem?.mediaId)
        Store.put(this, "mpos", p.currentPosition.toString())
        Store.put(this, "mrep", p.repeatMode.toString())
        Store.put(this, "mshuf", if (p.shuffleModeEnabled) "1" else "0")
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        instance = null
        session?.player?.let { savePlace(it) }
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}

/**
 * Volume boost: multiplies the sound, then a soft limiter smoothly rounds off peaks above 60%
 * instead of hard clipping, so 200% is very loud without crackling.
 */
class BoostProcessor : BaseAudioProcessor() {
    @Volatile var gain = 1f

    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (f.encoding != C.ENCODING_PCM_16BIT && f.encoding != C.ENCODING_PCM_FLOAT) throw AudioProcessor.UnhandledAudioFormatException(f)
        return f
    }

    override fun queueInput(input: ByteBuffer) {
        val size = input.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        val g = gain
        if (g <= 1.001f) out.put(input)
        else if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
            while (input.remaining() >= 2) out.putShort((shape(input.short / 32768f * g) * 32767f).toInt().toShort())
        } else {
            while (input.remaining() >= 4) out.putFloat(shape(input.float * g))
        }
        out.flip()
    }

    private fun shape(x: Float): Float {
        val a = abs(x)
        if (a <= 0.6f) return x
        val y = 0.6f + 0.4f * tanh((a - 0.6f) / 0.4f)
        return if (x < 0) -y else y
    }
}