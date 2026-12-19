package app.callift

import android.net.Uri
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId

class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private var chooser: ValueCallback<Array<Uri>>? = null
    private val perms = setOf(
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(WeightRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class)
    )
    private val pick = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) {
        chooser?.onReceiveValue(it.toTypedArray()); chooser = null
    }
    private val ask = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) {
        lifecycleScope.launch { client()?.let { c -> read(c) } ?: push("[]") }
    }

    private fun client(): HealthConnectClient? =
        if (HealthConnectClient.getSdkStatus(this) == HealthConnectClient.SDK_AVAILABLE) HealthConnectClient.getOrCreate(this) else null

    inner class Bridge {
        @JavascriptInterface
        fun sync() {
            runOnUiThread {
                lifecycleScope.launch {
                    val c = client() ?: return@launch push("[]")
                    if (c.permissionController.getGrantedPermissions().containsAll(perms)) read(c) else ask.launch(perms)
                }
            }
        }
    }

    private suspend fun read(c: HealthConnectClient) {
        val zone = ZoneId.systemDefault()
        val end = LocalDate.now().plusDays(1).atStartOfDay()
        val start = end.minusDays(15)
        val out = JSONArray()
        val days = c.aggregateGroupByPeriod(
            AggregateGroupByPeriodRequest(
                setOf(StepsRecord.COUNT_TOTAL, TotalCaloriesBurnedRecord.ENERGY_TOTAL),
                TimeRangeFilter.between(start, end), Period.ofDays(1)
            )
        )
        for (d in days) {
            val o = JSONObject().put("d", d.startTime.toLocalDate().toString())
            d.result[StepsRecord.COUNT_TOTAL]?.let { o.put("st", it) }
            d.result[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.let { o.put("bn", it.inKilocalories) }
            out.put(o)
        }
        val weights = c.readRecords(
            ReadRecordsRequest(WeightRecord::class, TimeRangeFilter.between(start.atZone(zone).toInstant(), end.atZone(zone).toInstant()))
        )
        for (w in weights.records) {
            out.put(JSONObject().put("d", w.time.atZone(zone).toLocalDate().toString()).put("bw", w.weight.inKilograms))
        }
        push(out.toString())
    }

    private fun push(json: String) {
        web.post { web.evaluateJavascript("window.onHealth&&window.onHealth(${JSONObject.quote(json)})", null) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = loader.shouldInterceptRequest(request.url)
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(w: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                chooser?.onReceiveValue(null); chooser = cb; pick.launch("*/*"); return true
            }
        }
        web.addJavascriptInterface(Bridge(), "AndroidHealth")
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html")
    }
}
