package com.multiclaude

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * MultiClaude (Sade Sürüm):
 * Yalnızca izole WebView profilleri ile çoklu claude.ai hesap yönetimi.
 * Sıralı sohbet, API katmanı, DOM enjeksiyonu veya ek servis içermez.
 */
class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("app", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var dash: WebView
    private lateinit var holder: LinearLayout
    private lateinit var webBox: FrameLayout
    private lateinit var barTitle: TextView
    private lateinit var barDesktop: TextView

    private val sessions = HashMap<Int, WebView>()
    private val sessionOrder = ArrayList<Int>()
    private val desktopSlots = HashSet<Int>()
    private val defaultUAs = HashMap<Int, String>()
    private var currentSlotId = 0
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val multiProfile get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val cb = fileCallback ?: return@registerForActivityResult
        fileCallback = null
        if (res.resultCode != RESULT_OK || res.data == null) {
            cb.onReceiveValue(null)
            return@registerForActivityResult
        }
        val d = res.data!!
        val uris = ArrayList<Uri>()
        d.data?.let { uris.add(it) }
        d.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        }
        cb.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun maxLiveWebViews(): Int = prefs.getInt("max_live", 4).coerceIn(2, 12)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0C0C0B"))
        }

        // Dashboard WebView (yerel index.html)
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
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, u))
                } catch (_: Exception) { }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                loader.shouldInterceptRequest(request.url)
        }
        dash.addJavascriptInterface(Bridge(), "AndroidBridge")

        // Oturum konteyneri (üst çubuk + aktif slot WebView)
        holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#0C0C0B"))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#141413"))
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }

        fun barBtn(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#F5F5F2"))
            textSize = 13f
            setPadding(dp(10), dp(7), dp(10), dp(7))
            setOnClickListener { onClick() }
        }

        val btnBack = barBtn("‹ Hesaplar") { hideSession() }
        barTitle = TextView(this).apply {
            text = "Claude"
            setTextColor(Color.parseColor("#F5F5F2"))
            textSize = 14f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnNew = barBtn("＋ Yeni") {
            if (currentSlotId > 0) sessions[currentSlotId]?.loadUrl("https://claude.ai/new")
        }
        barDesktop = barBtn("PC") { toggleDesktop(currentSlotId) }
        val btnReload = barBtn("↻") {
            if (currentSlotId > 0) sessions[currentSlotId]?.reload()
        }

        topBar.addView(btnBack)
        topBar.addView(barTitle)
        topBar.addView(btnNew)
        topBar.addView(barDesktop)
        topBar.addView(btnReload)

        webBox = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        holder.addView(
            topBar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        holder.addView(webBox)

        root.addView(dash, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            insets
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (holder.visibility == View.VISIBLE && currentSlotId > 0) {
                    val w = sessions[currentSlotId]
                    if (w != null && w.canGoBack()) {
                        w.goBack()
                    } else {
                        hideSession()
                    }
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        dash.loadUrl("https://appassets.androidplatform.net/assets/index.html")
    }

    private fun trimSessions(keepId: Int) {
        val limit = maxLiveWebViews()
        while (sessions.size >= limit && sessionOrder.isNotEmpty()) {
            val victim = sessionOrder.firstOrNull { it != keepId && it != currentSlotId } ?: break
            sessionOrder.remove(victim)
            val w = sessions.remove(victim) ?: continue
            webBox.removeView(w)
            try {
                w.destroy()
            } catch (_: Exception) { }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun getOrCreateSession(id: Int): WebView {
        sessions[id]?.let { existing ->
            sessionOrder.remove(id)
            sessionOrder.add(id)
            return existing
        }

        trimSessions(id)

        val w = WebView(this)
        if (multiProfile) {
            try {
                ProfileStore.getInstance().getOrCreateProfile("slot_$id")
                WebViewCompat.setProfile(w, "slot_$id")
            } catch (_: Exception) { }
        }

        w.setBackgroundColor(Color.parseColor("#0C0C0B"))
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = false
        }
        defaultUAs[id] = w.settings.userAgentString
        if (desktopSlots.contains(id)) {
            w.settings.userAgentString = DESKTOP_UA
        }

        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                val host = (u.host ?: "").lowercase()
                val allowed = listOf(
                    "claude.ai", "anthropic.com", "google.com", "gstatic.com",
                    "apple.com", "googleusercontent.com"
                )
                if (u.scheme == "https" && allowed.any { host == it || host.endsWith(".$it") }) {
                    return false
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, u))
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }

        w.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    val intent = params.createIntent()
                    filePicker.launch(intent)
                    true
                } catch (_: Exception) {
                    fileCallback = null
                    false
                }
            }
        }

        webBox.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        sessions[id] = w
        sessionOrder.add(id)
        w.loadUrl("https://claude.ai/")
        return w
    }

    private fun openSlot(id: Int, label: String) {
        currentSlotId = id
        barTitle.text = label.ifBlank { "Hesap $id" }
        barDesktop.setTextColor(
            Color.parseColor(if (desktopSlots.contains(id)) "#34D399" else "#F5F5F2")
        )
        val active = getOrCreateSession(id)
        for ((sid, w) in sessions) {
            w.visibility = if (sid == id) View.VISIBLE else View.GONE
        }
        active.visibility = View.VISIBLE
        holder.visibility = View.VISIBLE
    }

    private fun hideSession() {
        holder.visibility = View.GONE
    }

    private fun toggleDesktop(id: Int) {
        if (id <= 0) return
        val nowPc = if (desktopSlots.contains(id)) {
            desktopSlots.remove(id); false
        } else {
            desktopSlots.add(id); true
        }
        barDesktop.setTextColor(Color.parseColor(if (nowPc) "#34D399" else "#F5F5F2"))
        sessions[id]?.let { w ->
            w.settings.userAgentString = if (nowPc) DESKTOP_UA else (defaultUAs[id] ?: w.settings.userAgentString)
            w.reload()
        }
        Toast.makeText(this, if (nowPc) "Masaüstü görünümü açık" else "Mobil görünüm açık", Toast.LENGTH_SHORT).show()
    }

    inner class Bridge {
        @JavascriptInterface fun supported(): Boolean = multiProfile

        @JavascriptInterface fun openSlot(id: Int, label: String) = runOnUiThread {
            this@MainActivity.openSlot(id, label)
        }

        @JavascriptInterface fun hideSession() = runOnUiThread {
            this@MainActivity.hideSession()
        }

        @JavascriptInterface fun reload(id: Int) = runOnUiThread {
            sessions[id]?.reload()
        }

        @JavascriptInterface fun loadUrl(id: Int, url: String) = runOnUiThread {
            if (url.startsWith("https://")) {
                getOrCreateSession(id).loadUrl(url)
            }
        }

        @JavascriptInterface fun clearSlot(id: Int) = runOnUiThread {
            if (multiProfile) {
                try {
                    val p = ProfileStore.getInstance().getOrCreateProfile("slot_$id")
                    p.cookieManager.removeAllCookies(null)
                    p.webStorage.deleteAllData()
                } catch (_: Exception) { }
            } else {
                try { CookieManager.getInstance().removeAllCookies(null) } catch (_: Exception) { }
            }
            sessions[id]?.let {
                it.clearCache(true)
                it.loadUrl("https://claude.ai/")
            }
            Toast.makeText(this@MainActivity, "Hesap $id oturumu temizlendi", Toast.LENGTH_SHORT).show()
        }

        @JavascriptInterface fun getMaxLive(): Int = maxLiveWebViews()

        @JavascriptInterface fun setMaxLive(n: Int) {
            prefs.edit().putInt("max_live", n.coerceIn(2, 12)).apply()
        }

        @JavascriptInterface fun toast(msg: String) = runOnUiThread {
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
        }

        @JavascriptInterface fun copy(text: String) = runOnUiThread {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("multiclaude", text))
            Toast.makeText(this@MainActivity, "Kopyalandı", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        webBox.removeAllViews()
        sessions.values.forEach {
            try { it.destroy() } catch (_: Exception) { }
        }
        sessions.clear()
        sessionOrder.clear()
        try { dash.destroy() } catch (_: Exception) { }
        super.onDestroy()
    }

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
