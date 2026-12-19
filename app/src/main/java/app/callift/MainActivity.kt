package app.callift

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.viewinterop.AndroidView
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId

class MainActivity : ComponentActivity() {
    private val prefs by lazy { Prefs(applicationContext) }
    private val web: WebView by lazy { buildWebView() }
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

    /** Health Connect bridge, exposed to the page as window.AndroidHealth. */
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

    /** Native shell bridge, exposed as window.AndroidShell. Its presence tells the page it is hosted. */
    inner class Shell {
        @JavascriptInterface
        fun onTab(tab: String) {
            if (tab.length <= 12 && tab.all { it.isLetter() }) {
                lifecycleScope.launch { prefs.setLastTab(tab) }
            }
        }

        /** Called when the page's color theme changes, so the area around the page matches it. */
        @JavascriptInterface
        fun setTheme(bg: String, dark: Boolean) {
            val parsed = runCatching { Color.parseColor(bg.trim()) }.getOrNull() ?: return
            runOnUiThread {
                shellBg = ComposeColor(parsed)
                web.setBackgroundColor(parsed)
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
        }

        /** In-app updates: the page asks for a check on start, and the user taps Update now. */
        @JavascriptInterface
        fun checkUpdate() = runOnUiThread { updater.check() }

        @JavascriptInterface
        fun startUpdate() = runOnUiThread { updater.start() }
    }

    private val updater by lazy { Updater(this) { code -> web.post { web.evaluateJavascript(code, null) } } }

    override fun onResume() {
        super.onResume()
        updater.resume()
    }

    /** Background around the WebView; follows the page's color theme. */
    private var shellBg by mutableStateOf(Cartoon.Paper)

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

    /** Runs once the page has loaded: hands over the onboarding profile (first time only) and restores the last tab. */
    private fun onPageReady() {
        lifecycleScope.launch {
            val s = prefs.state.first()
            if (s.onboarded && !s.profileApplied) {
                web.evaluateJavascript("window.applyProfile&&window.applyProfile(${JSONObject.quote(s.profile.toJson())})", null)
                prefs.markProfileApplied()
            }
            web.evaluateJavascript("window.setTab&&window.setTab(${JSONObject.quote(s.lastTab)})", null)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebView(): WebView {
        val w = WebView(this)
        val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.setBackgroundColor(0xFFF4E4C1.toInt())
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = loader.shouldInterceptRequest(request.url)
            override fun onPageFinished(view: WebView, url: String) = onPageReady()
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                chooser?.onReceiveValue(null); chooser = cb; pick.launch("*/*"); return true
            }
        }
        w.addJavascriptInterface(Bridge(), "AndroidHealth")
        w.addJavascriptInterface(Shell(), "AndroidShell")
        w.loadUrl("https://appassets.androidplatform.net/assets/index.html")
        return w
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light cream background everywhere, so status and nav bar icons should be dark.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        setContent {
            CalLiftTheme {
                val state by prefs.state.collectAsState(initial = null)
                val s = state
                when {
                    s == null -> Box(Modifier.fillMaxSize().background(Cartoon.Paper))
                    !s.onboarded -> Onboarding { profile -> lifecycleScope.launch { prefs.finishOnboarding(profile) } }
                    else -> WebShell()
                }
            }
        }
    }

    @Composable
    private fun WebShell() {
        AndroidView(
            factory = { (web.parent as? ViewGroup)?.removeView(web); web },
            modifier = Modifier
                .fillMaxSize()
                .background(shellBg)
                .safeDrawingPadding(),
        )
    }
}
