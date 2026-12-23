package com.multiclaude

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.File

/**
 * İzole WebView oturum yöneticisi:
 * - ProfileStore tabanlı hesap izolasyonu (slot_1..slot_12)
 * - onRenderProcessGone ile çöken renderer'ı kurtarma
 * - Arka plandaki oturumları dondurma (per-view onPause/onResume)
 * - Kalıcı son URL ve Masaüstü/Mobil modu
 * - Görsel uzun basma menüsü (Kaydet / Kopyala / Paylaş)
 * - Doğrudan kamera + galeri/dosya seçimi
 */
class SessionManager(
    private val activity: Activity,
    private val webBox: FrameLayout,
    private val downloadHandler: DownloadHandler,
    private val multiProfile: () -> Boolean,
    private val onRequestFilePicker: (Intent) -> Unit,
    private val onLimitText: (Int, String) -> Unit,
    private val onAuthChanged: (Int, Boolean) -> Unit
) {
    private val sessions = HashMap<Int, WebView>()
    private val sessionOrder = ArrayList<Int>()
    private val defaultUAs = HashMap<Int, String>()

    var currentSlotId = 0
        private set

    var fileCallback: ValueCallback<Array<Uri>>? = null
    var pendingCameraUri: Uri? = null

    private fun toast(msg: String) {
        activity.runOnUiThread {
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
        }
    }

    fun hasSessions(): Boolean = sessions.isNotEmpty()
    fun activeWebView(): WebView? = sessions[currentSlotId]

    fun trimToLimit(keepId: Int) {
        val limit = SlotPrefs.getEffectiveMaxLive(activity)
        while (sessions.size >= limit && sessionOrder.isNotEmpty()) {
            val victim = sessionOrder.firstOrNull { it != keepId && it != currentSlotId } ?: break
            destroySlotView(victim)
        }
    }

    fun destroySlotView(id: Int) {
        sessionOrder.remove(id)
        val w = sessions.remove(id) ?: return
        defaultUAs.remove(id)
        webBox.removeView(w)
        try {
            w.stopLoading()
            w.onPause()
            w.destroy()
        } catch (_: Exception) { }
    }

    fun onTrimMemory() {
        for ((id, w) in sessions) {
            if (id != currentSlotId) {
                try { w.clearCache(false) } catch (_: Exception) { }
            }
        }
    }

    fun pauseInactiveSessions(activeId: Int) {
        for ((id, w) in sessions) {
            if (id == activeId) {
                w.visibility = View.VISIBLE
                try { w.onResume() } catch (_: Exception) { }
            } else {
                w.visibility = View.GONE
                try { w.onPause() } catch (_: Exception) { }
            }
        }
    }

    fun pauseAll() {
        for (w in sessions.values) {
            try { w.onPause() } catch (_: Exception) { }
        }
    }

    fun resumeActive() {
        if (currentSlotId > 0) {
            sessions[currentSlotId]?.let {
                try { it.onResume() } catch (_: Exception) { }
            }
        }
    }

    fun openSlot(id: Int): WebView {
        currentSlotId = id
        SlotPrefs.setLastActiveSlot(activity, id)
        val active = getOrCreateSession(id)
        pauseInactiveSessions(id)
        return active
    }

    fun hideActive() {
        sessions[currentSlotId]?.let {
            try { it.onPause() } catch (_: Exception) { }
        }
    }

    fun toggleDesktop(id: Int): Boolean {
        if (id <= 0) return false
        val nowPc = !SlotPrefs.isDesktop(activity, id)
        SlotPrefs.setDesktop(activity, id, nowPc)
        sessions[id]?.let { w ->
            w.settings.userAgentString = if (nowPc) DESKTOP_UA else (defaultUAs[id] ?: w.settings.userAgentString)
            w.reload()
        }
        toast(if (nowPc) "Masaüstü görünümü açık" else "Mobil görünüm açık")
        return nowPc
    }

    fun clearSlot(id: Int) {
        if (multiProfile()) {
            try {
                val p = ProfileStore.getInstance().getOrCreateProfile("slot_$id")
                p.cookieManager.removeAllCookies(null)
                p.webStorage.deleteAllData()
            } catch (_: Exception) { }
        } else {
            try { CookieManager.getInstance().removeAllCookies(null) } catch (_: Exception) { }
        }
        Alarms.cancel(activity, id)
        SlotPrefs.clearTimer(activity, id)
        SlotPrefs.setDesktop(activity, id, false)
        SlotPrefs.setLastUrl(activity, id, "https://claude.ai/")
        SlotPrefs.setNeedsAuth(activity, id, false)
        sessions[id]?.let {
            it.clearCache(true)
            it.clearHistory()
            it.settings.userAgentString = defaultUAs[id] ?: it.settings.userAgentString
            it.loadUrl("https://claude.ai/")
        }
        toast("Hesap $id oturumu temizlendi")
    }

    fun scanOpenSlots(showToast: Boolean, decodeJs: (String?) -> String) {
        if (sessions.isEmpty()) {
            if (showToast) toast("Taranacak açık oturum yok")
            return
        }
        for ((id, w) in sessions.entries.toList()) {
            w.evaluateJavascript(LimitScanner.SCAN_JS) { raw ->
                val txt = decodeJs(raw).trim()
                if (txt.isNotEmpty()) onLimitText(id, txt)
            }
            w.evaluateJavascript(LimitScanner.AUTH_JS) { raw ->
                val need = decodeJs(raw).trim() == "1"
                val prev = SlotPrefs.getSlot(activity, id)?.optBoolean("needsAuth", false) ?: false
                if (prev != need) {
                    SlotPrefs.setNeedsAuth(activity, id, need)
                    onAuthChanged(id, need)
                }
            }
        }
        if (showToast) toast("${sessions.size} açık oturum tarandı")
    }

    private fun createCameraOutputUri(): Uri? {
        return try {
            val dir = File(activity.cacheDir, "camera").apply { if (!exists()) mkdirs() }
            val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        } catch (_: Exception) {
            null
        }
    }

    private fun showImageLongClickMenu(slotId: Int, webView: WebView, imageUrl: String) {
        val options = arrayOf("Kaydet", "Bağlantıyı Kopyala", "Paylaş")
        AlertDialog.Builder(activity)
            .setTitle("Görsel İşlemleri")
            .setItems(options) { _, which ->
                val ua = webView.settings.userAgentString ?: ""
                when (which) {
                    0 -> {
                        if (imageUrl.startsWith("data:") || imageUrl.startsWith("blob:")) {
                            downloadHandler.handleDownload(slotId, webView, imageUrl, ua, null, "image/png")
                        } else {
                            downloadHandler.downloadWithCookieFallback(slotId, imageUrl, ua, shareAfter = false)
                        }
                    }
                    1 -> downloadHandler.copyUrl(imageUrl)
                    2 -> {
                        if (imageUrl.startsWith("https://") || imageUrl.startsWith("http://")) {
                            downloadHandler.downloadWithCookieFallback(slotId, imageUrl, ua, shareAfter = true)
                        } else {
                            downloadHandler.copyUrl(imageUrl)
                        }
                    }
                }
            }
            .setNegativeButton("Kapat", null)
            .show()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreateSession(id: Int): WebView {
        sessions[id]?.let { existing ->
            sessionOrder.remove(id)
            sessionOrder.add(id)
            return existing
        }

        trimToLimit(id)

        val w = WebView(activity)
        if (multiProfile()) {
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
        if (SlotPrefs.isDesktop(activity, id)) {
            w.settings.userAgentString = DESKTOP_UA
        }

        // Parçalı (chunked) blob indirme köprüsü
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            try {
                WebViewCompat.addWebMessageListener(
                    w,
                    "MCBlobBridge",
                    setOf("https://claude.ai", "https://*.claude.ai")
                ) { _, message, _, _, _ ->
                    val dataStr = message.data ?: return@addWebMessageListener
                    downloadHandler.handleBlobPayload(dataStr)
                }
            } catch (_: Exception) { }
        }

        w.setDownloadListener { url, ua, cd, mime, _ ->
            downloadHandler.handleDownload(id, w, url, ua, cd, mime)
        }

        // Görsel uzun basma menüsü
        w.setOnLongClickListener {
            val res = w.hitTestResult
            if (res.type == WebView.HitTestResult.IMAGE_TYPE ||
                res.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
            ) {
                val imgUrl = res.extra
                if (!imgUrl.isNullOrBlank()) {
                    showImageLongClickMenu(id, w, imgUrl)
                    return@setOnLongClickListener true
                }
            }
            false
        }

        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                val scheme = (u.scheme ?: "").lowercase()
                if (scheme == "javascript" || scheme == "file") return true
                val host = (u.host ?: "").lowercase()
                val allowed = listOf(
                    "claude.ai", "anthropic.com", "google.com", "gstatic.com",
                    "apple.com", "googleusercontent.com", "cloudflare.com"
                )
                if (scheme == "https" && allowed.any { host == it || host.endsWith(".$it") }) {
                    return false
                }
                return try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, u))
                    true
                } catch (_: Exception) {
                    false
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                if (url != null && url.startsWith("https://claude.ai")) {
                    SlotPrefs.setLastUrl(activity, id, url)
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url.startsWith("https://claude.ai") || url.contains(".claude.ai")) {
                    if (url.startsWith("https://claude.ai")) {
                        SlotPrefs.setLastUrl(activity, id, url)
                    }
                    view.evaluateJavascript(DownloadHandler.HOOK_JS, null)
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // OOM/renderer çökmesinde tüm uygulama kapanmasın; sadece o slot kurtarılsın.
                val wasActive = (id == currentSlotId)
                destroySlotView(id)
                if (wasActive) {
                    toast("Oturum yenileniyor (bellek kurtarma)...")
                    val recovered = getOrCreateSession(id)
                    pauseInactiveSessions(id)
                    recovered.visibility = View.VISIBLE
                }
                return true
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
                pendingCameraUri = null

                val options = arrayOf("Dosya Yöneticisi", "Galeri (Fotoğraf / Video)", "Kamera ile Çek")
                var launched = false
                val allowMulti = params.mode == FileChooserParams.MODE_OPEN_MULTIPLE

                AlertDialog.Builder(activity)
                    .setTitle("Yükle")
                    .setItems(options) { _, which ->
                        try {
                            val targetIntent: Intent = when (which) {
                                0 -> Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                                    addCategory(Intent.CATEGORY_OPENABLE)
                                    type = "*/*"
                                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMulti || true)
                                }
                                1 -> Intent(Intent.ACTION_GET_CONTENT).apply {
                                    addCategory(Intent.CATEGORY_OPENABLE)
                                    type = "image/*"
                                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMulti || true)
                                }
                                else -> {
                                    val camUri = createCameraOutputUri()
                                    if (camUri == null) {
                                        toast("Kamera açılamadı")
                                        return@setItems
                                    }
                                    pendingCameraUri = camUri
                                    Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                                        putExtra(MediaStore.EXTRA_OUTPUT, camUri)
                                        addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                }
                            }
                            launched = true
                            onRequestFilePicker(targetIntent)
                        } catch (_: Exception) {
                            try {
                                launched = true
                                onRequestFilePicker(params.createIntent())
                            } catch (_: Exception) {
                                launched = false
                                fileCallback?.onReceiveValue(null)
                                fileCallback = null
                                pendingCameraUri = null
                                toast("Dosya seçici açılamadı")
                            }
                        }
                    }
                    .setNegativeButton("İptal", null)
                    .setOnDismissListener {
                        if (!launched) {
                            fileCallback?.onReceiveValue(null)
                            fileCallback = null
                            pendingCameraUri = null
                        }
                    }
                    .show()
                return true
            }
        }

        webBox.addView(
            w,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        sessions[id] = w
        sessionOrder.add(id)
        w.loadUrl(SlotPrefs.getLastUrl(activity, id))
        return w
    }

    fun destroyAll() {
        webBox.removeAllViews()
        sessions.values.forEach {
            try { it.destroy() } catch (_: Exception) { }
        }
        sessions.clear()
        sessionOrder.clear()
        defaultUAs.clear()
    }

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
