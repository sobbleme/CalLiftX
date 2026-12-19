package app.callift

import android.content.Context
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable

/**
 * Phone side of the watch sync (Wear OS Data Layer).
 * Sends "/callift/rest" with "endMs|exercise" when the rest timer starts or stops,
 * and listens for "/callift/done" from the watch to log the next set.
 */
object Watch {
    private val listener = MessageClient.OnMessageReceivedListener { e ->
        if (e.path == "/callift/done") Page.js("window.onWatchDone&&window.onWatchDone()")
    }

    fun sendRest(c: Context, endMs: Long, label: String) {
        runCatching {
            val data = "$endMs|$label".toByteArray()
            Wearable.getNodeClient(c).connectedNodes.addOnSuccessListener { nodes ->
                nodes.forEach { n -> Wearable.getMessageClient(c).sendMessage(n.id, "/callift/rest", data) }
            }
        }
    }

    fun listen(c: Context, on: Boolean) {
        runCatching {
            val mc = Wearable.getMessageClient(c)
            if (on) mc.addListener(listener) else mc.removeListener(listener)
        }
    }
}
