package app.callift

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/** Automatic backup to one file the user picked once (Google Drive or the phone), overwritten daily. */
object Backup {
    private val io = Executors.newSingleThreadExecutor()

    fun set(c: Context, uri: Uri) {
        runCatching {
            c.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        val name = runCatching {
            c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: "CalLiftX-backup.json"
        Store.put(c, "bkUri", uri.toString()); Store.put(c, "bkName", name); Store.put(c, "bkLast", null)
    }

    fun stop(c: Context) {
        Store.get(c, "bkUri")?.let { u ->
            runCatching { c.contentResolver.releasePersistableUriPermission(Uri.parse(u), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
        Store.put(c, "bkUri", null); Store.put(c, "bkName", null); Store.put(c, "bkLast", null)
    }

    fun info(c: Context, fresh: Boolean = false): String {
        val o = JSONObject()
        val name = Store.get(c, "bkName")
        if (Store.get(c, "bkUri") != null && name != null) {
            o.put("name", name)
            Store.get(c, "bkLast")?.let { o.put("last", it) }
            if (fresh) o.put("fresh", true)
        }
        return o.toString()
    }

    fun write(c: Context, json: String) {
        val u = Store.get(c, "bkUri") ?: return
        io.execute {
            val ok = runCatching {
                c.contentResolver.openOutputStream(Uri.parse(u), "wt")?.use { it.write(json.toByteArray()) } ?: error("no stream")
            }.isSuccess
            if (ok) Store.put(c, "bkLast", LocalDateTime.now().format(DateTimeFormatter.ofPattern("MMM d, HH:mm")))
            Page.js(
                if (ok) "window.onBackupInfo&&window.onBackupInfo(${info(c)})"
                else "window.toastMsg&&window.toastMsg('Automatic backup failed. Pick the place again in Profile.')"
            )
        }
    }
}
