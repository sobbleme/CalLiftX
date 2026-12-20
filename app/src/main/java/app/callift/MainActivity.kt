package app.callift

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.content.FileProvider
import androidx.media3.common.Player
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

        /** Rest timer: end time in ms (0 = stopped). Shows the lock-screen countdown and tells the watch. */
        @JavascriptInterface
        fun restSync(end: Double, label: String) = runOnUiThread {
            val e = end.toLong()
            if (e > 0) askNotifyOnce()
            RestTimer.sync(this@MainActivity, e, label.take(40))
            Watch.sendRest(this@MainActivity, e, label.take(40))
        }

        /** Today's numbers and reminder settings, for the widget and reminders. */
        @JavascriptInterface
        fun sync(json: String) {
            if (json.length > 20_000) return
            Store.put(this@MainActivity, "data", json)
            runOnUiThread { CalLiftWidget.refresh(this@MainActivity); Reminders.schedule(this@MainActivity) }
        }

        @JavascriptInterface
        fun askNotify() = runOnUiThread { requestNotify(force = true) }

        @JavascriptInterface
        fun scanBarcode() = runOnUiThread { scan() }

        @JavascriptInterface
        fun scanBarcodePhoto() = runOnUiThread { barcodePhoto() }

        // ----- AI photo recognition (Claude, user's own API key; the key never goes to the page) -----
        @JavascriptInterface
        fun aiHasKey(): Boolean = AiFood.key(this@MainActivity) != null

        @JavascriptInterface
        fun aiSetKey(k: String): Boolean {
            val t = k.trim()
            if (!t.startsWith("sk-ant-") || t.length !in 20..400 || t.any { it.isWhitespace() }) return false
            AiFood.setKey(this@MainActivity, t)
            return true
        }

        @JavascriptInterface
        fun aiClearKey() = AiFood.setKey(this@MainActivity, null)

        @JavascriptInterface
        fun aiLabel(jpegB64: String) {
            if (jpegB64.length > 8_000_000) return
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { AiFood.label(this@MainActivity, jpegB64) }
                runJs("window.onAiLabel&&window.onAiLabel($r)")
            }
        }

        @JavascriptInterface
        fun aiFood(jpegB64: String) {
            if (jpegB64.length > 8_000_000) return
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { AiFood.recognize(this@MainActivity, jpegB64) }
                runJs("window.onAiFood&&window.onAiFood($r)")
            }
        }

        @JavascriptInterface
        fun shareImage(b64: String) = runOnUiThread { share(b64) }

        @JavascriptInterface
        fun pickBackup() = runOnUiThread { createBackup.launch("CalLiftX-backup.json") }

        @JavascriptInterface
        fun autoBackup(json: String) { Backup.write(this@MainActivity, json) }

        @JavascriptInterface
        fun stopBackup() = Backup.stop(this@MainActivity)

        @JavascriptInterface
        fun backupInfo() = runJs("window.onBackupInfo&&window.onBackupInfo(${Backup.info(this@MainActivity)})")

        @JavascriptInterface
        fun pickRestore() = runOnUiThread { openRestore.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }

        // ----- Music (Profile → Music) -----
        @JavascriptInterface
        fun musicPick() = runOnUiThread { pickSounds.launch(arrayOf("audio/*", "video/*")) }

        /** {items:[{id,t,by}], start, rep:"all"|"one"|"off", shuf} */
        @JavascriptInterface
        fun musicPlay(json: String) = runOnUiThread { playList(json) }

        @JavascriptInterface
        fun musicCmd(cmd: String) = runOnUiThread {
            withController { c ->
                when (cmd) {
                    "toggle" -> if (c.isPlaying) c.pause() else { if (c.playbackState == Player.STATE_ENDED) c.seekTo(0, 0); c.play() }
                    "next" -> c.seekToNextMediaItem()
                    "prev" -> c.seekToPreviousMediaItem()
                    "stop" -> { c.stop(); c.clearMediaItems() }
                }
            }
        }

        @JavascriptInterface
        fun musicMode(rep: String, shuf: Boolean) = runOnUiThread {
            controller?.let { c -> c.repeatMode = repMode(rep); c.shuffleModeEnabled = shuf }
        }

        @JavascriptInterface
        fun musicVol(v: Int) {
            Store.put(this@MainActivity, "mvol", v.coerceIn(0, 200).toString())
            runOnUiThread { MusicService.instance?.setVolume(v) }
        }

        @JavascriptInterface
        fun musicSeek(ms: Double) = runOnUiThread { controller?.seekTo(ms.toLong().coerceAtLeast(0)) }

        @JavascriptInterface
        fun musicDelete(id: String) = runOnUiThread {
            controller?.let { c ->
                for (i in c.mediaItemCount - 1 downTo 0) if (c.getMediaItemAt(i).mediaId == id) c.removeMediaItem(i)
            }
            MusicLib.delete(this@MainActivity, id)
        }

        @JavascriptInterface
        fun musicLookup(url: String) {
            if (url.length > 500) return
            lifecycleScope.launch {
                val o = withContext(Dispatchers.IO) { MusicLib.tiktok(url.trim()) }
                runJs("window.onTikTok&&window.onTikTok(${o})")
            }
        }

        @JavascriptInterface
        fun musicState() = runOnUiThread { if (MusicService.instance != null) withController { reportMusic(it) } }

        /** Opens a TikTok link in the TikTok app (or the browser). */
        @JavascriptInterface
        fun openUrl(url: String) = runOnUiThread {
            if (Regex("^https://([a-z0-9-]+\\.)*tiktok\\.com/").containsMatchIn(url)) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
        }
    }

    // ----- Music player control -----
    private var controller: androidx.media3.session.MediaController? = null
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaController>? = null

    private val musicListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = reportMusic(player)
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            val msg = "Couldn't play that sound (" + error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ') + ")"
            runJs("window.toastMsg&&window.toastMsg(${JSONObject.quote(msg)})")
        }
    }

    private fun reportMusic(p: Player) {
        val dur = p.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET } ?: 0L
        val o = JSONObject().put("playing", p.isPlaying).put("id", p.currentMediaItem?.mediaId ?: "")
            .put("pos", p.currentPosition).put("dur", dur)
        runJs("window.onMusic&&window.onMusic($o)")
    }

    /** While a sound plays and the app is open, sends the position twice a second for the seek bar. */
    private val musicTick = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            controller?.let { if (it.isPlaying) reportMusic(it) }
            musicTick.postDelayed(this, 500)
        }
    }

    private fun withController(f: (androidx.media3.session.MediaController) -> Unit) {
        controller?.let { f(it); return }
        val fut = controllerFuture ?: androidx.media3.session.MediaController.Builder(
            this, androidx.media3.session.SessionToken(this, android.content.ComponentName(this, MusicService::class.java))
        ).buildAsync().also { controllerFuture = it }
        fut.addListener({
            val c = runCatching { fut.get() }.getOrNull() ?: return@addListener
            if (controller == null) { controller = c; c.addListener(musicListener) }
            f(c)
        }, androidx.core.content.ContextCompat.getMainExecutor(this))
    }

    private fun repMode(rep: String) = when (rep) {
        "one" -> Player.REPEAT_MODE_ONE
        "off" -> Player.REPEAT_MODE_OFF
        else -> Player.REPEAT_MODE_ALL
    }

    private fun playList(json: String) {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        val (items, start) = MusicLib.queue(this, o)
        if (items.isEmpty()) { runJs("window.toastMsg&&window.toastMsg('That sound file is missing')"); return }
        Store.put(this, "mlast", json.take(200_000)) // so headphone buttons can resume it later
        askNotifyOnce()
        withController { c ->
            c.setMediaItems(items, start, 0)
            c.repeatMode = repMode(o.optString("rep"))
            c.shuffleModeEnabled = o.optBoolean("shuf")
            c.prepare(); c.play()
        }
    }
    private val pickSounds = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> importSounds(uris) }

    private fun importSounds(uris: List<Uri>) {
        if (uris.isEmpty()) return
        lifecycleScope.launch {
            val added = withContext(Dispatchers.IO) { uris.take(30).mapNotNull { MusicLib.import(this@MainActivity, it) } }
            if (added.isEmpty()) runJs("window.toastMsg&&window.toastMsg('Could not add that file (80 MB max)')")
            else runJs("window.onMusicAdded&&window.onMusicAdded(${JSONArray(added)})")
        }
    }

    // ----- Shares from other apps (TikTok links, saved videos, audio) and notification taps -----
    private var pageReady = false
    private var pendingIntent: Intent? = null

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        if (!pageReady) { pendingIntent = i; return }
        i.getStringExtra("tab")?.takeIf { t -> t.length <= 12 && t.all { it.isLetter() } }?.let { t ->
            runJs("window.setTab&&window.setTab(${JSONObject.quote(t)})")
            i.removeExtra("tab")
        }
        when (i.action) {
            Intent.ACTION_SEND -> {
                val text = i.getStringExtra(Intent.EXTRA_TEXT)
                @Suppress("DEPRECATION")
                val stream = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (stream != null) importSounds(listOf(stream))
                else if (text != null) {
                    val link = Regex("https://\\S*tiktok\\.com\\S*").find(text)?.value
                    if (link != null) runJs("window.onShareLink&&window.onShareLink(${JSONObject.quote(link)})")
                    else runJs("window.toastMsg&&window.toastMsg('Only TikTok links can be saved to Music')")
                }
                i.action = null
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                val list = i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                if (list != null) importSounds(list)
                i.action = null
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onDestroy() {
        controllerFuture?.let { androidx.media3.session.MediaController.releaseFuture(it) }
        controller = null; controllerFuture = null
        super.onDestroy()
    }

    /** Runs JavaScript in the page from any thread. */
    fun runJs(code: String) { web.post { web.evaluateJavascript(code, null) } }

    private val notifyPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private fun requestNotify(force: Boolean) {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        if (!force && Store.get(this, "askedNotify") != null) return
        Store.put(this, "askedNotify", "1")
        notifyPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun askNotifyOnce() = requestNotify(force = false)

    private val createBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) { Backup.set(this, uri); runJs("window.onBackupInfo&&window.onBackupInfo(${Backup.info(this, fresh = true)})") }
    }

    private val openRestore = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() } }.getOrNull() }
            if (text != null && text.length < 30_000_000) runJs("window.onRestoreText&&window.onRestoreText(${JSONObject.quote(text)})")
        }
    }

    private fun barcodeFail(why: String) = runJs("window.onBarcodeFail&&window.onBarcodeFail(${JSONObject.quote(why)})")

    /**
     * Live camera scanner from Google Play services. Its scanner part is downloaded on demand; apps installed
     * outside the Play Store must ask for that download themselves, so do it first (one time).
     */
    private fun scan() {
        val opts = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E)
            .build()
        val scanner = GmsBarcodeScanning.getClient(this, opts)
        val mi = com.google.android.gms.common.moduleinstall.ModuleInstall.getClient(this)
        mi.areModulesAvailable(scanner)
            .addOnSuccessListener { r ->
                if (r.areModulesAvailable()) { startScan(scanner); return@addOnSuccessListener }
                runJs("window.toastMsg&&window.toastMsg('Setting up the barcode scanner (one time)…')")
                val listener = object : com.google.android.gms.common.moduleinstall.InstallStatusListener {
                    override fun onInstallStatusUpdated(u: com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate) {
                        val st = u.installState
                        if (st == com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate.InstallState.STATE_COMPLETED) {
                            mi.unregisterListener(this); runOnUiThread { startScan(scanner) }
                        } else if (st == com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate.InstallState.STATE_FAILED ||
                            st == com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate.InstallState.STATE_CANCELED) {
                            mi.unregisterListener(this); barcodeFail("setup")
                        }
                    }
                }
                mi.installModules(
                    com.google.android.gms.common.moduleinstall.ModuleInstallRequest.newBuilder().addApi(scanner).setListener(listener).build()
                ).addOnSuccessListener { res -> if (res.areModulesAlreadyInstalled()) { mi.unregisterListener(listener); startScan(scanner) } }
                    .addOnFailureListener { mi.unregisterListener(listener); barcodeFail("setup") }
            }
            .addOnFailureListener { barcodeFail("setup") }
    }

    private fun startScan(scanner: com.google.mlkit.vision.codescanner.GmsBarcodeScanner) {
        scanner.startScan()
            .addOnSuccessListener { b -> runJs("window.onBarcode&&window.onBarcode(${JSONObject.quote(b.rawValue ?: "")})") }
            .addOnFailureListener { barcodeFail("camera") }
    }

    /** Fallback: take a photo of the barcode and read it with the reader built into the app (works offline). */
    private var photoUri: Uri? = null
    private val barcodeShot = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = photoUri
        if (!ok || uri == null) return@registerForActivityResult
        val img = runCatching { com.google.mlkit.vision.common.InputImage.fromFilePath(this, uri) }.getOrNull()
            ?: return@registerForActivityResult barcodeFail("photo")
        com.google.mlkit.vision.barcode.BarcodeScanning.getClient(
            com.google.mlkit.vision.barcode.BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E).build()
        ).process(img)
            .addOnSuccessListener { list ->
                val code = list.firstNotNullOfOrNull { b -> b.rawValue?.takeIf { v -> v.length in 6..14 && v.all { it.isDigit() } } }
                if (code != null) runJs("window.onBarcode&&window.onBarcode(${JSONObject.quote(code)})") else barcodeFail("photo")
            }
            .addOnFailureListener { barcodeFail("photo") }
    }

    private fun cacheShot(name: String): Uri {
        val dir = java.io.File(cacheDir, "share").apply { mkdirs() }
        return FileProvider.getUriForFile(this, "$packageName.updates", java.io.File(dir, name))
    }

    fun barcodePhoto() { photoUri = cacheShot("barcode.jpg"); runCatching { barcodeShot.launch(photoUri!!) } }

    /** Meal photos: open the camera directly when the page asks for a capture. */
    private val mealShot = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = photoUri
        chooser?.onReceiveValue(if (ok && uri != null) arrayOf(uri) else null); chooser = null
    }

    private fun share(b64: String) {
        lifecycleScope.launch {
            val f = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = java.io.File(cacheDir, "share").apply { mkdirs() }
                    java.io.File(dir, "callift-workout.png").apply { writeBytes(android.util.Base64.decode(b64, android.util.Base64.DEFAULT)) }
                }.getOrNull()
            } ?: return@launch
            val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.updates", f)
            val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, "Share your workout"))
        }
    }

    private val updater by lazy { Updater(this) { code -> web.post { web.evaluateJavascript(code, null) } } }

    override fun onResume() {
        super.onResume()
        updater.resume()
        Watch.listen(this, true)
        musicTick.removeCallbacks(tick); musicTick.post(tick)
    }

    override fun onPause() {
        super.onPause()
        Watch.listen(this, false)
        musicTick.removeCallbacks(tick)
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
            pageReady = true
            handleIntent(pendingIntent ?: intent); pendingIntent = null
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
                chooser?.onReceiveValue(null); chooser = cb
                if (p.isCaptureEnabled && p.acceptTypes.any { it.startsWith("image") }) {
                    photoUri = cacheShot("meal-${System.currentTimeMillis()}.jpg")
                    if (runCatching { mealShot.launch(photoUri!!) }.isSuccess) return true
                }
                pick.launch("*/*"); return true
            }
        }
        w.addJavascriptInterface(Bridge(), "AndroidHealth")
        w.addJavascriptInterface(Shell(), "AndroidShell")
        w.loadUrl("https://appassets.androidplatform.net/assets/index.html")
        return w
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Page.activity = java.lang.ref.WeakReference(this)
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
