package com.multiclaude

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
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
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.File

/**
 * MultiClaude (Sade Çoklu Hesap Sürümü):
 * - İzole WebView profilleri (slot_1..slot_12)
 * - Dosya indirme (HTTP/HTTPS DownloadManager + blob: + data:)
 * - Otomatik limit metni algılama (SCAN_JS) ve gerçek zamanlı alarm bildirimi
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
    private var pendingOpenSlot = 0
    private var dashReady = false
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val multiProfile get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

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

    // Açık oturumları her 8 sn'de bir limit mesajı için tarar
    private val scanner = object : Runnable {
        override fun run() {
            scanOpenSlots(showToast = false)
            handler.postDelayed(this, 8_000L)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun maxLiveWebViews(): Int = prefs.getInt("max_live", 4).coerceIn(2, 12)
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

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
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, u))
                } catch (_: Exception) { }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                loader.shouldInterceptRequest(request.url)

            override fun onPageFinished(view: WebView, url: String) {
                dashReady = true
                deliverPendingSlot()
            }
        }
        dash.addJavascriptInterface(Bridge(), "AndroidBridge")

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
        handler.postDelayed(scanner, 8_000L)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val slot = intent.getIntExtra("open_slot", 0)
        if (slot > 0) {
            pendingOpenSlot = slot
            deliverPendingSlot()
        }
    }

    private fun deliverPendingSlot() {
        if (!dashReady || pendingOpenSlot <= 0) return
        val s = pendingOpenSlot
        pendingOpenSlot = 0
        openSlot(s, "Hesap $s")
    }

    private fun scanOpenSlots(showToast: Boolean) {
        if (!dashReady || sessions.isEmpty()) {
            if (showToast) toast("Taranacak açık oturum yok")
            return
        }
        for ((id, w) in sessions.entries.toList()) {
            w.evaluateJavascript(SCAN_JS) { raw ->
                val txt = decodeJs(raw).trim()
                if (txt.isNotEmpty()) {
                    dash.evaluateJavascript(
                        "window.onNativeLimitText && window.onNativeLimitText($id, ${JSONObject.quote(txt)})",
                        null
                    )
                }
            }
        }
        if (showToast) toast("${sessions.size} açık oturum tarandı")
    }

    private fun decodeJs(raw: String?): String {
        if (raw == null || raw == "null") return ""
        return try {
            JSONObject("{\"v\":$raw}").optString("v", "")
        } catch (_: Exception) {
            raw.trim('"')
        }
    }

    private fun trimSessions(keepId: Int) {
        val limit = maxLiveWebViews()
        while (sessions.size >= limit && sessionOrder.isNotEmpty()) {
            val victim = sessionOrder.firstOrNull { it != keepId && it != currentSlotId } ?: break
            sessionOrder.remove(victim)
            val w = sessions.remove(victim) ?: continue
            webBox.removeView(w)
            try { w.destroy() } catch (_: Exception) { }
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

        // blob: indirmelerini yakalamak için köprü
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            try {
                WebViewCompat.addWebMessageListener(
                    w,
                    "MCBlobBridge",
                    setOf("https://claude.ai", "https://*.claude.ai")
                ) { _, message, _, _, _ ->
                    val dataStr = message.data ?: return@addWebMessageListener
                    handleBlobPayload(dataStr)
                }
            } catch (_: Exception) { }
        }

        w.setDownloadListener { url, ua, cd, mime, _ ->
            handleDownload(id, url, ua, cd, mime)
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

            override fun onPageFinished(view: WebView, url: String) {
                if (url.startsWith("https://claude.ai")) {
                    view.evaluateJavascript(HOOK_JS, null)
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

    // ---- Dosya İndirme (HTTP/HTTPS + blob: + data:) ----
    private fun handleDownload(id: Int, url: String, ua: String, cd: String?, mime: String?) {
        if (url.startsWith("blob:")) {
            fetchBlob(id, url)
            return
        }
        if (url.startsWith("data:")) {
            saveDataUrl(url)
            return
        }
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            toast("Desteklenmeyen indirme adresi")
            return
        }
        try {
            val cm = if (multiProfile) {
                ProfileStore.getInstance().getOrCreateProfile("slot_$id").cookieManager
            } else {
                CookieManager.getInstance()
            }
            val name = URLUtil.guessFileName(url, cd, mime)
            val req = DownloadManager.Request(Uri.parse(url))
                .addRequestHeader("Cookie", cm.getCookie(url) ?: "")
                .addRequestHeader("User-Agent", ua)
                .setMimeType(mime)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            val canPublic = Build.VERSION.SDK_INT >= 29 ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            if (canPublic) req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            else req.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, name)
            (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            toast("İndirme başladı: $name")
        } catch (_: Exception) {
            toast("İndirme başlatılamadı")
        }
    }

    private fun fetchBlob(id: Int, blobUrl: String) {
        val w = sessions[id] ?: return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            toast("Bu cihazın WebView'i blob indirmeyi desteklemiyor")
            return
        }
        val js = """(function(){try{
var b = window.__getBlob && window.__getBlob(${JSONObject.quote(blobUrl)});
if(!b){ MCBlobBridge.postMessage(JSON.stringify({err:'missing'})); return; }
var r = new FileReader();
r.onload = function(){
  MCBlobBridge.postMessage(JSON.stringify({
    name: window.__lastName || '',
    mime: b.type || 'application/octet-stream',
    data: r.result || ''
  }));
};
r.onerror = function(){ MCBlobBridge.postMessage(JSON.stringify({err:'read'})); };
r.readAsDataURL(b);
}catch(e){ MCBlobBridge.postMessage(JSON.stringify({err:String(e)})); }})();"""
        w.evaluateJavascript(js, null)
    }

    private fun handleBlobPayload(rawJson: String) {
        try {
            val o = JSONObject(rawJson)
            if (o.has("err")) {
                runOnUiThread { toast("Dosya indirilemedi") }
                return
            }
            val dataUrl = o.optString("data")
            val mime = o.optString("mime", "application/octet-stream")
            var name = o.optString("name", "").trim()
            val comma = dataUrl.indexOf(',')
            if (comma < 0) return
            val bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
            if (name.isBlank()) {
                val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
                name = "multiclaude-${System.currentTimeMillis()}.$ext"
            }
            saveBytesToDownloads(name, mime, bytes)
        } catch (_: Exception) {
            runOnUiThread { toast("Dosya kaydedilemedi") }
        }
    }

    private fun saveDataUrl(dataUrl: String) {
        try {
            val comma = dataUrl.indexOf(',')
            if (comma < 0) return
            val header = dataUrl.substring(5, comma)
            val isB64 = header.endsWith(";base64")
            val mime = header.substringBefore(';').ifBlank { "application/octet-stream" }
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
            val name = "multiclaude-${System.currentTimeMillis()}.$ext"
            val payload = dataUrl.substring(comma + 1)
            val bytes = if (isB64) Base64.decode(payload, Base64.DEFAULT) else Uri.decode(payload).toByteArray()
            saveBytesToDownloads(name, mime, bytes)
        } catch (_: Exception) {
            toast("Dosya kaydedilemedi")
        }
    }

    private fun saveBytesToDownloads(name: String, mime: String, bytes: ByteArray) {
        val safeName = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "multiclaude-file" }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    runOnUiThread { toast("İndirilenler'e kaydedildi: $safeName") }
                    return
                }
            }
            val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
            val f = File(dir, safeName)
            f.writeBytes(bytes)
            runOnUiThread { toast("Kaydedildi: ${f.name}") }
        } catch (_: Exception) {
            runOnUiThread { toast("Dosya kaydedilemedi") }
        }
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
        toast(if (nowPc) "Masaüstü görünümü açık" else "Mobil görünüm açık")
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
            if (url.startsWith("https://")) getOrCreateSession(id).loadUrl(url)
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
            Alarms.cancel(this@MainActivity, id)
            sessions[id]?.let {
                it.clearCache(true)
                it.loadUrl("https://claude.ai/")
            }
            toast("Hesap $id oturumu temizlendi")
        }

        @JavascriptInterface fun schedule(id: Int, epochMs: Double, title: String, body: String) {
            Alarms.schedule(this@MainActivity, id, epochMs.toLong(), title, body)
        }

        @JavascriptInterface fun cancel(id: Int) {
            Alarms.cancel(this@MainActivity, id)
        }

        @JavascriptInterface fun scanNow() = runOnUiThread {
            scanOpenSlots(showToast = true)
        }

        @JavascriptInterface fun getMaxLive(): Int = maxLiveWebViews()

        @JavascriptInterface fun setMaxLive(n: Int) {
            prefs.edit().putInt("max_live", n.coerceIn(2, 12)).apply()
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

        private const val HOOK_JS = """(function(){if(window.__bh)return;window.__bh=1;var m=new Map();var c=URL.createObjectURL;URL.createObjectURL=function(o){var u=c.call(URL,o);try{if(o instanceof Blob){m.set(u,o);if(m.size>10)m.delete(m.keys().next().value)}}catch(e){}return u};window.__getBlob=function(u){return m.get(u)};var oc=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){try{if(this.download)window.__lastName=this.download}catch(e){}return oc.apply(this,arguments)};})();"""

        private const val SCAN_JS = """(function(){try{var re=/[^\n]{0,70}(limit|reset|resets|try again|tekrar|sıfırlan|yenilen|aktif|kullanılabilir|until|kadar|reached|available|sonra)[^\n]{0,90}/ig;var timeRe=/\d{1,2}[:.]\d{2}|\d+\s*(saat|sa|dakika|dk|hours?|hrs?|minutes?|mins?)/i;var alerts=document.querySelectorAll('[role="alert"],[role="status"],[data-testid*="limit"],[class*="limit"],[class*="toast"],[class*="banner"],[class*="alert"]');var last='';for(var i=0;i<alerts.length;i++){var at=(alerts[i].innerText||'').trim();if(!at||at.length>400)continue;var m;re.lastIndex=0;while((m=re.exec(at))!==null){if(timeRe.test(m[0]))last=m[0];}if(last)return last;}var b=document.body;if(!b)return '';var txt=(b.innerText||'').slice(-3000);var m2;re.lastIndex=0;while((m2=re.exec(txt))!==null){if(timeRe.test(m2[0]))last=m2[0];}return last;}catch(e){return '';}})()"""
    }
}
