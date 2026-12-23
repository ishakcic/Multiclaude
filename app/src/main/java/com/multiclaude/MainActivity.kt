package com.multiclaude

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * MultiClaude: modüler çoklu izole Claude yöneticisi.
 * WebView oturum yönetimi -> SessionManager
 * Limit/auth tarama       -> LimitScanner
 * İndirmeler              -> DownloadHandler
 * Kalıcı durum            -> SlotPrefs
 */
class MainActivity : ComponentActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var dash: WebView
    private lateinit var holder: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var webBox: FrameLayout
    private lateinit var barTitle: TextView
    private lateinit var barDesktop: TextView
    private lateinit var fsExitPill: TextView

    private lateinit var downloadHandler: DownloadHandler
    private lateinit var sessionManager: SessionManager
    private lateinit var updateManager: AppUpdateManager

    private var pendingOpenSlot = 0
    private var dashReady = false
    private var fullscreenReading = false
    private var unlockedThisSession = false
    private var lockPromptOpen = false

    private var pageFileCallback: ValueCallback<Array<Uri>>? = null

    private val pageFilePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = if (res.resultCode == RESULT_OK) res.data?.data else null
        pageFileCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
        pageFileCallback = null
    }

    private val multiProfile get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val lockLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        lockPromptOpen = false
        if (res.resultCode == RESULT_OK) {
            unlockedThisSession = true
            root.visibility = View.VISIBLE
        } else {
            finish()
        }
    }

    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val cb = sessionManager.fileCallback ?: return@registerForActivityResult
        sessionManager.fileCallback = null
        val camUri = sessionManager.pendingCameraUri
        sessionManager.pendingCameraUri = null

        if (res.resultCode != RESULT_OK) {
            cb.onReceiveValue(null)
            return@registerForActivityResult
        }

        val uris = ArrayList<Uri>()
        val d = res.data
        if (d != null) {
            d.data?.let { uris.add(it) }
            d.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i)?.uri?.let { uris.add(it) }
                }
            }
        }
        if (uris.isEmpty() && camUri != null) {
            uris.add(camUri)
        }
        cb.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    // Açık oturumları yalnızca uygulama ön plandayken 8 sn'de bir tarar.
    private val scanner = object : Runnable {
        override fun run() {
            sessionManager.scanOpenSlots(showToast = false, decodeJs = ::decodeJs)
            handler.postDelayed(this, 8_000L)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun resolveMaterialAccentHex(): String? {
        if (Build.VERSION.SDK_INT < 31) return null
        return try {
            val c = ContextCompat.getColor(this, android.R.color.system_accent1_500)
            String.format("#%06X", 0xFFFFFF and c)
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun enforceAppLockIfNeeded() {
        if (!SlotPrefs.isAppLockEnabled(this)) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            unlockedThisSession = true
            root.visibility = View.VISIBLE
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (unlockedThisSession || lockPromptOpen) return
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!km.isKeyguardSecure) {
            unlockedThisSession = true
            root.visibility = View.VISIBLE
            toast("Cihazda ekran kilidi tanımlı değil")
            return
        }
        val intent = km.createConfirmDeviceCredentialIntent("MultiClaude Kilitli", "Devam etmek için doğrulayın")
        if (intent == null) {
            unlockedThisSession = true
            root.visibility = View.VISIBLE
            return
        }
        root.visibility = View.INVISIBLE
        lockPromptOpen = true
        lockLauncher.launch(intent)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        pendingOpenSlot = intent?.getIntExtra("open_slot", 0) ?: 0

        root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0C0C0B"))
        }

        dash = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0C0C0B"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
        }

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        dash.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.host == "appassets.androidplatform.net") return false
                try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) { }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                loader.shouldInterceptRequest(request.url)

            override fun onPageFinished(view: WebView, url: String) {
                // Sayfalar arası geçişte oturum yeniden açılmasın: yalnızca ilk yüklemede.
                if (!dashReady) {
                    dashReady = true
                    deliverPendingSlotOrAutoResume()
                }
            }
        }
        // JSON içe aktarma için sayfalardaki dosya seçici
        dash.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: WebChromeClient.FileChooserParams
            ): Boolean {
                pageFileCallback?.onReceiveValue(null)
                pageFileCallback = callback
                return try {
                    pageFilePicker.launch(params.createIntent().apply { type = "*/*" })
                    true
                } catch (_: Exception) {
                    pageFileCallback = null
                    false
                }
            }
        }
        dash.addJavascriptInterface(DashboardBridge(), "AndroidBridge")

        holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#0C0C0B"))
        }

        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#141413"))
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }

        fun barBtn(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#F5F5F2"))
            textSize = 13f
            setPadding(dp(9), dp(7), dp(9), dp(7))
            setOnClickListener { onClick() }
        }

        val btnBack = barBtn("‹ Hesaplar") { hideSessionAnimated() }
        barTitle = TextView(this).apply {
            text = "Claude"
            setTextColor(Color.parseColor("#F5F5F2"))
            textSize = 14f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnNew = barBtn("＋") {
            sessionManager.activeWebView()?.loadUrl("https://claude.ai/new")
        }
        barDesktop = barBtn("PC") {
            val id = sessionManager.currentSlotId
            if (id > 0) {
                val nowPc = sessionManager.toggleDesktop(id)
                barDesktop.setTextColor(Color.parseColor(if (nowPc) "#34D399" else "#F5F5F2"))
                pushStateToDashboard()
            }
        }
        val btnFs = barBtn("⛶") { setFullscreenReading(true) }
        val btnReload = barBtn("↻") { sessionManager.activeWebView()?.reload() }

        topBar.addView(btnBack)
        topBar.addView(barTitle)
        topBar.addView(btnNew)
        topBar.addView(barDesktop)
        topBar.addView(btnFs)
        topBar.addView(btnReload)

        webBox = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val webContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        webContainer.addView(webBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        fsExitPill = TextView(this).apply {
            text = "⤢ Çık"
            textSize = 11f
            setTextColor(Color.parseColor("#F5F5F2"))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC141413"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#44FFFFFF"))
            }
            setOnClickListener { setFullscreenReading(false) }
        }
        val pillLp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.END
            topMargin = dp(8)
            marginEnd = dp(8)
        }
        webContainer.addView(fsExitPill, pillLp)

        holder.addView(
            topBar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        holder.addView(webContainer)

        root.addView(dash, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            insets
        }

        downloadHandler = DownloadHandler(
            activity = this,
            multiProfile = { multiProfile },
            onDownloadsChanged = {
                if (dashReady) {
                    runOnUiThread {
                        dash.evaluateJavascript("window.onNativeDownloadsChanged && window.onNativeDownloadsChanged()", null)
                    }
                }
            }
        )

        updateManager = AppUpdateManager(this)

        sessionManager = SessionManager(
            activity = this,
            webBox = webBox,
            downloadHandler = downloadHandler,
            multiProfile = { multiProfile },
            onRequestFilePicker = { intent -> filePicker.launch(intent) },
            onLimitText = { id, txt ->
                val epoch = LimitScanner.parseLimitEpoch(txt)
                if (epoch > System.currentTimeMillis()) {
                    val existing = SlotPrefs.getSlot(this, id)?.optLong("resetAt", 0L) ?: 0L
                    if (existing == 0L || kotlin.math.abs(existing - epoch) >= 90_000L) {
                        SlotPrefs.setTimer(this, id, epoch, recordLearning = true, countHit = true)
                        scheduleNativeAlarm(id, epoch)
                        pushStateToDashboard()
                        val code = SlotPrefs.getSlot(this, id)?.optString("code", "S$id") ?: "S$id"
                        toast("$code otomatik sayaç kuruldu")
                    }
                }
            },
            onAuthChanged = { _, _ -> pushStateToDashboard() }
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (holder.visibility == View.VISIBLE) {
                    if (fullscreenReading) {
                        setFullscreenReading(false)
                        return
                    }
                    val w = sessionManager.activeWebView()
                    if (w != null && w.canGoBack()) {
                        w.goBack()
                    } else {
                        hideSessionAnimated()
                    }
                } else if (dash.canGoBack()) {
                    dash.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })

        enforceAppLockIfNeeded()
        dash.loadUrl("https://appassets.androidplatform.net/assets/index.html")
    }

    override fun onResume() {
        super.onResume()
        enforceAppLockIfNeeded()
        sessionManager.resumeActive()
        handler.removeCallbacks(scanner)
        handler.postDelayed(scanner, 8_000L)
        if (dashReady) pushStateToDashboard()
    }

    override fun onPause() {
        handler.removeCallbacks(scanner)
        sessionManager.pauseAll()
        super.onPause()
    }

    override fun onStop() {
        handler.removeCallbacks(scanner)
        if (!lockPromptOpen) unlockedThisSession = false
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            sessionManager.onTrimMemory()
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        topBar.setPadding(dp(if (isInMultiWindowMode) 4 else 8), dp(4), dp(if (isInMultiWindowMode) 4 else 8), dp(4))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val slot = intent.getIntExtra("open_slot", 0)
        if (slot > 0) {
            pendingOpenSlot = slot
            deliverPendingSlotOrAutoResume()
        }
    }

    private fun deliverPendingSlotOrAutoResume() {
        if (!dashReady) return
        if (pendingOpenSlot > 0) {
            val s = pendingOpenSlot
            pendingOpenSlot = 0
            openSlot(s, "")
            return
        }
        if (SlotPrefs.isAutoResumeLastSlot(this)) {
            val last = SlotPrefs.getLastActiveSlot(this)
            if (last > 0 && SlotPrefs.getSlot(this, last) != null) {
                openSlot(last, "")
            }
        }
    }

    private fun setFullscreenReading(enabled: Boolean) {
        fullscreenReading = enabled
        topBar.visibility = if (enabled) View.GONE else View.VISIBLE
        fsExitPill.visibility = if (enabled) View.VISIBLE else View.GONE
    }

    private fun openSlot(id: Int, label: String) {
        val slot = SlotPrefs.getSlot(this, id)
        val computed = if (label.isNotBlank()) label else {
            val code = slot?.optString("code", "S$id") ?: "S$id"
            val name = slot?.optString("name", "Hesap $id") ?: "Hesap $id"
            "$code • $name"
        }
        barTitle.text = computed
        barDesktop.setTextColor(
            Color.parseColor(if (SlotPrefs.isDesktop(this, id)) "#34D399" else "#F5F5F2")
        )
        sessionManager.openSlot(id)
        holder.animate().cancel()
        holder.alpha = 0f
        holder.translationX = dp(24).toFloat()
        holder.visibility = View.VISIBLE
        holder.animate().alpha(1f).translationX(0f).setDuration(180).start()
    }

    private fun hideSessionAnimated() {
        sessionManager.hideActive()
        setFullscreenReading(false)
        holder.animate().cancel()
        holder.animate()
            .alpha(0f)
            .translationX(dp(24).toFloat())
            .setDuration(160)
            .withEndAction {
                holder.visibility = View.GONE
                holder.alpha = 1f
                holder.translationX = 0f
                pushStateToDashboard()
            }
            .start()
    }

    private fun pushStateToDashboard() {
        if (!dashReady) return
        val json = SlotPrefs.buildDashboardStateJson(this, resolveMaterialAccentHex())
        runOnUiThread {
            dash.evaluateJavascript(
                "window.onNativeState && window.onNativeState(${JSONObject.quote(json)})",
                null
            )
        }
    }

    private fun scheduleNativeAlarm(id: Int, epochMs: Long) {
        val s = SlotPrefs.getSlot(this, id)
        val code = s?.optString("code", "S$id") ?: "S$id"
        val name = s?.optString("name", "Hesap $id") ?: "Hesap $id"
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = epochMs }
        val hh = cal.get(java.util.Calendar.HOUR_OF_DAY).toString().padStart(2, '0')
        val mm = cal.get(java.util.Calendar.MINUTE).toString().padStart(2, '0')
        Alarms.schedule(this, id, epochMs, "$code • $name aktif!", "$hh:$mm yenileme saati geldi.")
    }

    private fun decodeJs(raw: String?): String {
        if (raw == null || raw == "null") return ""
        return try {
            JSONObject("{\"v\":$raw}").optString("v", "")
        } catch (_: Exception) {
            raw.trim('"')
        }
    }

    inner class DashboardBridge {
        @JavascriptInterface fun supported(): Boolean = multiProfile

        @JavascriptInterface fun getStateJson(): String =
            SlotPrefs.buildDashboardStateJson(this@MainActivity, resolveMaterialAccentHex())

        @JavascriptInterface fun getBackupJson(): String =
            SlotPrefs.buildBackupJson(this@MainActivity)

        @JavascriptInterface fun checkForUpdate() = runOnUiThread {
            toast("Güncelleme kontrol ediliyor...")
            updateManager.checkLatest { release, error ->
                if (release == null) {
                    toast(error ?: "Güncelleme bulunamadı")
                } else {
                    val currentVer = try {
                        packageManager.getPackageInfo(packageName, 0).versionName ?: "0.0.0"
                    } catch (_: Exception) { "0.0.0" }
                    val remoteClean = release.tag.trimStart('v', 'V')
                    if (!AppUpdateManager.isNewerVersion(remoteClean, currentVer)) {
                        toast("Zaten en güncel sürümdesiniz (v$currentVer)")
                        return@checkLatest
                    }
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Yeni sürüm: ${release.tag}")
                        .setMessage("Mevcut: v$currentVer\nYeni: ${release.tag}\n\n" + release.notes.ifBlank { release.name })
                        .setNegativeButton("Daha sonra", null)
                        .setPositiveButton("İndir ve kur") { _, _ ->
                            var lastStep = -1
                            toast("Güncelleme indiriliyor...")
                            updateManager.downloadAndInstall(
                                release,
                                progress = { value ->
                                    val step = value / 25
                                    if (step > lastStep && step in 1..4) {
                                        lastStep = step
                                        toast("Güncelleme: %${step * 25}")
                                    }
                                },
                                callback = { _, message -> toast(message) }
                            )
                        }
                        .show()
                }
            }
        }

        @JavascriptInterface fun restoreBackup(json: String): Boolean {
            val ok = SlotPrefs.restoreBackup(this@MainActivity, json)
            if (ok) runOnUiThread { pushStateToDashboard(); toast("Yedek geri yüklendi") }
            return ok
        }

        @JavascriptInterface fun migrateLegacy(json: String) {
            SlotPrefs.migrateFromWebIfNeeded(this@MainActivity, json)
            pushStateToDashboard()
        }

        @JavascriptInterface fun openSlot(id: Int, label: String) = runOnUiThread {
            this@MainActivity.openSlot(id, label)
        }

        @JavascriptInterface fun hideSession() = runOnUiThread {
            hideSessionAnimated()
        }

        @JavascriptInterface fun updateSlotMeta(id: Int, name: String, tag: String) {
            SlotPrefs.updateSlot(this@MainActivity, id) {
                if (name.isNotBlank()) it.put("name", name.trim())
                it.put("tag", tag.trim().ifBlank { "Genel" })
            }
            pushStateToDashboard()
        }

        @JavascriptInterface fun addSlot() {
            SlotPrefs.addSlot(this@MainActivity)
            pushStateToDashboard()
        }

        @JavascriptInterface fun removeLastSlot() = runOnUiThread {
            val removed = SlotPrefs.removeLastSlot(this@MainActivity)
            if (removed > 0) {
                Alarms.cancel(this@MainActivity, removed)
                sessionManager.destroySlotView(removed)
            }
            pushStateToDashboard()
        }

        @JavascriptInterface fun setTimer(id: Int, epochMs: Double) {
            val at = epochMs.toLong()
            if (at > System.currentTimeMillis()) {
                val prev = SlotPrefs.getSlot(this@MainActivity, id)?.optLong("resetAt", 0L) ?: 0L
                val isNewHit = (prev <= System.currentTimeMillis())
                SlotPrefs.setTimer(this@MainActivity, id, at, recordLearning = true, countHit = isNewHit)
                scheduleNativeAlarm(id, at)
            } else {
                SlotPrefs.clearTimer(this@MainActivity, id)
                Alarms.cancel(this@MainActivity, id)
            }
            pushStateToDashboard()
        }

        @JavascriptInterface fun clearSlot(id: Int) = runOnUiThread {
            sessionManager.clearSlot(id)
            pushStateToDashboard()
        }

        @JavascriptInterface fun scanNow() = runOnUiThread {
            sessionManager.scanOpenSlots(showToast = true, decodeJs = ::decodeJs)
        }

        @JavascriptInterface fun setTheme(theme: String) {
            SlotPrefs.setTheme(this@MainActivity, theme)
            pushStateToDashboard()
        }

        @JavascriptInterface fun setViewMode(mode: String) {
            SlotPrefs.setViewMode(this@MainActivity, mode)
            pushStateToDashboard()
        }

        @JavascriptInterface fun setAutoRam(enabled: Boolean) {
            SlotPrefs.setAutoRam(this@MainActivity, enabled)
            pushStateToDashboard()
        }

        @JavascriptInterface fun setMaxLive(n: Int) {
            SlotPrefs.setAutoRam(this@MainActivity, false)
            SlotPrefs.setMaxLiveManual(this@MainActivity, n)
            pushStateToDashboard()
        }

        @JavascriptInterface fun getMaxLive(): Int = SlotPrefs.getEffectiveMaxLive(this@MainActivity)

        @JavascriptInterface fun setAutoResume(enabled: Boolean) {
            SlotPrefs.setAutoResumeLastSlot(this@MainActivity, enabled)
            pushStateToDashboard()
        }

        @JavascriptInterface fun setRenameBeforeDownload(enabled: Boolean) {
            SlotPrefs.setRenameBeforeDownload(this@MainActivity, enabled)
            pushStateToDashboard()
        }

        @JavascriptInterface fun setAutoOpenDownload(enabled: Boolean) {
            SlotPrefs.setAutoOpenDownload(this@MainActivity, enabled)
            pushStateToDashboard()
        }

        @JavascriptInterface fun setAutoShareDownload(enabled: Boolean) {
            SlotPrefs.setAutoShareDownload(this@MainActivity, enabled)
            pushStateToDashboard()
        }

        @JavascriptInterface fun setAppLock(enabled: Boolean) = runOnUiThread {
            if (enabled) {
                val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                if (!km.isKeyguardSecure) {
                    toast("Önce telefon ayarlarından PIN veya parmak izi kilidi ekleyin")
                    pushStateToDashboard()
                    return@runOnUiThread
                }
            }
            SlotPrefs.setAppLockEnabled(this@MainActivity, enabled)
            unlockedThisSession = true
            pushStateToDashboard()
            toast(if (enabled) "Uygulama kilidi açıldı" else "Uygulama kilidi kapatıldı")
        }

        @JavascriptInterface fun getDownloadsJson(): String {
            downloadHandler.refreshProgress()
            return SlotPrefs.getDownloads(this@MainActivity).toString()
        }

        @JavascriptInterface fun openDownload(uri: String, mime: String) = runOnUiThread {
            downloadHandler.openDownload(uri, mime)
        }

        @JavascriptInterface fun shareDownload(uri: String, mime: String) = runOnUiThread {
            downloadHandler.shareDownload(uri, mime)
        }

        @JavascriptInterface fun retryDownload(id: String, url: String, name: String, mime: String) = runOnUiThread {
            val slotId = sessionManager.currentSlotId.coerceAtLeast(1)
            val ua = sessionManager.activeWebView()?.settings?.userAgentString ?: ""
            downloadHandler.retryDownload(id, slotId, ua, url, name, mime)
        }

        @JavascriptInterface fun openDownloadsFolder() = runOnUiThread {
            downloadHandler.openDownloadsFolder()
        }

        @JavascriptInterface fun saveTextFile(name: String, mime: String, text: String) = runOnUiThread {
            downloadHandler.saveTextFile(name, mime, text)
        }

        @JavascriptInterface fun saveClipboardAsFile(ext: String) = runOnUiThread {
            downloadHandler.saveClipboardText(ext)
        }

        @JavascriptInterface fun removeDownload(id: String) {
            SlotPrefs.removeDownload(this@MainActivity, id)
            runOnUiThread {
                dash.evaluateJavascript("window.onNativeDownloadsChanged && window.onNativeDownloadsChanged()", null)
            }
        }

        @JavascriptInterface fun clearDownloads() {
            SlotPrefs.clearDownloads(this@MainActivity)
            runOnUiThread {
                dash.evaluateJavascript("window.onNativeDownloadsChanged && window.onNativeDownloadsChanged()", null)
            }
        }

        @JavascriptInterface fun openWebViewPlayStore() = runOnUiThread {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.webview")))
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.webview")))
                } catch (_: Exception) {
                    toast("Play Store açılamadı")
                }
            }
        }

        @JavascriptInterface fun toast(msg: String) = runOnUiThread {
            this@MainActivity.toast(msg)
        }

        @JavascriptInterface fun copy(text: String) = runOnUiThread {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("multiclaude", text))
            this@MainActivity.toast("Kopyalandı")
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        sessionManager.destroyAll()
        downloadHandler.shutdown()
        updateManager.shutdown()
        try { dash.destroy() } catch (_: Exception) { }
        super.onDestroy()
    }
}
