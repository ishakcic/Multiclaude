package com.multiclaude

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.app.DownloadManager
import android.app.ForegroundServiceStartNotAllowedException
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import java.io.ByteArrayOutputStream
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.text.InputType
import android.widget.EditText
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.text.SimpleDateFormat
import java.util.concurrent.Executors
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

class MainActivity : FragmentActivity() {

    private val prefs by lazy { getSharedPreferences("app", MODE_PRIVATE) }
    private lateinit var dash: WebView
    private lateinit var holder: FrameLayout
    private lateinit var webs: FrameLayout
    private lateinit var progress: ProgressBar
    private lateinit var lockView: FrameLayout

    private val sessions = HashMap<Int, WebView>()
    private val sessionOrder = ArrayList<Int>()
    private val desktopSlots = HashSet<Int>()
    private val defaultUAs = HashMap<Int, String>()
    private var current = 0
    private var dashReady = false
    private var pendingSlot = 0
    private var pendingUnified = false
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var micReq: PermissionRequest? = null
    private var foreground = false

    // Paylaşım / dış kaynaklı içerik
    private var shareText: String? = null
    private var shareUri: Uri? = null
    private val shareUris = ArrayList<Uri>()
    private var shareAnnouncePending = false
    private var pendingFileUri: Uri? = null
    private val errorSlots = HashSet<Int>()
    private val pageLoadingSlots = HashSet<Int>()
    private val shotLock = Any()
    private var lastShotUri = ""
    private val saveExecutor = Executors.newSingleThreadExecutor()
    private var shotObserver: ContentObserver? = null
    private var netCb: ConnectivityManager.NetworkCallback? = null

    private var needsLock = false
    private var credInFlight = false
    private var leftAt = 0L
    private var decoyMode = false
    private var decoyInput: EditText? = null
    private var decoyBtn: Button? = null

    // Birleşik Sıralı Sohbet (Unified Chat) aktif işi & ek dosyalar
    data class PendingFile(val name: String, val mime: String, val size: Long, val uri: Uri)
    private val unifiedFiles = ArrayList<PendingFile>()
    private var unifiedMsgId = 0
    private var unifiedSlotId = 0
    private var unifiedBaselineCount = 0
    private var unifiedLastText = ""
    private var unifiedStableTicks = 0
    private var unifiedStartedAt = 0L
    private var unifiedSent = false
    private var unifiedFilesInjected = false
    private var unifiedRunner: Runnable? = null

    private val localProjectPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Throwable) { }
        Thread {
            val info = scanTreeUri(treeUri)
            runOnUiThread {
                if (!isDestroyed && !isFinishing && dashReady) {
                    dash.evaluateJavascript(
                        "window.onNativeLocalProject && window.onNativeLocalProject(${JSONObject.quote(info.toString())})",
                        null
                    )
                }
            }
        }.start()
    }

    private fun scanTreeUri(treeUri: Uri): JSONObject {
        val out = JSONObject()
        val filesArr = JSONArray()
        var folderName = "Yerel Proje"
        val summarySb = StringBuilder()
        try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            folderName = docId.substringAfterLast(':').substringAfterLast('/').ifBlank { "Yerel Proje" }
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val proj = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            )
            contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
                val entries = ArrayList<Triple<String, String, Long>>()
                while (c.moveToNext() && entries.size < 60) {
                    val dId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    if (name.startsWith(".")) continue
                    val mime = c.getString(2) ?: ""
                    val size = c.getLong(3)
                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    entries.add(Triple(name, if (isDir) "dir" else dId, size))
                }
                entries.sortWith(compareBy({ it.second != "dir" }, { it.first.lowercase() }))
                for ((name, kindOrId, size) in entries) {
                    val isDir = kindOrId == "dir"
                    summarySb.append(if (isDir) "[D] " else "- ").append(name).append('\n')
                    val item = JSONObject().put("name", name).put("isDir", isDir).put("size", size)
                    if (!isDir) {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, kindOrId)
                        item.put("uri", fileUri.toString())
                    }
                    filesArr.put(item)
                }
            }
        } catch (_: Throwable) { }
        out.put("name", folderName)
        out.put("treeUri", treeUri.toString())
        out.put("summary", summarySb.toString().trim().take(700))
        out.put("files", filesArr)
        return out
    }

    private var pendingInAppKind = ""
    private var cameraOutputUri: Uri? = null
    private val inAppPickerPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        try {
            if (dashReady) dash.evaluateJavascript("window.onNativeResumed && window.onNativeResumed()", null)
            if ((ok || hasMediaPermission()) && pendingInAppKind.isNotEmpty()) loadInAppFiles(pendingInAppKind)
            else if (pendingInAppKind == "files") loadInAppFiles("files")
            else if (pendingInAppKind.isNotEmpty()) toast("Dahili seçici için depolama/galeri izni gerekli")
        } catch (_: Throwable) { }
    }
    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = cameraOutputUri
        cameraOutputUri = null
        if (ok && u != null) {
            try {
                if (unifiedFiles.size >= 5) {
                    toast("En fazla 5 dosya eklenebilir")
                    return@registerForActivityResult
                }
                val meta = queryFileMeta(u)
                unifiedFiles.add(meta)
                notifyUnifiedFiles()
            } catch (_: Throwable) {
                toast("Çekilen fotoğraf eklenemedi")
            }
        }
    }
    private val unifiedPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        try {
            val d = r.data
            if (r.resultCode == RESULT_OK && d != null) {
                val uris = ArrayList<Uri>()
                val cd = d.clipData
                if (cd != null && cd.itemCount > 0) {
                    for (i in 0 until cd.itemCount) {
                        try { uris.add(cd.getItemAt(i).uri) } catch (_: Throwable) { }
                    }
                } else d.data?.let { uris.add(it) }
                for (u in uris) {
                    if (unifiedFiles.size >= 5) break
                    val meta = queryFileMeta(u)
                    if (meta.size > 15L * 1024 * 1024) {
                        toast("${meta.name} çok büyük (maks 15 MB)")
                        continue
                    }
                    unifiedFiles.add(meta)
                }
                notifyUnifiedFiles()
            }
        } catch (_: Throwable) {
            toast("Seçilen dosya okunamadı")
        }
    }

    private fun queryFileMeta(u: Uri): PendingFile {
        var name = "dosya-" + System.currentTimeMillis()
        var size = 0L
        var mime = contentResolver.getType(u) ?: ""
        try {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (_: Exception) { }
        if (size <= 0L) {
            try {
                contentResolver.openAssetFileDescriptor(u, "r")?.use { afd ->
                    if (afd.length > 0L) size = afd.length
                }
            } catch (_: Throwable) { }
        }
        if (mime.isBlank() || mime == "application/octet-stream") {
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext.isNotEmpty()) {
                mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            } else {
                mime = "application/octet-stream"
            }
        }
        return PendingFile(name, mime, size, u)
    }

    private fun makeThumb(u: Uri, mime: String, targetPx: Int = 160): String {
        if (!mime.startsWith("image/")) return ""
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, opts) }
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return ""
            var sample = 1
            while (opts.outWidth / sample > targetPx || opts.outHeight / sample > targetPx) sample *= 2
            val dec = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, dec) } ?: return ""
            val bos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 55, bos)
            bmp.recycle()
            "data:image/jpeg;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        } catch (_: Throwable) { "" }
    }

    private fun notifyUnifiedFiles() {
        val snap = unifiedFiles.toList()
        Thread {
            val arr = JSONArray()
            for (f in snap) {
                val o = JSONObject().put("name", f.name).put("mime", f.mime).put("size", f.size)
                val th = makeThumb(f.uri, f.mime)
                if (th.isNotEmpty()) o.put("thumb", th)
                arr.put(o)
            }
            runOnUiThread {
                if (!isDestroyed && !isFinishing && dashReady) {
                    dash.evaluateJavascript("window.onUnifiedFiles && window.onUnifiedFiles(${JSONObject.quote(arr.toString())})", null)
                }
            }
        }.start()
    }

    private var webCameraOutputUri: Uri? = null
    private val webCameraLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = webCameraOutputUri
        webCameraOutputUri = null
        if (ok && u != null) {
            fileCb?.onReceiveValue(arrayOf(u))
        } else {
            fileCb?.onReceiveValue(null)
        }
        fileCb = null
    }

    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        val uris: Array<Uri>? = if (r.resultCode == RESULT_OK && d != null) {
            val cd = d.clipData
            if (cd != null && cd.itemCount > 0) Array(cd.itemCount) { i -> cd.getItemAt(i).uri }
            else d.data?.let { arrayOf(it) }
        } else null
        fileCb?.onReceiveValue(uris)
        fileCb = null
    }
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!hasMediaPermission() && !prefs.getBoolean("asked_media", false)) {
            prefs.edit().putBoolean("asked_media", true).apply()
            val mp = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
            try { pendingInAppKind = ""; inAppPickerPerm.launch(mp) } catch (_: Throwable) { }
        }
    }
    private val micPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        micReq?.let { if (ok) it.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) else it.deny() }
        micReq = null
    }
    private val ssPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        try {
            if (ok || hasMediaPermission()) {
                registerShotObserver()
            } else {
                prefs.edit().putBoolean("sswatch", false).apply()
                if (dashReady) dash.evaluateJavascript("window.onNativeSettingReset && window.onNativeSettingReset('sswatch', false)", null)
                toast("Ekran görüntüsü asistanı için galeri izni gerekli")
            }
        } catch (_: Throwable) { }
    }
    private val termuxPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        try {
            if (!ok) toast("İzin verilmediyse Uygulama Ayarları > İzinler bölümünden açabilirsiniz")
            if (dashReady) dash.evaluateJavascript("window.onNativeTermuxPerm && window.onNativeTermuxPerm($ok)", null)
        } catch (_: Throwable) { }
    }
    private val credLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        credInFlight = false
        leftAt = SystemClock.elapsedRealtime()
        if (r.resultCode == RESULT_OK) {
            needsLock = false
            lockView.visibility = View.GONE
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var tick = 0
    private val genSince = HashMap<Int, Long>()

    // Ön plandayken açık oturumları tarar: yanıt durumu her 3 sn, limit metni her 9 sn.
    private val scanner = object : Runnable {
        override fun run() {
            if (!foreground) return
            tick++
            val doLimit = tick % 3 == 0
            for ((id, w) in sessions.entries.toList()) {
                w.evaluateJavascript(GEN_JS) { r -> onGeneration(id, r == "true") }
                if (doLimit) {
                    w.evaluateJavascript(SCAN_JS) { r ->
                        if (!isDestroyed && !isFinishing && dashReady) {
                            dash.evaluateJavascript(
                                "window.onNativeLimitText && window.onNativeLimitText($id, ${JSONObject.quote(decodeJs(r))})", null
                            )
                        }
                    }
                    w.evaluateJavascript(AUTH_JS) { r ->
                        val st = decodeJs(r)
                        if (st.isNotEmpty() && !isDestroyed && !isFinishing && dashReady) {
                            dash.evaluateJavascript("window.onNativeAuthState && window.onNativeAuthState($id, ${JSONObject.quote(st)})", null)
                        }
                    }
                }
            }
            handler.postDelayed(this, 3000)
        }
    }

    private fun onGeneration(id: Int, generating: Boolean) {
        val since = genSince[id]
        if (generating) {
            if (since == null) genSince[id] = System.currentTimeMillis()
            return
        }
        if (since == null) return
        genSince.remove(id)
        val longEnough = System.currentTimeMillis() - since >= 5000
        val watching = foreground && holder.visibility == View.VISIBLE && current == id
        if (longEnough && !watching && id != unifiedSlotId && prefs.getBoolean("gennotify", true)) {
            ResetReceiver.show(
                this, id, Automation.label(this, id) + " yanıtı tamamladı",
                "Claude cevabını bitirdi. Açmak için dokun.", "done", "Yanıt tamamlandı"
            )
        }
    }

    private fun decodeJs(r: String?): String = try {
        (JSONTokener(r ?: "null").nextValue() as? String) ?: ""
    } catch (_: Exception) { "" }

    // Pano izleyici kullanıcı isteğiyle kapatıldı.

    override fun onResume() {
        super.onResume()
        foreground = true
        try { Alarms.audit(this) } catch (_: Throwable) { }
        if (dashReady) dash.evaluateJavascript("window.onNativeResumed && window.onNativeResumed()", null)
        handler.removeCallbacks(scanner)
        handler.postDelayed(scanner, 3000)
    }

    override fun onPause() {
        foreground = false
        handler.removeCallbacks(scanner)
        super.onPause()
    }

    private val multiProfile get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    private fun lockEnabled() = prefs.getBoolean("lock", false)
    private fun maxLiveWebViews() = prefs.getInt("max_live", 4).coerceIn(2, 12)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun copyText(label: String, t: String) =
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, t))

    private fun applySecure() {
        if (prefs.getBoolean("secure", false)) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                getSharedPreferences("app", MODE_PRIVATE).edit()
                    .putString("last_crash", sw.toString().take(4000))
                    .commit()
            } catch (_: Throwable) { }
            prevHandler?.uncaughtException(t, e)
        }
        super.onCreate(savedInstanceState)
        if (Termux.sessionSecret.isEmpty()) {
            Termux.sessionSecret = java.util.UUID.randomUUID().toString()
        }
        applySecure()

        val root = FrameLayout(this)
        dash = WebView(this)
        webs = FrameLayout(this)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = ColorStateList.valueOf(0xFFD97757.toInt())
        }
        holder = FrameLayout(this).apply { visibility = View.INVISIBLE }
        holder.addView(webs, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        holder.addView(progress, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))

        lockView = FrameLayout(this).apply {
            setBackgroundColor(0xFF0C0C0B.toInt())
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(TextView(context).apply {
                    text = "MultiClaude kilitli"
                    setTextColor(Color.WHITE)
                    textSize = 18f
                    gravity = Gravity.CENTER
                    setPadding(0, 0, 0, dp(16))
                })
                addView(Button(context).apply {
                    text = "Biyometrik / Ekran Kilidi ile Aç"
                    setOnClickListener { promptUnlock() }
                })
                val pinBox = EditText(context).apply {
                    hint = "Alternatif / Gizli PIN"
                    setHintTextColor(0xFF9C9A92.toInt())
                    setTextColor(Color.WHITE)
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                    gravity = Gravity.CENTER
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    visibility = if ((prefs.getString("decoyPin", "") ?: "").isNotEmpty()) View.VISIBLE else View.GONE
                }
                decoyInput = pinBox
                addView(pinBox, LinearLayout.LayoutParams(dp(200), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
                val pBtn = Button(context).apply {
                    text = "PIN ile Giriş"
                    visibility = pinBox.visibility
                    setOnClickListener {
                        val entered = pinBox.text?.toString() ?: ""
                        val savedDecoy = prefs.getString("decoyPin", "") ?: ""
                        if (savedDecoy.isNotEmpty() && entered == savedDecoy) {
                            pinBox.setText("")
                            decoyMode = true
                            prefs.edit().putBoolean("decoy_active", true).apply()
                            needsLock = false
                            lockView.visibility = View.GONE
                            dash.evaluateJavascript("window.onNativeDecoy && window.onNativeDecoy(true)", null)
                        } else {
                            toast("Hatalı PIN")
                        }
                    }
                }
                decoyBtn = pBtn
                addView(pBtn)
            }
            addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        root.addView(dash, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        root.addView(holder, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(lockView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        dash.settings.javaScriptEnabled = true
        dash.settings.domStorageEnabled = true
        dash.setBackgroundColor(0xFF0C0C0B.toInt())
        dash.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.host == "appassets.androidplatform.net") return false
                try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) { }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? {
                val resp = loader.shouldInterceptRequest(request.url) ?: return null
                val p = request.url.path ?: ""
                if (p.endsWith(".js", true) || p.endsWith(".mjs", true)) {
                    return android.webkit.WebResourceResponse(
                        "application/javascript",
                        "utf-8",
                        resp.statusCode,
                        resp.reasonPhrase,
                        resp.responseHeaders,
                        resp.data
                    )
                }
                return resp
            }

            override fun onPageFinished(view: WebView, url: String) {
                dashReady = true
                deliverPending()
            }
        }
        dash.addJavascriptInterface(Bridge(), "AndroidBridge")
        Notes.onChange = {
            runOnUiThread { dash.evaluateJavascript("window.onNativeNotes && window.onNativeNotes()", null) }
        }
        Automation.onChange = {
            runOnUiThread { dash.evaluateJavascript("window.onNativeCommands && window.onNativeCommands()", null) }
        }
        Termux.onResult = { id, out, err, code, msg ->
            runOnUiThread {
                dash.evaluateJavascript(
                    "window.onNativeTermux && window.onNativeTermux($id, ${JSONObject.quote(out)}, ${JSONObject.quote(err)}, $code, ${JSONObject.quote(msg)})",
                    null
                )
            }
        }
        dash.loadUrl("https://appassets.androidplatform.net/assets/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    lockView.visibility == View.VISIBLE -> Unit
                    holder.visibility == View.VISIBLE -> {
                        val w = sessions[current]
                        if (w != null && w.canGoBack()) w.goBack()
                        else dash.evaluateJavascript("closeFS()", null)
                    }
                    else -> {
                        dash.evaluateJavascript("window.onNativeBack ? window.onNativeBack() : false") { r ->
                            if (r != "true") {
                                moveTaskToBack(true)
                            }
                        }
                    }
                }
            }
        })

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            try { notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) } catch (_: Throwable) { }
        } else if (!hasMediaPermission() && !prefs.getBoolean("asked_media", false)) {
            prefs.edit().putBoolean("asked_media", true).apply()
            val mp = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
            try { inAppPickerPerm.launch(mp) } catch (_: Throwable) { }
        }

        registerNetworkWatcher()
        if (prefs.getBoolean("sswatch", false)) registerShotObserver()

        decoyMode = prefs.getBoolean("decoy_active", false)
        needsLock = lockEnabled()
        try { handleIntent(intent) } catch (_: Throwable) { }

        val lastCrash = prefs.getString("last_crash", "") ?: ""
        if (lastCrash.isNotEmpty()) {
            prefs.edit().remove("last_crash").apply()
            AlertDialog.Builder(this)
                .setTitle("Önceki Çökme Raporu")
                .setMessage(lastCrash.take(1500))
                .setPositiveButton("Kopyala") { _, _ ->
                    copyText("crash", lastCrash)
                    toast("Hata raporu panoya kopyalandı")
                }
                .setNegativeButton("Kapat", null)
                .show()
        }
    }

    private fun registerNetworkWatcher() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            var wasLost = false
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) { wasLost = true }
                override fun onAvailable(network: Network) {
                    if (!wasLost) return
                    wasLost = false
                    runOnUiThread {
                        if (dashReady) dash.evaluateJavascript("window.onNativeNetwork && window.onNativeNetwork(true)", null)
                        for (id in errorSlots.toList()) {
                            sessions[id]?.loadUrl("https://claude.ai/")
                        }
                        errorSlots.clear()
                    }
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            netCb = cb
        } catch (_: Exception) { }
    }

    private fun hasMediaPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= 34 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
        ) return true
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun registerShotObserver() {
        if (shotObserver != null || !hasMediaPermission()) return
        val obs = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                super.onChange(selfChange, uri)
                if (!foreground || !dashReady || !prefs.getBoolean("sswatch", false)) return
                checkLatestScreenshot()
            }
        }
        try {
            contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, obs)
            shotObserver = obs
        } catch (_: Throwable) { }
    }

    private fun unregisterShotObserver() {
        shotObserver?.let { try { contentResolver.unregisterContentObserver(it) } catch (_: Exception) { } }
        shotObserver = null
    }

    private fun checkLatestScreenshot() {
        Thread {
            try {
                val proj = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_ADDED)
                val nowSec = System.currentTimeMillis() / 1000L
                contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    proj,
                    "${MediaStore.Images.Media.DATE_ADDED} >= ?",
                    arrayOf((nowSec - 15).toString()),
                    "${MediaStore.Images.Media.DATE_ADDED} DESC"
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val id = c.getLong(0)
                        val name = c.getString(1) ?: ""
                        if (name.contains("screenshot", true) || name.contains("ekran", true)) {
                            val u = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString()).toString()
                            val isNew = synchronized(shotLock) {
                                if (u != lastShotUri) { lastShotUri = u; true } else false
                            }
                            if (isNew) {
                                runOnUiThread {
                                    if (!isDestroyed && !isFinishing && dashReady) {
                                        dash.evaluateJavascript(
                                            "window.onNativeScreenshot && window.onNativeScreenshot(${JSONObject.quote(u)}, ${JSONObject.quote(name)})",
                                            null
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) { }
        }.start()
    }

    // ---- Dış kaynaklı intent'ler: bildirim, kısayol, widget, paylaşım, otomasyon ----
    private fun handleIntent(i: Intent?) {
        if (i == null) return
        when (i.action) {
            "com.multiclaude.SHARE" -> {
                shareText = i.getStringExtra("share_text")
                shareUri = i.getStringExtra("share_uri")?.let { Uri.parse(it) }
                shareUris.clear()
                i.getStringArrayListExtra("share_uris")?.forEach { s ->
                    try { shareUris.add(Uri.parse(s)) } catch (_: Exception) { }
                }
                if (shareUris.isEmpty() && shareUri != null) shareUris.add(shareUri!!)
                if (shareText != null || shareUris.isNotEmpty()) shareAnnouncePending = true
            }
            Automation.ACT_OPEN -> if (Automation.valid(this, i)) pendingSlot = Automation.num(i, "slot")
            else -> {
                if (i.getBooleanExtra("open_unified", false)) pendingUnified = true
                else pendingSlot = i.getIntExtra("slot", 0)
            }
        }
        deliverPending()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun deliverPending() {
        if (!dashReady) return
        if (pendingUnified) {
            pendingUnified = false
            dash.evaluateJavascript("window.onNativeOpenUnified && window.onNativeOpenUnified()", null)
        }
        if (pendingSlot > 0) {
            dash.evaluateJavascript("window.onNativeOpenSlot && window.onNativeOpenSlot($pendingSlot)", null)
            pendingSlot = 0
        }
        if (shareAnnouncePending) {
            shareAnnouncePending = false
            val suffix = when (shareUris.size) {
                0 -> ""
                1 -> "\n[1 ek dosya/resim]"
                else -> "\n[${shareUris.size} ek dosya/resim]"
            }
            val preview = (shareText ?: "") + suffix
            dash.evaluateJavascript("window.onNativeShare && window.onNativeShare(${JSONObject.quote(preview.take(300))})", null)
        }
    }

    // ---- Kilit (BiometricPrompt + Gizli PIN) ----
    private fun unlockReal() {
        decoyMode = false
        prefs.edit().putBoolean("decoy_active", false).apply()
        needsLock = false
        lockView.visibility = View.GONE
        dash.evaluateJavascript("window.onNativeDecoy && window.onNativeDecoy(false)", null)
    }

    private fun promptUnlock() {
        if (credInFlight) return
        val bm = BiometricManager.from(this)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (bm.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS) {
            credInFlight = true
            lockView.visibility = View.VISIBLE
            val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    credInFlight = false
                    leftAt = SystemClock.elapsedRealtime()
                    unlockReal()
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    credInFlight = false
                }
            })
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle("MultiClaude Kilidi")
                .setSubtitle("Devam etmek için kimliğinizi doğrulayın")
                .setAllowedAuthenticators(authenticators)
                .build()
            try {
                prompt.authenticate(info)
                return
            } catch (_: Exception) {
                credInFlight = false
            }
        }
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val i = if (lockEnabled() && km.isDeviceSecure)
            @Suppress("DEPRECATION") km.createConfirmDeviceCredentialIntent("MultiClaude", "Devam etmek için kilidi aç")
        else null
        if (i == null) { unlockReal(); return }
        lockView.visibility = View.VISIBLE
        credInFlight = true
        credLauncher.launch(i)
    }

    override fun onStart() {
        super.onStart()
        if (credInFlight) return
        if (!lockEnabled()) {
            needsLock = false
            lockView.visibility = View.GONE
            return
        }
        if (!needsLock && leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > 30_000) needsLock = true
        if (needsLock) {
            lockView.visibility = View.VISIBLE
            promptUnlock()
        }
    }

    override fun onStop() {
        leftAt = SystemClock.elapsedRealtime()
        super.onStop()
    }

    // ---- Dosya & fotoğraf seçici ----
    private fun buildPickIntent(params: WebChromeClient.FileChooserParams, action: String = Intent.ACTION_OPEN_DOCUMENT): Intent {
        val mimes = params.acceptTypes.filter { it.contains("/") }
        val i = Intent(action).addCategory(Intent.CATEGORY_OPENABLE)
        i.type = if (mimes.size == 1) mimes[0] else "*/*"
        if (mimes.size > 1) i.putExtra(Intent.EXTRA_MIME_TYPES, mimes.toTypedArray())
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return i
    }

    private fun launchUnifiedDocPicker(mime: String) {
        val kind = if (mime.startsWith("image/")) "images" else "files"
        val candidates = ArrayList<Intent>()
        if (mime.startsWith("image/")) {
            if (Build.VERSION.SDK_INT >= 33) {
                candidates.add(Intent(MediaStore.ACTION_PICK_IMAGES).apply {
                    type = "image/*"
                    putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, (5 - unifiedFiles.size).coerceIn(1, 5))
                })
            }
            val getImg = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val pickGallery = Intent(Intent.ACTION_PICK).apply {
                setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            val chooser = Intent.createChooser(getImg, "Fotoğraf Seç").apply {
                putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(pickGallery))
            }
            candidates.add(chooser)
            candidates.add(pickGallery)
            candidates.add(getImg)
        } else {
            val openDoc = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val getContent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            candidates.add(openDoc)
            candidates.add(Intent.createChooser(getContent, "Dosya Seç"))
            candidates.add(getContent)
        }
        for (c in candidates) {
            try {
                unifiedPicker.launch(c)
                return
            } catch (_: Throwable) { }
        }
        openInAppPicker(kind)
    }

    private fun launchUnifiedCamera() {
        try {
            if (unifiedFiles.size >= 5) {
                toast("En fazla 5 dosya eklenebilir")
                return
            }
            val dir = File(cacheDir, "camera").apply { mkdirs() }
            val photoFile = File(dir, "cam_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", photoFile)
            cameraOutputUri = uri
            cameraLauncher.launch(uri)
        } catch (_: Throwable) {
            cameraOutputUri = null
            toast("Kamera açılamadı")
        }
    }

    private fun openInAppPicker(kind: String) {
        try {
            pendingInAppKind = kind
            if (kind == "images" && !hasMediaPermission()) {
                val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
                inAppPickerPerm.launch(perm)
                return
            }
            loadInAppFiles(kind)
        } catch (_: Throwable) {
            toast("Dahili seçici açılamadı")
        }
    }

    private fun guessMimeFromName(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun loadInAppFiles(kind: String, dirPath: String = "") {
        Thread {
            val arr = JSONArray()
            val seenKeys = HashSet<String>()
            var activePath = dirPath
            try {
                if (kind == "images") {
                    val proj = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.SIZE, MediaStore.Images.Media.MIME_TYPE)
                    contentResolver.query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        proj, null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC"
                    )?.use { c ->
                        var count = 0
                        while (c.moveToNext() && count < 60) {
                            val id = c.getLong(0)
                            val name = c.getString(1) ?: "resim.jpg"
                            val size = c.getLong(2)
                            val mime = c.getString(3) ?: "image/jpeg"
                            val key = "${name.lowercase()}|$size"
                            if (!seenKeys.add(key)) continue
                            val u = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                            val o = JSONObject().put("name", name).put("size", size).put("mime", mime).put("uri", u.toString())
                            val th = makeThumb(u, mime, 160)
                            if (th.isNotEmpty()) o.put("thumb", th)
                            arr.put(o)
                            count++
                        }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val rootDir = Environment.getExternalStorageDirectory()
                    val curDir = if (activePath.isNotBlank()) File(activePath) else rootDir
                    val canBrowseDir = curDir != null && curDir.exists() && curDir.isDirectory && curDir.canRead()
                    if (canBrowseDir && curDir != null) {
                        activePath = curDir.absolutePath
                        val parent = curDir.parentFile
                        if (parent != null && rootDir != null && curDir.absolutePath != rootDir.absolutePath) {
                            arr.put(JSONObject().put("name", ".. Üst Klasör").put("isDir", true).put("path", parent.absolutePath).put("size", 0L).put("mime", "inode/directory"))
                        }
                        val children = curDir.listFiles()?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
                        for (f in children) {
                            if (f.name.startsWith(".")) continue
                            if (f.isDirectory) {
                                arr.put(JSONObject().put("name", f.name).put("isDir", true).put("path", f.absolutePath).put("size", 0L).put("mime", "inode/directory"))
                            } else {
                                val key = "${f.name.lowercase()}|${f.length()}"
                                if (!seenKeys.add(key)) continue
                                val u = try { FileProvider.getUriForFile(this, "$packageName.fileprovider", f) } catch (_: Throwable) { Uri.fromFile(f) }
                                arr.put(JSONObject().put("name", f.name).put("isDir", false).put("size", f.length()).put("mime", guessMimeFromName(f.name)).put("uri", u.toString()))
                            }
                            if (arr.length() >= 150) break
                        }
                    }
                    // Eğer klasör erişimi kısıtlıysa MediaStore.Files üzerinden tüm erişilebilir dosyaları getir
                    if (arr.length() == 0) {
                        activePath = ""
                        try {
                            val proj = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.MIME_TYPE)
                            val sel = "${MediaStore.Files.FileColumns.SIZE} > 0"
                            contentResolver.query(
                                MediaStore.Files.getContentUri("external"),
                                proj, sel, null, "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
                            )?.use { c ->
                                while (c.moveToNext() && arr.length() < 80) {
                                    val id = c.getLong(0)
                                    val name = c.getString(1) ?: continue
                                    val size = c.getLong(2)
                                    val mimeRaw = c.getString(3)
                                    val mime = if (!mimeRaw.isNullOrBlank() && mimeRaw != "application/octet-stream") mimeRaw else guessMimeFromName(name)
                                    if (!seenKeys.add("${name.lowercase()}|$size")) continue
                                    val u = Uri.withAppendedPath(MediaStore.Files.getContentUri("external"), id.toString())
                                    arr.put(JSONObject().put("name", name).put("isDir", false).put("size", size).put("mime", mime).put("uri", u.toString()))
                                }
                            }
                        } catch (_: Throwable) { }
                    }
                }
            } catch (_: Throwable) { }
            val hasAll = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
            runOnUiThread {
                try {
                    dash.evaluateJavascript("window.onNativeInAppPicker && window.onNativeInAppPicker(${JSONObject.quote(kind)}, ${JSONObject.quote(arr.toString())}, ${JSONObject.quote(activePath)}, $hasAll)", null)
                } catch (_: Throwable) { }
            }
        }.start()
    }

    private fun launchWebSystemPicker(kind: String, allowMultiple: Boolean): Boolean {
        val candidates = ArrayList<Intent>()
        if (kind == "images") {
            if (Build.VERSION.SDK_INT >= 33) {
                candidates.add(Intent(MediaStore.ACTION_PICK_IMAGES).apply {
                    type = "image/*"
                    if (allowMultiple) putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 5)
                })
            }
            val getImg = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val pickGallery = Intent(Intent.ACTION_PICK).apply {
                setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
            }
            candidates.add(Intent.createChooser(getImg, "Fotoğraf Seç").apply {
                putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(pickGallery))
            })
            candidates.add(pickGallery)
            candidates.add(getImg)
        } else {
            val openDoc = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val getContent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            candidates.add(openDoc)
            candidates.add(Intent.createChooser(getContent, "Dosya Seç"))
            candidates.add(getContent)
        }
        for (c in candidates) {
            try {
                picker.launch(c)
                return true
            } catch (_: Throwable) { }
        }
        return false
    }

    private fun launchWebCamera() {
        try {
            val dir = File(cacheDir, "camera").apply { mkdirs() }
            val photoFile = File(dir, "cam_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", photoFile)
            webCameraOutputUri = uri
            webCameraLauncher.launch(uri)
        } catch (_: Throwable) {
            webCameraOutputUri = null
            fileCb?.onReceiveValue(null)
            fileCb = null
            toast("Kamera açılamadı")
        }
    }

    private fun showGeminiWebFileSheet(params: WebChromeClient.FileChooserParams) {
        val allowMultiple = params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        val dlg = Dialog(this)
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        var handled = false

        val bg = GradientDrawable().apply {
            setColor(0xFF1E1F20.toInt())
            val r = dp(28).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(dp(16), dp(10), dp(16), dp(22))
        }

        // Drag handle
        val handle = View(this).apply {
            background = GradientDrawable().apply {
                setColor(0x44FFFFFF)
                cornerRadius = dp(4).toFloat()
            }
        }
        root.addView(handle, LinearLayout.LayoutParams(dp(38), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(16)
        })

        // 4 squircle cards (Fotoğraflar, Kamera, Dosyalar, İndirilenler)
        val cardsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 4f
        }
        fun makeCard(icon: String, label: String, onClick: () -> Unit): LinearLayout {
            val cardBg = GradientDrawable().apply {
                setColor(0xFF282A2C.toInt())
                cornerRadius = dp(20).toFloat()
                setStroke(1, 0xFF3C4043.toInt())
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = cardBg
                setPadding(dp(4), dp(14), dp(4), dp(14))
                isClickable = true
                isFocusable = true
                addView(TextView(context).apply {
                    text = icon
                    textSize = 22f
                    gravity = Gravity.CENTER
                })
                addView(TextView(context).apply {
                    text = label
                    textSize = 11.5f
                    setTextColor(0xFFE3E3E3.toInt())
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setPadding(0, dp(6), 0, 0)
                })
                setOnClickListener {
                    handled = true
                    dlg.dismiss()
                    onClick()
                }
            }
        }

        val lpCard = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        }
        val lpCardLast = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

        cardsRow.addView(makeCard("🖼", "Fotoğraflar") {
            if (!launchWebSystemPicker("images", allowMultiple)) {
                openNativeWebInAppPicker("images")
            }
        }, lpCard)
        cardsRow.addView(makeCard("📷", "Kamera") {
            launchWebCamera()
        }, lpCard)
        cardsRow.addView(makeCard("📎", "Dosyalar") {
            if (!launchWebSystemPicker("files", allowMultiple)) {
                openNativeWebInAppPicker("files")
            }
        }, lpCard)
        cardsRow.addView(makeCard("📁", "İndirilenler") {
            openNativeWebInAppPicker("files")
        }, lpCardLast)
        root.addView(cardsRow)

        // Divider + list row for in-app 3-col gallery
        root.addView(View(this).apply {
            setBackgroundColor(0xFF3C4043.toInt())
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
            topMargin = dp(14)
            bottomMargin = dp(8)
        })

        val galRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isClickable = true
            isFocusable = true
            addView(TextView(context).apply {
                text = "🖼"
                textSize = 20f
                setPadding(0, 0, dp(14), 0)
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = "Uygulama İçi Galeri"
                    textSize = 14f
                    setTextColor(0xFFE3E3E3.toInt())
                })
                addView(TextView(context).apply {
                    text = "Son fotoğrafları ızgara görünümünde seç"
                    textSize = 11.5f
                    setTextColor(0xFFC4C7C5.toInt())
                })
            })
            setOnClickListener {
                handled = true
                dlg.dismiss()
                openNativeWebInAppPicker("images")
            }
        }
        root.addView(galRow)

        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        dlg.setOnDismissListener {
            if (!handled) {
                fileCb?.onReceiveValue(null)
                fileCb = null
            }
        }
        dlg.show()
    }

    private fun openNativeWebInAppPicker(kind: String, dirPath: String = "") {
        if (kind == "images" && !hasMediaPermission()) {
            toast("Galeri görünümü için Fotoğraf / Galeri izni gerekli; Ayarlar'dan açabilirsiniz.")
            fileCb?.onReceiveValue(null)
            fileCb = null
            return
        }
        data class PickEntry(val name: String, val size: Long, val mime: String, val uri: Uri, val thumbBytes: ByteArray?, val isDir: Boolean = false, val path: String = "")
        Thread {
            val list = ArrayList<PickEntry>()
            val seenKeys = HashSet<String>()
            var activePath = dirPath
            try {
                if (kind == "images") {
                    val proj = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.SIZE, MediaStore.Images.Media.MIME_TYPE)
                    contentResolver.query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        proj, null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC"
                    )?.use { c ->
                        while (c.moveToNext() && list.size < 45) {
                            val id = c.getLong(0)
                            val name = c.getString(1) ?: "resim.jpg"
                            val size = c.getLong(2)
                            val mime = c.getString(3) ?: "image/jpeg"
                            if (!seenKeys.add("${name.lowercase()}|$size")) continue
                            val u = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                            var tb: ByteArray? = null
                            try {
                                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, opts) }
                                if (opts.outWidth > 0 && opts.outHeight > 0) {
                                    var sample = 1
                                    while (opts.outWidth / sample > 220 || opts.outHeight / sample > 220) sample *= 2
                                    val dec = BitmapFactory.Options().apply { inSampleSize = sample }
                                    val bmp = contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, dec) }
                                    if (bmp != null) {
                                        val bos = ByteArrayOutputStream()
                                        bmp.compress(Bitmap.CompressFormat.JPEG, 65, bos)
                                        bmp.recycle()
                                        tb = bos.toByteArray()
                                    }
                                }
                            } catch (_: Throwable) { }
                            list.add(PickEntry(name, size, mime, u, tb))
                        }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val rootDir = Environment.getExternalStorageDirectory()
                    val curDir = if (activePath.isNotBlank()) File(activePath) else rootDir
                    if (curDir != null && curDir.exists() && curDir.isDirectory && curDir.canRead()) {
                        activePath = curDir.absolutePath
                        val parent = curDir.parentFile
                        if (parent != null && rootDir != null && curDir.absolutePath != rootDir.absolutePath) {
                            list.add(PickEntry(".. Üst Klasör", 0L, "inode/directory", Uri.EMPTY, null, true, parent.absolutePath))
                        }
                        val children = curDir.listFiles()?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
                        for (f in children) {
                            if (f.name.startsWith(".")) continue
                            if (f.isDirectory) {
                                list.add(PickEntry(f.name, 0L, "inode/directory", Uri.EMPTY, null, true, f.absolutePath))
                            } else {
                                if (!seenKeys.add("${f.name.lowercase()}|${f.length()}")) continue
                                val u = try { FileProvider.getUriForFile(this, "$packageName.fileprovider", f) } catch (_: Throwable) { null } ?: continue
                                list.add(PickEntry(f.name, f.length(), guessMimeFromName(f.name), u, null, false, f.absolutePath))
                            }
                            if (list.size >= 150) break
                        }
                    }
                    if (list.isEmpty()) {
                        activePath = ""
                        val proj = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.MIME_TYPE)
                        contentResolver.query(
                            MediaStore.Files.getContentUri("external"),
                            proj, "${MediaStore.Files.FileColumns.SIZE} > 0", null, "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
                        )?.use { c ->
                            while (c.moveToNext() && list.size < 80) {
                                val id = c.getLong(0)
                                val name = c.getString(1) ?: continue
                                val size = c.getLong(2)
                                val mimeRaw = c.getString(3)
                                val mime = if (!mimeRaw.isNullOrBlank() && mimeRaw != "application/octet-stream") mimeRaw else guessMimeFromName(name)
                                if (!seenKeys.add("${name.lowercase()}|$size")) continue
                                val u = Uri.withAppendedPath(MediaStore.Files.getContentUri("external"), id.toString())
                                list.add(PickEntry(name, size, mime, u, null))
                            }
                        }
                    }
                }
            } catch (_: Throwable) { }

            runOnUiThread {
                if (list.isEmpty()) {
                    fileCb?.onReceiveValue(null)
                    fileCb = null
                    toast(if (kind == "images") "Galeride fotoğraf bulunamadı" else "İndirilenlerde dosya bulunamadı")
                    return@runOnUiThread
                }
                val dlg = Dialog(this)
                dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
                var picked = false
                val bg = GradientDrawable().apply {
                    setColor(0xFF1E1F20.toInt())
                    val r = dp(26).toFloat()
                    cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                }
                val root = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg
                    setPadding(dp(16), dp(14), dp(16), dp(16))
                }
                val header = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 0, 0, dp(12))
                    addView(TextView(context).apply {
                        text = if (kind == "images") "📷 Son Fotoğraflar" else (if (activePath.isNotBlank()) "📁 $activePath" else "📁 Tüm Dosyalar")
                        textSize = 15f
                        setTextColor(Color.WHITE)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    addView(TextView(context).apply {
                        text = "✕"
                        textSize = 16f
                        setTextColor(0xFFC4C7C5.toInt())
                        setPadding(dp(10), dp(4), dp(4), dp(4))
                        setOnClickListener { dlg.dismiss() }
                    })
                }
                root.addView(header)

                if (kind != "images" && Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                    val permBtn = TextView(this).apply {
                        text = "🔓 Tüm klasörleri görmek için dosya erişim izni ver"
                        textSize = 12f
                        setTextColor(0xFF38BDF8.toInt())
                        gravity = Gravity.CENTER
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        background = GradientDrawable().apply {
                            setColor(0x2238BDF8)
                            cornerRadius = dp(12).toFloat()
                            setStroke(1, 0x5538BDF8)
                        }
                        setOnClickListener {
                            dlg.dismiss()
                            try {
                                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                            } catch (_: Exception) {
                                try { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (_: Exception) { }
                            }
                        }
                    }
                    root.addView(permBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    })
                }

                val scroll = ScrollView(this)
                if (kind == "images") {
                    val grid = GridLayout(this).apply { columnCount = 3 }
                    val tileW = (resources.displayMetrics.widthPixels - dp(48)) / 3
                    for (entry in list) {
                        val iv = ImageView(this).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            setBackgroundColor(0xFF282A2C.toInt())
                            if (entry.thumbBytes != null) {
                                setImageBitmap(BitmapFactory.decodeByteArray(entry.thumbBytes, 0, entry.thumbBytes.size))
                            }
                            setOnClickListener {
                                picked = true
                                dlg.dismiss()
                                fileCb?.onReceiveValue(arrayOf(entry.uri))
                                fileCb = null
                            }
                        }
                        val lp = GridLayout.LayoutParams().apply {
                            width = tileW
                            height = tileW
                            setMargins(dp(3), dp(3), dp(3), dp(3))
                        }
                        grid.addView(iv, lp)
                    }
                    scroll.addView(grid)
                } else {
                    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    for (entry in list) {
                        val rowBg = GradientDrawable().apply {
                            setColor(0xFF282A2C.toInt())
                            cornerRadius = dp(14).toFloat()
                            setStroke(1, 0xFF3C4043.toInt())
                        }
                        val icon = when {
                            entry.isDir -> "📁"
                            entry.mime.startsWith("image/") -> "🖼"
                            entry.name.endsWith(".zip", true) || entry.name.endsWith(".rar", true) || entry.name.endsWith(".7z", true) -> "📦"
                            entry.name.endsWith(".pdf", true) -> "📕"
                            else -> "📄"
                        }
                        val sz = if (entry.isDir) "Klasör" else if (entry.size >= 1048576L) String.format("%.1f MB", entry.size / 1048576.0) else "${maxOf(1L, entry.size / 1024L)} KB"
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = rowBg
                            setPadding(dp(12), dp(10), dp(12), dp(10))
                            addView(TextView(context).apply {
                                text = icon
                                textSize = 18f
                                setPadding(0, 0, dp(10), 0)
                            })
                            addView(LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                                addView(TextView(context).apply {
                                    text = entry.name
                                    textSize = 13f
                                    setTextColor(0xFFE3E3E3.toInt())
                                    maxLines = 1
                                    ellipsize = TextUtils.TruncateAt.END
                                })
                                addView(TextView(context).apply {
                                    text = sz
                                    textSize = 10.5f
                                    setTextColor(0xFFC4C7C5.toInt())
                                })
                            })
                            setOnClickListener {
                                picked = true
                                dlg.dismiss()
                                if (entry.isDir) {
                                    openNativeWebInAppPicker("files", entry.path)
                                } else {
                                    fileCb?.onReceiveValue(arrayOf(entry.uri))
                                    fileCb = null
                                }
                            }
                        }
                        col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = dp(6)
                        })
                    }
                    scroll.addView(col)
                }
                val maxH = (resources.displayMetrics.heightPixels * 0.62f).toInt()
                root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH))
                dlg.setContentView(root)
                dlg.window?.apply {
                    setBackgroundDrawableResource(android.R.color.transparent)
                    setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    setGravity(Gravity.BOTTOM)
                }
                dlg.setOnDismissListener {
                    if (!picked) {
                        fileCb?.onReceiveValue(null)
                        fileCb = null
                    }
                }
                dlg.show()
            }
        }.start()
    }

    // ---- Metin / dosya kaydetme ----
    private fun fetchBlob(id: Int, url: String) {
        val w = sessions[id]
        if (w == null || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            toast("Bu cihazın WebView'i blob indirmeyi desteklemiyor")
            return
        }
        val js = "(async function(u){try{var b=(window.__getBlob&&window.__getBlob(u))||await (await fetch(u)).blob();" +
            "var n=window.__lastName||'';var rd=new FileReader();" +
            "rd.onloadend=function(){NativeBlob.postMessage(JSON.stringify({name:n,mime:b.type||'',data:String(rd.result).split(',')[1]||''}))};" +
            "rd.readAsDataURL(b)}catch(e){NativeBlob.postMessage(JSON.stringify({error:String(e)}))}})(" +
            JSONObject.quote(url) + ")"
        w.evaluateJavascript(js, null)
    }

    private fun saveDataUrl(url: String) {
        try {
            val comma = url.indexOf(',')
            val header = url.substring(5, comma)
            val mime = header.substringBefore(';')
            val body = url.substring(comma + 1)
            val bytes = if (header.contains("base64")) Base64.decode(body, Base64.DEFAULT) else Uri.decode(body).toByteArray()
            var name = "multiclaude-" + System.currentTimeMillis()
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { name += ".$it" }
            finishSave(name, mime, bytes)
        } catch (_: Exception) { toast("Dosya kaydedilemedi") }
    }

    private fun onBlobMessage(raw: String?) {
        if (raw == null) return
        try {
            val o = JSONObject(raw)
            if (o.has("error")) { toast("Dosya okunamadı"); return }
            val mime = o.optString("mime")
            val data = o.optString("data")
            if (data.isEmpty()) { toast("Boş dosya"); return }
            var name = o.optString("name")
            if (name.isBlank()) name = "multiclaude-" + System.currentTimeMillis()
            if (!name.contains('.')) MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { name += ".$it" }
            finishSave(name.replace(Regex("[\\\\/:*?\"<>|]"), "_"), mime, Base64.decode(data, Base64.DEFAULT))
        } catch (_: Exception) { toast("Dosya kaydedilemedi") }
    }

    private fun saveBytes(name: String, mime: String, bytes: ByteArray): Pair<String, Uri?>? {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime.ifEmpty { "application/octet-stream" })
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return null
                try {
                    val os = contentResolver.openOutputStream(uri) ?: throw IllegalStateException("no stream")
                    os.use { it.write(bytes) }
                } catch (e: Exception) {
                    try { contentResolver.delete(uri, null, null) } catch (_: Exception) { }
                    throw e
                }
                Pair("İndirilenler/$name", uri)
            } else {
                val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
                val f = File(dir, name)
                f.writeBytes(bytes)
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
                Pair(f.path, uri)
            }
        } catch (_: Exception) { null }
    }

    private fun finishSave(name: String, mime: String, bytes: ByteArray) {
        val r = saveBytes(name, mime, bytes)
        if (r == null) { toast("Dosya kaydedilemedi"); return }
        val uri = r.second
        Files.add(this, name, uri?.toString() ?: r.first, mime, bytes.size)
        val b = AlertDialog.Builder(this).setTitle("Kaydedildi").setMessage(r.first).setNegativeButton("Tamam", null)
        if (uri != null) {
            b.setPositiveButton("Aç") { _, _ -> viewUri(uri, mime) }
            b.setNeutralButton("Paylaş") { _, _ -> shareUriOut(uri, mime) }
        }
        b.show()
    }

    private fun installApkFile(apk: File) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            toast("APK kurulumu için 'Bilinmeyen uygulamalara izin ver' ayarını açın")
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (_: Exception) { }
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apk)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (_: Exception) {
            try {
                finishSave("MultiClaude-guncelleme.apk", "application/vnd.android.package-archive", apk.readBytes())
            } catch (_: Exception) {
                toast("Güncelleme dosyası açılamadı")
            }
        }
    }

    private fun viewUri(uri: Uri, mime: String) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime.ifEmpty { "*/*" })
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (_: Exception) { toast("Açacak uygulama yok") }
    }

    private fun shareUriOut(uri: Uri, mime: String) {
        try {
            val i = Intent(Intent.ACTION_SEND).setType(mime.ifEmpty { "*/*" })
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Paylaş"))
        } catch (_: Exception) { toast("Paylaşılamadı") }
    }

    private fun fileUri(u: String): Uri? {
        if (u.startsWith("dm:")) {
            val id = u.substring(3).toLongOrNull() ?: return null
            return (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).getUriForDownloadedFile(id)
        }
        return if (u.startsWith("content://")) Uri.parse(u) else null
    }

    // ---- İndirme ----
    private fun handleDownload(id: Int, url: String, ua: String, cd: String?, mime: String?) {
        if (url.startsWith("blob:")) { fetchBlob(id, url); return }
        if (url.startsWith("data:")) { saveDataUrl(url); return }
        when (prefs.getString("dlmode", "ask")) {
            "builtin" -> startBuiltinDownload(id, url, ua, cd, mime)
            "external" -> openExternal(url)
            else -> {
                val name = URLUtil.guessFileName(url, cd, mime)
                AlertDialog.Builder(this)
                    .setTitle("İndirme")
                    .setMessage(name)
                    .setPositiveButton("Telefona indir") { _, _ -> startBuiltinDownload(id, url, ua, cd, mime) }
                    .setNeutralButton("Harici uygulama") { _, _ -> openExternal(url) }
                    .setNegativeButton("İptal", null)
                    .show()
            }
        }
    }

    private fun startBuiltinDownload(id: Int, url: String, ua: String, cd: String?, mime: String?) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) { toast("Desteklenmeyen indirme adresi"); return }
        try {
            val cm = if (multiProfile) ProfileStore.getInstance().getOrCreateProfile("slot_$id").cookieManager
                     else CookieManager.getInstance()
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
            val did = (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            Files.add(this, name, "dm:$did", mime ?: "", 0)
            toast("İndirme başladı")
        } catch (_: Exception) {
            toast("İndirme başlatılamadı")
        }
    }

    private fun openExternal(url: String) {
        copyText("url", url)
        try {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(url)), "İndirme uygulamasını seç"))
            toast("Bağlantı panoya da kopyalandı")
        } catch (_: Exception) {
            toast("Uygun uygulama bulunamadı, bağlantı panoya kopyalandı")
        }
    }

    // ---- Metni sohbet kutusuna yaz (paylaşım / prompt şablonu) ----
    private fun injectText(id: Int, text: String, attempt: Int = 0) {
        if (attempt > 14) {
            copyText("multiclaude", text)
            toast("Metin panoya kopyalandı, mesaj kutusuna yapıştır")
            return
        }
        val w = sessions[id]
        if (w == null) {
            handler.postDelayed({ injectText(id, text, attempt + 1) }, 1000)
            return
        }
        val js = "(function(t){try{var el=document.querySelector('div[contenteditable=\"true\"]')||document.querySelector('textarea');" +
            "if(!el)return 'no';el.focus();" +
            "if(el.tagName==='TEXTAREA'){var s=Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set;s.call(el,t);el.dispatchEvent(new Event('input',{bubbles:true}));}" +
            "else{document.execCommand('insertText',false,t);if(!(el.innerText||'').trim()){el.innerHTML='';var p=document.createElement('p');p.textContent=t;el.appendChild(p);}el.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:t}));}return 'ok'}catch(e){return 'err'}})(" + JSONObject.quote(text) + ")"
        w.evaluateJavascript(js) { r ->
            if (r == null || !r.contains("ok")) handler.postDelayed({ injectText(id, text, attempt + 1) }, 1000)
        }
    }

    // ---- Birleşik Sıralı Sohbet Motoru ----
    private fun stopUnifiedPolling() {
        unifiedRunner?.let { handler.removeCallbacks(it) }
        unifiedRunner = null
    }

    private fun injectUnifiedFilesInto(w: WebView, onDone: () -> Unit) {
        if (unifiedFiles.isEmpty()) { onDone(); return }
        val filesSnapshot = unifiedFiles.toList()
        Thread {
            val encoded = ArrayList<Triple<String, String, String>>()
            val compress = prefs.getBoolean("imgcompress", true)
            for (f in filesSnapshot) {
                try {
                    var bytes = contentResolver.openInputStream(f.uri)?.use { it.readBytes() } ?: continue
                    var outName = f.name
                    var outMime = f.mime
                    if (compress && f.mime.startsWith("image/") && bytes.size > 600_000 && f.mime != "image/gif") {
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null) {
                            val maxDim = 1600
                            val scaled = if (bmp.width > maxDim || bmp.height > maxDim) {
                                val r = minOf(maxDim.toFloat() / bmp.width, maxDim.toFloat() / bmp.height)
                                Bitmap.createScaledBitmap(bmp, (bmp.width * r).toInt().coerceAtLeast(1), (bmp.height * r).toInt().coerceAtLeast(1), true)
                            } else bmp
                            val bos = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 82, bos)
                            if (scaled !== bmp) scaled.recycle()
                            bmp.recycle()
                            val comp = bos.toByteArray()
                            if (comp.size < bytes.size) {
                                bytes = comp
                                outMime = "image/jpeg"
                                if (!outName.endsWith(".jpg", true) && !outName.endsWith(".jpeg", true)) {
                                    outName = outName.substringBeforeLast('.') + ".jpg"
                                }
                            }
                        }
                    }
                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    encoded.add(Triple(outName, outMime, b64))
                } catch (_: Throwable) { }
            }
            runOnUiThread {
                w.evaluateJavascript("window.__uFiles=[];", null)
                for ((name, mime, b64) in encoded) {
                    w.evaluateJavascript("window.__uCur={name:${JSONObject.quote(name)},mime:${JSONObject.quote(mime)},chunks:[]};", null)
                    var pos = 0
                    val step = 180_000
                    while (pos < b64.length) {
                        val end = minOf(b64.length, pos + step)
                        val chunk = b64.substring(pos, end)
                        w.evaluateJavascript("window.__uCur.chunks.push(${JSONObject.quote(chunk)});", null)
                        pos = end
                    }
                    w.evaluateJavascript("window.__uFiles.push(window.__uCur);", null)
                }
                w.evaluateJavascript(UNIFIED_ATTACH_JS) {
                    handler.postDelayed({ onDone() }, 900)
                }
            }
        }.start()
    }

    private fun startUnifiedSend(msgId: Int, slotId: Int, prompt: String, targetUrl: String) {
        stopUnifiedPolling()
        unifiedMsgId = msgId
        unifiedSlotId = slotId
        unifiedLastText = ""
        unifiedStableTicks = 0
        unifiedStartedAt = System.currentTimeMillis()
        unifiedSent = false
        unifiedFilesInjected = unifiedFiles.isEmpty()

        val w = sessionView(slotId)
        w.onResume()
        w.resumeTimers()
        val curUrl = w.url ?: ""
        var navDelay = 300L
        if (targetUrl == "NEW") {
            if (!curUrl.contains("/new")) {
                w.loadUrl("https://claude.ai/new")
                navDelay = 1400L
            }
        } else if (targetUrl.startsWith("https://claude.ai/chat/") && curUrl != targetUrl) {
            w.loadUrl(targetUrl)
            navDelay = 1400L
        }

        val runner = object : Runnable {
            private fun dispatchPromptJs() {
                val sendJs = UNIFIED_SEND_JS.replace("__PROMPT__", JSONObject.quote(prompt))
                w.evaluateJavascript(sendJs) { resRaw ->
                    if (unifiedMsgId != msgId) return@evaluateJavascript
                    val elapsedNow = System.currentTimeMillis() - unifiedStartedAt
                    val res = decodeJs(resRaw)
                    if (res.startsWith("OK:")) {
                        unifiedSent = true
                        unifiedBaselineCount = res.substringAfter("OK:").toIntOrNull() ?: 0
                        dash.evaluateJavascript(
                            "window.onUnifiedStatus && window.onUnifiedStatus($msgId, $slotId, 'sent')", null
                        )
                    } else if (res == "LOGIN" && elapsedNow > 6000) {
                        stopUnifiedPolling()
                        dash.evaluateJavascript(
                            "window.onUnifiedError && window.onUnifiedError($msgId, $slotId, 'Bu hesapta oturum açık değil. Karttan giriş yapın.')", null
                        )
                        return@evaluateJavascript
                    }
                    handler.postDelayed(this, 450)
                }
            }

            override fun run() {
                if (unifiedMsgId != msgId || unifiedSlotId != slotId) return
                val elapsed = System.currentTimeMillis() - unifiedStartedAt
                if (elapsed > 180_000) {
                    stopUnifiedPolling()
                    dash.evaluateJavascript(
                        "window.onUnifiedError && window.onUnifiedError($msgId, $slotId, 'Zaman aşımı: yanıt alınamadı.')", null
                    )
                    return
                }
                if (pageLoadingSlots.contains(slotId) && elapsed < 12_000) {
                    handler.postDelayed(this, 400)
                    return
                }

                // 1) Limit kontrolü
                w.evaluateJavascript(SCAN_JS) { limRaw ->
                    if (unifiedMsgId != msgId) return@evaluateJavascript
                    val limTxt = decodeJs(limRaw)
                    if (limTxt.isNotBlank() && (!unifiedSent || elapsed > 2500)) {
                        stopUnifiedPolling()
                        dash.evaluateJavascript(
                            "window.onUnifiedLimit && window.onUnifiedLimit($msgId, $slotId, ${JSONObject.quote(limTxt)})", null
                        )
                        return@evaluateJavascript
                    }

                    if (!unifiedFilesInjected) {
                        w.evaluateJavascript("(function(){return !!(document.querySelector('div[contenteditable=true]')||document.querySelector('textarea'));})()") { readyRaw ->
                            if (unifiedMsgId != msgId) return@evaluateJavascript
                            if (readyRaw == "true") {
                                unifiedFilesInjected = true
                                injectUnifiedFilesInto(w) {
                                    if (unifiedMsgId == msgId) handler.postDelayed(this, 1200)
                                }
                            } else {
                                handler.postDelayed(this, 500)
                            }
                        }
                        return@evaluateJavascript
                    }

                    if (!unifiedSent) {
                        if (unifiedFiles.isNotEmpty() && elapsed < 15_000) {
                            w.evaluateJavascript(
                                """(function(){var b=document.querySelector('button[aria-label*="Send"],button[aria-label*="Gönder"],button[data-testid="send-button"],button[type="submit"]');return !!(b&&!b.disabled);})()"""
                            ) { readySend ->
                                if (unifiedMsgId != msgId) return@evaluateJavascript
                                if (readySend != "true") {
                                    handler.postDelayed(this, 500)
                                    return@evaluateJavascript
                                }
                                dispatchPromptJs()
                            }
                            return@evaluateJavascript
                        }
                        dispatchPromptJs()
                    } else {
                        // 3) Yanıtı canlı oku
                        val pollJs = UNIFIED_POLL_JS.replace("__BASE__", unifiedBaselineCount.toString())
                        w.evaluateJavascript(pollJs) { pollRaw ->
                            if (unifiedMsgId != msgId) return@evaluateJavascript
                            val jsonStr = decodeJs(pollRaw)
                            try {
                                val obj = JSONObject(jsonStr)
                                val count = obj.optInt("count", 0)
                                val gen = obj.optBoolean("gen", false)
                                val text = obj.optString("text", "")
                                val chatUrl = obj.optString("url", "")
                                val hasNew = count > unifiedBaselineCount || text.isNotEmpty()
                                if (hasNew && text != unifiedLastText) {
                                    unifiedLastText = text
                                    unifiedStableTicks = 0
                                    dash.evaluateJavascript(
                                        "window.onUnifiedStream && window.onUnifiedStream($msgId, $slotId, ${JSONObject.quote(text)}, false, ${JSONObject.quote(chatUrl)})", null
                                    )
                                } else if (hasNew && !gen && text.isNotEmpty()) {
                                    unifiedStableTicks++
                                }

                                if (!hasNew && !gen && elapsed > 30_000) {
                                    stopUnifiedPolling()
                                    dash.evaluateJavascript(
                                        "window.onUnifiedError && window.onUnifiedError($msgId, $slotId, 'Yanıt alınamadı. Hesap kartından oturumu kontrol edip tekrar deneyin.')", null
                                    )
                                    return@evaluateJavascript
                                }
                                if (hasNew && !gen && text.isNotEmpty() && unifiedStableTicks >= 2) {
                                    stopUnifiedPolling()
                                    if (unifiedFiles.isNotEmpty()) {
                                        unifiedFiles.clear()
                                        notifyUnifiedFiles()
                                    }
                                    dash.evaluateJavascript(
                                        "window.onUnifiedStream && window.onUnifiedStream($msgId, $slotId, ${JSONObject.quote(text)}, true, ${JSONObject.quote(chatUrl)})", null
                                    )
                                    return@evaluateJavascript
                                }
                            } catch (_: Exception) { }
                            handler.postDelayed(this, 400)
                        }
                    }
                }
            }
        }
        unifiedRunner = runner
        handler.postDelayed(runner, navDelay)
    }

    // ---- Oturum WebView'leri (LRU Bellek Havuzlu) ----
    private fun touchSession(id: Int) {
        sessionOrder.remove(id)
        sessionOrder.add(id)
    }

    private fun evictOldestIfNeeded(keepId: Int) {
        val limit = maxLiveWebViews()
        while (sessions.size >= limit && sessionOrder.isNotEmpty()) {
            val victim = sessionOrder.firstOrNull { it != keepId && it != current && it != unifiedSlotId } ?: break
            sessionOrder.remove(victim)
            genSince.remove(victim)
            defaultUAs.remove(victim)
            sessions.remove(victim)?.let { w ->
                try { w.stopLoading(); w.loadUrl("about:blank") } catch (_: Throwable) { }
                webs.removeView(w)
                w.destroy()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun sessionView(id: Int): WebView {
        sessions[id]?.let {
            touchSession(id)
            return it
        }
        evictOldestIfNeeded(id)
        val w = WebView(this)
        if (multiProfile) {
            ProfileStore.getInstance().getOrCreateProfile("slot_$id")
            WebViewCompat.setProfile(w, "slot_$id")
        }
        val baseUa = w.settings.userAgentString.replace("; wv", "")
        defaultUAs[id] = baseUa
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = if (desktopSlots.contains(id)) DESKTOP_UA else baseUa
        }
        w.setBackgroundColor(0xFF0C0C0B.toInt())
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                val scheme = u.scheme?.lowercase() ?: ""
                if (scheme != "http" && scheme != "https") {
                    try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) { }
                    return true
                }
                val host = u.host ?: return false
                val inside = scheme == "https" && listOf(
                    "claude.ai", "anthropic.com", "google.com", "gstatic.com", "apple.com", "googleusercontent.com"
                ).any { host == it || host.endsWith(".$it") }
                if (inside) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) { }
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                pageLoadingSlots.add(id)
            }

            override fun onPageFinished(view: WebView, url: String) {
                pageLoadingSlots.remove(id)
                if (url.startsWith("https://claude.ai")) errorSlots.remove(id)
                handler.postDelayed({
                    view.evaluateJavascript(AUTH_JS) { r ->
                        val st = decodeJs(r)
                        if (st.isNotEmpty()) {
                            dash.evaluateJavascript("window.onNativeAuthState && window.onNativeAuthState($id, ${JSONObject.quote(st)})", null)
                        }
                    }
                }, 700)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    pageLoadingSlots.remove(id)
                    errorSlots.add(id)
                    view.loadDataWithBaseURL(null, ERR_HTML, "text/html", "utf-8", null)
                }
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                v: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                val pu = pendingFileUri
                if (pu != null) {
                    pendingFileUri = null
                    cb.onReceiveValue(arrayOf(pu))
                    return true
                }
                fileCb?.onReceiveValue(null)
                fileCb = cb
                showGeminiWebFileSheet(params)
                return true
            }

            override fun onProgressChanged(view: WebView, p: Int) {
                if (view === sessions[current]) {
                    progress.progress = p
                    progress.visibility = if (p < 100) View.VISIBLE else View.GONE
                }
            }

            override fun onPermissionRequest(req: PermissionRequest) {
                val host = req.origin?.host ?: ""
                val okHost = host == "claude.ai" || host.endsWith(".claude.ai")
                val audio = req.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                if (!okHost || !audio) { req.deny(); return }
                runOnUiThread {
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                        req.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                    else {
                        micReq = req
                        micPerm.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }
            }
        }
        w.setDownloadListener { url, ua, cd, mime, _ -> handleDownload(id, url, ua, cd, mime) }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
            WebViewCompat.addDocumentStartJavaScript(w, HOOK_JS, setOf("https://claude.ai"))
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
            WebViewCompat.addWebMessageListener(w, "NativeBlob", setOf("https://claude.ai")) { _, message, _, _, _ ->
                onBlobMessage(message.data)
            }
        w.loadUrl("https://claude.ai/")
        webs.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        sessions[id] = w
        touchSession(id)
        return w
    }

    private fun postUpdate(r: JSONObject) {
        runOnUiThread {
            dash.evaluateJavascript("window.onNativeUpdate && window.onNativeUpdate(${JSONObject.quote(r.toString())})", null)
        }
    }

    inner class Bridge {
        @JavascriptInterface fun supported(): Boolean = multiProfile

        // ---- Bildirim geçmişi ----
        @JavascriptInterface fun getNotes(): String = Notes.all(this@MainActivity)
        @JavascriptInterface fun markRead(slot: Int) { Notes.markRead(this@MainActivity, slot) }
        @JavascriptInterface fun clearNotes() { Notes.clear(this@MainActivity) }
        @JavascriptInterface fun notifyNow(slot: Int, title: String, body: String) {
            ResetReceiver.show(this@MainActivity, slot, title, body)
        }

        // ---- Durum yayını: widget, kutucuk, kısayollar ----
        @JavascriptInterface fun publishState(json: String) {
            prefs.edit().putString("state", json).apply()
            try { SlotWidget.refresh(this@MainActivity) } catch (_: Throwable) { }
            try { SlotTileService.refresh(this@MainActivity) } catch (_: Throwable) { }
            try { Shortcuts.publishDynamic(this@MainActivity, JSONArray(json)) } catch (_: Throwable) { }
        }

        @JavascriptInterface fun pinShortcut(id: Int, label: String, color: String, emoji: String) = runOnUiThread {
            toast(
                if (Shortcuts.pin(this@MainActivity, id, label, color, emoji)) "Kısayol ekleme isteği gönderildi"
                else "Bu başlatıcı kısayol eklemeyi desteklemiyor"
            )
        }

        // ---- Sohbet: bağlam, dışa aktarma, arama, masaüstü modu ----
        @JavascriptInterface fun getSlotChats(id: Int) = runOnUiThread {
            val w = sessionView(id)
            w.evaluateJavascript(CHATS_JS) { r ->
                dash.evaluateJavascript("window.onNativeSlotChats && window.onNativeSlotChats($id, ${JSONObject.quote(decodeJs(r))})", null)
            }
        }

        @JavascriptInterface fun grabContext(id: Int) = runOnUiThread {
            val w = sessions[id]
            if (w == null) {
                dash.evaluateJavascript("window.onNativeContext && window.onNativeContext('')", null)
                return@runOnUiThread
            }
            w.evaluateJavascript(CTX_JS) { r ->
                dash.evaluateJavascript(
                    "window.onNativeContext && window.onNativeContext(${JSONObject.quote(decodeJs(r))})", null
                )
            }
        }

        @JavascriptInterface fun exportChat(id: Int, label: String) = runOnUiThread {
            val w = sessions[id]
            if (w == null) { toast("Önce bu hesabın oturumunu aç"); return@runOnUiThread }
            w.evaluateJavascript(EXPORT_JS) { r ->
                val md = decodeJs(r)
                if (md.isBlank()) { toast("Sohbet metni okunamadı"); return@evaluateJavascript }
                val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.getDefault()).format(Date())
                val header = md + "\n\n---\n_" + label + " • " + stamp + "_\n"
                finishSave("MultiClaude-" + label.replace(Regex("[^\\p{L}\\p{N}_-]+"), "") + "-" + stamp + ".md", "text/markdown", header.toByteArray())
            }
        }

        @JavascriptInterface fun saveMarkdown(filename: String, content: String) = runOnUiThread {
            val safe = filename.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "MultiClaude-sohbet.md" }
            finishSave(safe, "text/markdown", content.toByteArray())
        }

        @JavascriptInterface fun saveFile(filename: String, mime: String, content: String) = runOnUiThread {
            val safe = filename.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "MultiClaude-export.txt" }
            finishSave(safe, mime.ifBlank { "text/plain" }, content.toByteArray())
        }

        @JavascriptInterface fun findInPage(id: Int, query: String) = runOnUiThread {
            val w = sessions[id] ?: return@runOnUiThread
            if (query.isBlank()) w.clearMatches() else w.findAllAsync(query)
        }

        @JavascriptInterface fun findNext(id: Int, forward: Boolean) = runOnUiThread {
            sessions[id]?.findNext(forward)
        }

        @JavascriptInterface fun toggleDesktop(id: Int): Boolean {
            val nowDesktop = if (desktopSlots.contains(id)) {
                desktopSlots.remove(id); false
            } else {
                desktopSlots.add(id); true
            }
            runOnUiThread {
                sessions[id]?.let { w ->
                    w.settings.userAgentString = if (nowDesktop) DESKTOP_UA else (defaultUAs[id] ?: w.settings.userAgentString)
                    w.reload()
                }
            }
            return nowDesktop
        }

        @JavascriptInterface fun injectPrompt(id: Int, text: String) = runOnUiThread {
            injectText(id, text)
        }

        @JavascriptInterface fun scanAll() = runOnUiThread {
            for ((id, w) in sessions.entries.toList()) {
                w.evaluateJavascript(SCAN_JS) { r ->
                    dash.evaluateJavascript(
                        "window.onNativeLimitText && window.onNativeLimitText($id, ${JSONObject.quote(decodeJs(r))})", null
                    )
                }
            }
            toast("${sessions.size} açık oturum tarandı")
        }

        // ---- Birleşik Sıralı Sohbet ----
        @JavascriptInterface fun pickUnifiedFiles() = runOnUiThread {
            try { launchUnifiedDocPicker("*/*") } catch (_: Throwable) { openInAppPicker("files") }
        }

        @JavascriptInterface fun pickUnifiedInApp(kind: String) = runOnUiThread {
            try { openInAppPicker(kind) } catch (_: Throwable) { toast("Dahili seçici açılamadı") }
        }

        @JavascriptInterface fun pickUnifiedInAppPath(kind: String, path: String) = runOnUiThread {
            try { loadInAppFiles(kind, path) } catch (_: Throwable) { toast("Klasör açılamadı") }
        }

        @JavascriptInterface fun pickUnifiedImages() = runOnUiThread {
            try { launchUnifiedDocPicker("image/*") } catch (_: Throwable) { openInAppPicker("images") }
        }

        @JavascriptInterface fun takeUnifiedPhoto() = runOnUiThread {
            launchUnifiedCamera()
        }

        @JavascriptInterface fun removeUnifiedFile(idx: Int) = runOnUiThread {
            if (idx in 0 until unifiedFiles.size) {
                unifiedFiles.removeAt(idx)
                notifyUnifiedFiles()
            }
        }

        @JavascriptInterface fun clearUnifiedFiles() = runOnUiThread {
            unifiedFiles.clear()
            notifyUnifiedFiles()
        }

        @JavascriptInterface fun unifiedSend(msgId: Int, slotId: Int, prompt: String, targetUrl: String) = runOnUiThread {
            startUnifiedSend(msgId, slotId, prompt, targetUrl)
        }

        @JavascriptInterface fun unifiedCancel(msgId: Int) = runOnUiThread {
            if (unifiedMsgId == msgId) {
                val sId = unifiedSlotId
                stopUnifiedPolling()
                unifiedMsgId = 0
                sessions[sId]?.evaluateJavascript(
                    "(function(){var b=document.querySelector('button[aria-label=\"Stop response\"],button[aria-label=\"Stop Response\"],button[aria-label=\"Yanıtı durdur\"]');if(b)b.click();})()",
                    null
                )
            }
        }

        // ---- Paylaşım ----
        @JavascriptInterface fun deliverShareUnified() = runOnUiThread {
            val t = shareText ?: ""
            val list = shareUris.toList()
            shareText = null
            shareUri = null
            shareUris.clear()
            var added = false
            for (u in list) {
                if (unifiedFiles.size >= 5) break
                val meta = queryFileMeta(u)
                if (meta.size > 15L * 1024 * 1024) {
                    toast("${meta.name} çok büyük (maks 15 MB)")
                } else {
                    unifiedFiles.add(meta)
                    added = true
                }
            }
            if (added) notifyUnifiedFiles()
            dash.evaluateJavascript("window.onNativeShareToUnified && window.onNativeShareToUnified(${JSONObject.quote(t)})", null)
        }

        @JavascriptInterface fun attachUriToUnified(uriStr: String) = runOnUiThread {
            if (unifiedFiles.size >= 5) { toast("En fazla 5 dosya eklenebilir"); return@runOnUiThread }
            try {
                val meta = queryFileMeta(Uri.parse(uriStr))
                if (meta.size > 15L * 1024 * 1024) toast("${meta.name} çok büyük (maks 15 MB)")
                else {
                    unifiedFiles.add(meta)
                    notifyUnifiedFiles()
                }
            } catch (_: Exception) { toast("Görsel eklenemedi") }
        }

        @JavascriptInterface fun deliverShare(slotId: Int) = runOnUiThread {
            val t = shareText
            val u = shareUri ?: shareUris.firstOrNull()
            pendingFileUri = u
            dash.evaluateJavascript("openFS($slotId)", null)
            if (t != null) injectText(slotId, t)
            else if (u != null) toast("Ataş düğmesine dokun: paylaşılan dosya otomatik eklenecek")
            shareText = null
            shareUri = null
            shareUris.clear()
        }

        // ---- Dosyalar ----
        @JavascriptInterface fun getFiles(): String {
            val arr = try { JSONArray(Files.all(this@MainActivity)) } catch (_: Exception) { return "[]" }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("uri")
                if (u.startsWith("dm:")) {
                    val did = u.substring(3).toLongOrNull() ?: continue
                    try {
                        dm.query(DownloadManager.Query().setFilterById(did))?.use { c ->
                            if (c.moveToFirst()) {
                                val st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                                val dl = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                                val tot = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                                val statusStr = when (st) {
                                    DownloadManager.STATUS_RUNNING -> "running"
                                    DownloadManager.STATUS_PAUSED, DownloadManager.STATUS_PENDING -> "paused"
                                    DownloadManager.STATUS_SUCCESSFUL -> "success"
                                    DownloadManager.STATUS_FAILED -> "failed"
                                    else -> ""
                                }
                                o.put("status", statusStr)
                                if (tot > 0) {
                                    o.put("progress", ((dl * 100) / tot).toInt().coerceIn(0, 100))
                                    if (o.optInt("size", 0) <= 0) o.put("size", tot.toInt())
                                }
                            }
                        }
                    } catch (_: Exception) { }
                }
            }
            return arr.toString()
        }

        @JavascriptInterface fun openFile(idx: Int) = openFileById("", idx)
        @JavascriptInterface fun openFileById(id: String, idx: Int) = runOnUiThread {
            val f = Files.getByIdOrIdx(this@MainActivity, id, idx) ?: return@runOnUiThread
            val uri = fileUri(f.optString("uri"))
            if (uri == null) toast("Dosya hazır değil: " + f.optString("uri")) else viewUri(uri, f.optString("mime"))
        }

        @JavascriptInterface fun shareFile(idx: Int) = shareFileById("", idx)
        @JavascriptInterface fun shareFileById(id: String, idx: Int) = runOnUiThread {
            val f = Files.getByIdOrIdx(this@MainActivity, id, idx) ?: return@runOnUiThread
            val uri = fileUri(f.optString("uri"))
            if (uri == null) toast("Dosya hazır değil") else shareUriOut(uri, f.optString("mime"))
        }

        @JavascriptInterface fun deleteFile(idx: Int) = deleteFileById("", idx)
        @JavascriptInterface fun deleteFileById(id: String, idx: Int) = runOnUiThread {
            val f = Files.getByIdOrIdx(this@MainActivity, id, idx) ?: return@runOnUiThread
            val u = f.optString("uri")
            try {
                if (u.startsWith("dm:")) {
                    (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(u.substring(3).toLong())
                } else if (u.startsWith("content://")) {
                    contentResolver.delete(Uri.parse(u), null, null)
                }
            } catch (_: Exception) { }
            Files.removeByIdOrIdx(this@MainActivity, id, idx)
            dash.evaluateJavascript("window.onNativeFilesChanged && window.onNativeFilesChanged()", null)
        }

        // ---- Ayarlar / sağlık ----
        @JavascriptInterface fun getSettings(): String {
            val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "?" }
            return JSONObject()
                .put("lock", lockEnabled())
                .put("secure", prefs.getBoolean("secure", false))
                .put("profiles", multiProfile)
                .put("deviceSecure", km.isDeviceSecure)
                .put("exact", Alarms.canExact(this@MainActivity))
                .put("dl", prefs.getString("dlmode", "ask"))
                .put("alarmclock", prefs.getBoolean("alarmclock", true))
                .put("gennotify", prefs.getBoolean("gennotify", true))
                .put("imgcompress", prefs.getBoolean("imgcompress", true))
                .put("sswatch", prefs.getBoolean("sswatch", false))
                .put("soundReset", prefs.getString("sound_reset", "default"))
                .put("soundDone", prefs.getString("sound_done", "default"))
                .put("notifOk", Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                .put("decoySet", !(prefs.getString("decoyPin", "") ?: "").isEmpty())
                .put("maxLive", maxLiveWebViews())
                .put("liveCount", sessions.size)
                .put("battery", pm.isIgnoringBatteryOptimizations(packageName))
                .put("allFiles", Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager())
                .put("mediaOk", hasMediaPermission())
                .put("overlay", Settings.canDrawOverlays(this@MainActivity))
                .put("token", Automation.token(this@MainActivity))
                .put("repo", prefs.getString("repo", "ishakcic/Multiclaude"))
                .put("tokenSet", !prefs.getString("ghtoken", "").isNullOrEmpty())
                .put("version", ver)
                .put("lateCount", prefs.getInt("lateCount", 0))
                .put("lastLate", prefs.getLong("lastLate", 0L) / 60000)
                .put("pending", Alarms.pendingCount(this@MainActivity))
                .put("webview", try { WebView.getCurrentWebViewPackage()?.versionName ?: "?" } catch (_: Throwable) { "?" })
                .toString()
        }

        @JavascriptInterface fun setSetting(key: String, v: Boolean) = runOnUiThread {
            if (key == "lock" || key == "secure" || key == "alarmclock" || key == "gennotify" || key == "imgcompress" || key == "sswatch") {
                prefs.edit().putBoolean(key, v).apply()
                if (key == "secure") applySecure()
                if (key == "sswatch") {
                    if (v) {
                        try {
                            if (hasMediaPermission()) registerShotObserver()
                            else ssPerm.launch(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
                        } catch (_: Throwable) {
                            prefs.edit().putBoolean("sswatch", false).apply()
                            if (dashReady) dash.evaluateJavascript("window.onNativeSettingReset && window.onNativeSettingReset('sswatch', false)", null)
                            toast("Ekran görüntüsü izni istenemedi")
                        }
                    } else unregisterShotObserver()
                }
            }
        }

        @JavascriptInterface fun setDecoyPin(pin: String) {
            val clean = pin.trim()
            prefs.edit().putString("decoyPin", clean).apply()
            runOnUiThread {
                val vis = if (clean.isNotEmpty()) View.VISIBLE else View.GONE
                decoyInput?.visibility = vis
                decoyBtn?.visibility = vis
            }
        }

        @JavascriptInterface fun setMaxLive(n: Int) {
            prefs.edit().putInt("max_live", n.coerceIn(2, 12)).apply()
        }

        @JavascriptInterface fun setSoundMode(kind: String, mode: String) {
            if (mode !in listOf("default", "alarm", "ring", "silent")) return
            val k = if (kind == "done") "sound_done" else "sound_reset"
            prefs.edit().putString(k, mode).apply()
        }

        @JavascriptInterface fun setDownloadMode(mode: String) {
            if (mode == "ask" || mode == "builtin" || mode == "external") prefs.edit().putString("dlmode", mode).apply()
        }

        @JavascriptInterface fun openExactAlarmSettings() = runOnUiThread {
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                } catch (_: Exception) { }
            }
        }

        @JavascriptInterface fun requestBattery() = runOnUiThread {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { }
            }
        }

        @JavascriptInterface fun requestAllFiles() = runOnUiThread {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    } catch (_: Exception) {
                        try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (_: Exception) { }
                    }
                }
            } else {
                try {
                    inAppPickerPerm.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                } catch (_: Throwable) { }
            }
        }

        @JavascriptInterface fun requestMediaPerm() = runOnUiThread {
            if (hasMediaPermission()) {
                toast("Fotoğraf / galeri izni zaten açık ✓")
                return@runOnUiThread
            }
            val mp = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
            try {
                pendingInAppKind = ""
                inAppPickerPerm.launch(mp)
            } catch (_: Throwable) {
                try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (_: Exception) { }
            }
        }

        // ---- Otomasyon (Tasker / MacroDroid) ----
        @JavascriptInterface fun newToken(): String = Automation.newToken(this@MainActivity)
        @JavascriptInterface fun takeCommands(): String = Automation.take(this@MainActivity)

        // ---- Güncelleme ----
        @JavascriptInterface fun setUpdateConfig(repo: String, token: String) {
            val e = prefs.edit().putString("repo", repo.trim())
            if (token.isNotBlank()) e.putString("ghtoken", token.trim())
            e.apply()
        }

        @JavascriptInterface fun clearUpdateToken() { prefs.edit().remove("ghtoken").apply() }

        @JavascriptInterface fun checkUpdate() {
            val repo = (prefs.getString("repo", "ishakcic/Multiclaude") ?: "").ifBlank { "ishakcic/Multiclaude" }
            if (repo.isBlank()) {
                postUpdate(JSONObject().put("ok", false).put("error", "Depo adı girilmemiş (kullanıcı/depo)"))
                return
            }
            val token = prefs.getString("ghtoken", "") ?: ""
            Thread { postUpdate(Updater.check(this@MainActivity, repo, token)) }.start()
        }

        @JavascriptInterface fun downloadUpdate(assetUrl: String, pageUrl: String, expectedSha: String = "") {
            val token = prefs.getString("ghtoken", "") ?: ""
            if (assetUrl.isBlank()) {
                runOnUiThread { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pageUrl))) } catch (_: Exception) { } }
                return
            }
            runOnUiThread {
                dash.evaluateJavascript("window.onNativeUpdateProgress && window.onNativeUpdateProgress(0, '')", null)
                toast("Güncelleme indiriliyor…")
            }
            Thread {
                val apkFile = File(File(cacheDir, "updates").apply { mkdirs() }, "MultiClaude-update.apk")
                val res = Updater.download(token, assetUrl, apkFile, expectedSha) { pct ->
                    runOnUiThread {
                        if (!isDestroyed && !isFinishing && dashReady) {
                            dash.evaluateJavascript("window.onNativeUpdateProgress && window.onNativeUpdateProgress($pct, '')", null)
                        }
                    }
                }
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    if (res == null) {
                        dash.evaluateJavascript("window.onNativeUpdateProgress && window.onNativeUpdateProgress(-1, 'İndirme başarısız')", null)
                        toast("İndirilemedi. Sürüm sayfasını tarayıcıda aç.")
                    } else if (res.verified == false) {
                        dash.evaluateJavascript("window.onNativeUpdateProgress && window.onNativeUpdateProgress(-1, 'SHA-256 doğrulaması başarısız!')", null)
                        toast("Güvenlik uyarısı: SHA-256 doğrulaması başarısız!")
                    } else {
                        val shaMsg = "SHA-256: " + res.sha256.take(12) + "…" + (if (res.verified == true) " ✓" else "")
                        dash.evaluateJavascript("window.onNativeUpdateProgress && window.onNativeUpdateProgress(100, ${JSONObject.quote(shaMsg)})", null)
                        installApkFile(res.file)
                    }
                }
            }.start()
        }

        // ---- Yüzen pencere ----
        @JavascriptInterface fun openFloating(id: Int, label: String) = runOnUiThread {
            if (!Settings.canDrawOverlays(this@MainActivity)) {
                toast("'Diğer uygulamaların üzerinde göster' iznini ver, sonra tekrar dene")
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                } catch (_: Exception) { }
                return@runOnUiThread
            }
            val i = Intent(this@MainActivity, FloatingService::class.java).putExtra("slot", id).putExtra("label", label)
            ContextCompat.startForegroundService(this@MainActivity, i)
            moveTaskToBack(true)
        }

        // ---- Yerel Proje Klasörü (Dahili Gezgin + SAF) ----
        @JavascriptInterface fun pickLocalProject() = runOnUiThread {
            browseLocalDir("")
        }

        @JavascriptInterface fun pickLocalProjectSystem() = runOnUiThread {
            try {
                localProjectPicker.launch(null)
            } catch (_: Throwable) {
                browseLocalDir("")
            }
        }

        @JavascriptInterface fun browseLocalDir(dirPath: String) {
            Thread {
                @Suppress("DEPRECATION")
                val rootDir = Environment.getExternalStorageDirectory()
                val curDir = if (dirPath.isNotBlank()) File(dirPath) else rootDir
                val dirs = JSONArray()
                var activePath = ""
                var parentPath = ""
                var fileCount = 0
                val summarySb = StringBuilder()
                val filesArr = JSONArray()
                try {
                    if (curDir != null && curDir.exists() && curDir.isDirectory && curDir.canRead()) {
                        activePath = curDir.absolutePath
                        val p = curDir.parentFile
                        if (p != null && rootDir != null && curDir.absolutePath != rootDir.absolutePath) {
                            parentPath = p.absolutePath
                        }
                        val children = curDir.listFiles()?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
                        for (f in children) {
                            if (f.name.startsWith(".")) continue
                            if (f.isDirectory) {
                                dirs.put(JSONObject().put("name", f.name).put("path", f.absolutePath))
                                summarySb.append("[D] ").append(f.name).append('\n')
                            } else {
                                fileCount++
                                if (filesArr.length() < 40) {
                                    summarySb.append("- ").append(f.name).append('\n')
                                    val u = try { FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", f) } catch (_: Throwable) { Uri.fromFile(f) }
                                    filesArr.put(JSONObject().put("name", f.name).put("isDir", false).put("size", f.length()).put("uri", u.toString()))
                                }
                            }
                        }
                    }
                } catch (_: Throwable) { }
                val hasAll = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
                val res = JSONObject()
                    .put("path", activePath)
                    .put("name", if (activePath.isNotBlank()) File(activePath).name.ifBlank { "Dahili Depolama" } else "")
                    .put("parent", parentPath)
                    .put("hasAll", hasAll)
                    .put("dirs", dirs)
                    .put("fileCount", fileCount)
                    .put("summary", summarySb.toString().trim().take(700))
                    .put("files", filesArr)
                runOnUiThread {
                    if (!isDestroyed && !isFinishing && dashReady) {
                        dash.evaluateJavascript("window.onNativeLocalDirList && window.onNativeLocalDirList(${JSONObject.quote(res.toString())})", null)
                    }
                }
            }.start()
        }

        @JavascriptInterface fun scanLocalProject(treeUriStr: String) {
            Thread {
                val info = try { scanTreeUri(Uri.parse(treeUriStr)) } catch (_: Throwable) { JSONObject() }
                runOnUiThread {
                    if (!isDestroyed && !isFinishing && dashReady) {
                        dash.evaluateJavascript(
                            "window.onNativeLocalProject && window.onNativeLocalProject(${JSONObject.quote(info.toString())})",
                            null
                        )
                    }
                }
            }.start()
        }

        // ---- Termux köprüsü ----
        @JavascriptInterface fun termuxStatus(): String {
            val installed = try { packageManager.getPackageInfo(Termux.PKG, 0); true } catch (_: Exception) { false }
            val perm = ContextCompat.checkSelfPermission(this@MainActivity, Termux.PERM) == PackageManager.PERMISSION_GRANTED
            val ver = try { packageManager.getPackageInfo(Termux.PKG, 0).versionName ?: "" } catch (_: Exception) { "" }
            return JSONObject()
                .put("installed", installed)
                .put("perm", perm)
                .put("version", ver)
                .put("mode", prefs.getString("termux_mode", "auto"))
                .put("workdir", prefs.getString("termux_workdir", "/data/data/com.termux/files/home"))
                .put("timeout", prefs.getInt("termux_timeout", 30))
                .toString()
        }

        @JavascriptInterface fun setTermuxConfig(mode: String, workdir: String, timeoutSec: Int) {
            val m = if (mode in listOf("auto", "bg", "fg")) mode else "auto"
            val wd = workdir.trim().ifBlank { "/data/data/com.termux/files/home" }
            val t = timeoutSec.coerceIn(10, 300)
            prefs.edit()
                .putString("termux_mode", m)
                .putString("termux_workdir", wd)
                .putInt("termux_timeout", t)
                .apply()
        }

        @JavascriptInterface fun termuxRequestPerm() = runOnUiThread {
            try {
                val installed = try { packageManager.getPackageInfo(Termux.PKG, 0); true } catch (_: Exception) { false }
                if (!installed) {
                    toast("Önce F-Droid üzerinden Termux'u kurun")
                    return@runOnUiThread
                }
                val permDefined = try { packageManager.getPermissionInfo(Termux.PERM, 0); true } catch (_: Exception) { false }
                if (!permDefined) {
                    toast("Termux izni bulunamadı — Uygulama Ayarları açılıyor")
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    return@runOnUiThread
                }
                termuxPerm.launch(Termux.PERM)
            } catch (_: Throwable) {
                try {
                    toast("İzin penceresi açılamadı — Uygulama Ayarları açılıyor")
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                } catch (_: Throwable) { }
            }
        }

        private val unifiedSaveLock = Any()
        @JavascriptInterface fun saveUnifiedData(key: String, json: String) {
            val safe = key.replace(Regex("[^a-zA-Z0-9_.-]"), "_")
            saveExecutor.execute {
                synchronized(unifiedSaveLock) {
                    try {
                        val tmp = File(filesDir, "mc_${safe}.json.tmp")
                        val dst = File(filesDir, "mc_${safe}.json")
                        tmp.writeText(json, Charsets.UTF_8)
                        if (!tmp.renameTo(dst)) dst.writeText(json, Charsets.UTF_8)
                    } catch (_: Exception) { }
                }
            }
        }

        @JavascriptInterface fun loadUnifiedData(key: String): String {
            val safe = key.replace(Regex("[^a-zA-Z0-9_.-]"), "_")
            return synchronized(unifiedSaveLock) {
                try {
                    val f = File(filesDir, "mc_${safe}.json")
                    if (f.exists()) f.readText(Charsets.UTF_8) else ""
                } catch (_: Exception) { "" }
            }
        }

        @JavascriptInterface fun termuxOpen() = runOnUiThread {
            val i = packageManager.getLaunchIntentForPackage(Termux.PKG)
            if (i == null) toast("Termux kurulu değil") else startActivity(i)
        }

        @JavascriptInterface fun termuxRun(execId: Int, cmd: String) = runOnUiThread {
            if (Termux.sessionSecret.isEmpty()) Termux.sessionSecret = java.util.UUID.randomUUID().toString()
            val mode = prefs.getString("termux_mode", "auto") ?: "auto"
            val rawWd = (prefs.getString("termux_workdir", "/data/data/com.termux/files/home") ?: "").trim()
            val workdir = when {
                rawWd.isEmpty() || rawWd == "~" -> "/data/data/com.termux/files/home"
                rawWd.startsWith("~/") -> "/data/data/com.termux/files/home/" + rawWd.removePrefix("~/")
                else -> rawWd
            }
            val wrappedCmd = "export PREFIX=/data/data/com.termux/files/usr; export HOME=/data/data/com.termux/files/home; export PATH=\"\$PREFIX/bin:\$HOME/.local/bin:\$PATH\"; " + cmd
            val resIntent = Intent(this@MainActivity, TermuxResultReceiver::class.java)
                .putExtra("execId", execId)
                .putExtra("secret", Termux.sessionSecret)
            val pi = PendingIntent.getBroadcast(
                this@MainActivity, execId, resIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            )
            val runBg = mode != "fg"
            val i = Intent("com.termux.RUN_COMMAND")
                .setClassName(Termux.PKG, "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", wrappedCmd))
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", workdir)
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", runBg)
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi)
            try {
                if (runBg) {
                    try {
                        startService(i)
                    } catch (bgEx: IllegalStateException) {
                        if (mode == "auto") {
                            i.putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
                            ContextCompat.startForegroundService(this@MainActivity, i)
                        } else {
                            throw bgEx
                        }
                    }
                } else {
                    ContextCompat.startForegroundService(this@MainActivity, i)
                }
            } catch (e: Exception) {
                val msg = if (Build.VERSION.SDK_INT >= 31 && (e is ForegroundServiceStartNotAllowedException || e is IllegalStateException)) {
                    "Android arka plan kısıtlaması: 'Termux\'u aç' ile Termux'u başlatıp geri dönün veya Termux Ayarları'ndan çalışma modunu 'Ön Plan' seçin."
                } else {
                    e.message ?: "başlatılamadı"
                }
                if (!isDestroyed && !isFinishing && dashReady) {
                    dash.evaluateJavascript(
                        "window.onNativeTermux && window.onNativeTermux($execId, '', '', -1, ${JSONObject.quote(msg)})", null
                    )
                }
            }
        }

        // ---- Oturum görünümü ----
        @JavascriptInterface fun showSession(id: Int, topCssPx: Float) = runOnUiThread {
            val top = ceil(topCssPx * resources.displayMetrics.density).toInt()
            (holder.layoutParams as FrameLayout.LayoutParams).topMargin = top
            holder.requestLayout()
            holder.visibility = View.VISIBLE
            val w = sessionView(id)
            sessions.forEach { (k, v) -> v.visibility = if (k == id) View.VISIBLE else View.GONE }
            if (current != id) progress.visibility = View.GONE
            current = id
            w.onResume()
        }

        @JavascriptInterface fun hideSession() = runOnUiThread { holder.visibility = View.INVISIBLE }
        @JavascriptInterface fun reload(id: Int) = runOnUiThread { sessions[id]?.reload() }

        @JavascriptInterface fun loadUrl(id: Int, url: String) = runOnUiThread {
            if (url.startsWith("https://")) sessionView(id).loadUrl(url)
            else toast("Yalnızca https:// bağlantıları")
        }

        @JavascriptInterface fun clearSlot(id: Int) = runOnUiThread {
            if (!multiProfile) {
                Toast.makeText(this@MainActivity, "Bu cihazın WebView'i profil desteklemiyor", Toast.LENGTH_LONG).show()
                return@runOnUiThread
            }
            val p = ProfileStore.getInstance().getOrCreateProfile("slot_$id")
            p.cookieManager.removeAllCookies(null)
            p.webStorage.deleteAllData()
            sessions[id]?.let { it.clearCache(true); it.loadUrl("https://claude.ai/") }
            dash.evaluateJavascript("window.onNativeAuthState && window.onNativeAuthState($id, 'OUT')", null)
        }

        @JavascriptInterface fun schedule(id: Int, epochMs: Double, title: String, body: String) {
            Alarms.schedule(this@MainActivity, id, epochMs.toLong(), title, body)
        }

        @JavascriptInterface fun cancel(id: Int) { Alarms.cancel(this@MainActivity, id) }

        @JavascriptInterface fun copy(text: String) = runOnUiThread { copyText("handoff", text) }

        // ---- Güvenli API Anahtarı Kasası (Android Keystore) ----
        @JavascriptInterface fun vaultSaveKey(id: String, label: String, masked: String, rawKey: String) {
            SecureVault.saveKey(this@MainActivity, id, label, masked, rawKey)
        }
        @JavascriptInterface fun vaultListKeys(): String = SecureVault.listKeysJson(this@MainActivity)
        @JavascriptInterface fun vaultRemoveKey(id: String): Boolean = SecureVault.removeKey(this@MainActivity, id)
        @JavascriptInterface fun vaultSetActiveKey(id: String): Boolean = SecureVault.setActiveKey(this@MainActivity, id)
        @JavascriptInterface fun vaultGetActiveKey(): String = SecureVault.getActiveKey(this@MainActivity)
        @JavascriptInterface fun vaultGetKeyById(id: String): String = SecureVault.getKeyById(this@MainActivity, id)

    }

    override fun onDestroy() {
        unregisterShotObserver()
        netCb?.let {
            try { (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it) } catch (_: Exception) { }
        }
        stopUnifiedPolling()
        Notes.onChange = null
        Automation.onChange = null
        Termux.onResult = null
        handler.removeCallbacks(scanner)
        webs.removeAllViews()
        sessions.values.forEach { it.destroy() }
        sessions.clear()
        sessionOrder.clear()
        saveExecutor.shutdown()
        dash.destroy()
        super.onDestroy()
    }

    companion object {
        private const val DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        private const val AUTH_JS = """(function(){try{var u=location.href||'';if(u.indexOf('/login')>=0||u.indexOf('/oauth')>=0||document.querySelector('input[type="email"]'))return 'OUT';if(document.querySelector('div[contenteditable="true"],textarea,[data-testid="user-menu-button"],[data-testid="chat-input"]'))return 'IN';return '';}catch(e){return '';}})()"""
        private const val SCAN_JS = """(function(){try{var re=/[^\n]{0,70}(limit|reset|resets|try again|tekrar|sıfırlan|yenilen|aktif|kullanılabilir|until|kadar|reached|available|sonra)[^\n]{0,90}/ig;var timeRe=/\d{1,2}[:.]\d{2}|\d+\s*(saat|sa|dakika|dk|hours?|hrs?|minutes?|mins?)/i;var alerts=document.querySelectorAll('[role="alert"],[role="status"],[data-testid*="limit"],[class*="limit"],[class*="toast"],[class*="banner"],[class*="alert"]');var last='';for(var i=0;i<alerts.length;i++){var at=(alerts[i].innerText||'').trim();if(!at||at.length>400)continue;var m;re.lastIndex=0;while((m=re.exec(at))!==null){if(timeRe.test(m[0]))last=m[0];}if(last)return last;}var b=document.body;if(!b)return '';var txt=(b.innerText||'').slice(-3000);var m2;re.lastIndex=0;while((m2=re.exec(txt))!==null){if(timeRe.test(m2[0]))last=m2[0];}return last;}catch(e){return '';}})()"""
        private const val GEN_JS = """(function(){try{return !!document.querySelector('[data-is-streaming="true"],button[aria-label="Stop response"],button[aria-label="Stop Response"],button[aria-label="Yanıtı durdur"]');}catch(e){return false;}})()"""
        private const val HOOK_JS = """(function(){if(window.__bh)return;window.__bh=1;var m=new Map();var c=URL.createObjectURL;URL.createObjectURL=function(o){var u=c.call(URL,o);try{if(o instanceof Blob){m.set(u,o);if(m.size>10)m.delete(m.keys().next().value)}}catch(e){}return u};window.__getBlob=function(u){return m.get(u)};var oc=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){try{if(this.download)window.__lastName=this.download}catch(e){}return oc.apply(this,arguments)};})();"""
        private const val CHATS_JS = """(function(){try{var a=document.querySelectorAll('a[href*="/chat/"]');var out=[],seen={};for(var i=0;i<a.length;i++){var h=a[i].getAttribute('href')||'';if(!h||seen[h])continue;seen[h]=1;var u=h.startsWith('http')?h:('https://claude.ai'+h);var t=(a[i].innerText||'').replace(/\s+/g,' ').trim()||'Sohbet';out.push({title:t.slice(0,80),url:u});if(out.length>=25)break;}return JSON.stringify(out);}catch(e){return '[]';}})()"""
        private const val CTX_JS = """(function(){try{var m=document.querySelector('main')||document.body;return (m.innerText||'').slice(-1500);}catch(e){return '';}})()"""
        private const val EXPORT_JS = """(function(){try{var t=document.title||'Claude';var nodes=document.querySelectorAll('[data-testid="user-message"],.font-claude-response,.font-claude-message');var out=[];nodes.forEach(function(n){var u=n.matches('[data-testid="user-message"]');var s=(n.innerText||'').trim();if(s)out.push((u?'**Sen:**\n':'**Claude:**\n')+s);});var body=out.length?out.join('\n\n---\n\n'):((document.querySelector('main')||document.body).innerText||'');return '# '+t+'\n\n'+body;}catch(e){return '';}})()"""

        private const val UNIFIED_SEND_JS = """(function(t){try{
var u=location.href||'';
if(u.indexOf('/login')>=0||document.querySelector('input[type="email"]'))return 'LOGIN';
var el=document.querySelector('div[contenteditable="true"]')||document.querySelector('textarea');
if(!el)return 'WAIT';
var count=document.querySelectorAll('.font-claude-response,.font-claude-message,[data-testid="assistant-message"]').length;
el.focus();
if(el.tagName==='TEXTAREA'){
  var s=Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set;
  s.call(el,t);
  el.dispatchEvent(new Event('input',{bubbles:true}));
}else{
  document.execCommand('selectAll',false,null);
  document.execCommand('insertText',false,t);
  if(!(el.innerText||'').trim()){
    el.innerHTML='';
    var p=document.createElement('p');
    p.textContent=t;
    el.appendChild(p);
  }
  el.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:t}));
}
if(el.tagName!=='TEXTAREA'&&!(el.innerText||'').trim())return 'WAIT';
if(el.tagName==='TEXTAREA'&&!(el.value||'').trim())return 'WAIT';
var tries=0;
function trySend(){
  var btn=document.querySelector('button[aria-label*="Send"],button[aria-label*="Gönder"],button[data-testid="send-button"],button[type="submit"]');
  if(btn&&!btn.disabled){btn.click();return;}
  if(++tries<6){setTimeout(trySend,250);return;}
  el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));
}
setTimeout(trySend,180);
return 'OK:'+count;
}catch(e){return 'ERR';}})(__PROMPT__)"""

        private const val UNIFIED_POLL_JS = """(function(){try{
var nodes=document.querySelectorAll('.font-claude-response,.font-claude-message,[data-testid="assistant-message"]');
var gen=!!document.querySelector('[data-is-streaming="true"],button[aria-label="Stop response"],button[aria-label="Stop Response"],button[aria-label="Yanıtı durdur"]');
var count=nodes.length;
if(count===0||count<=__BASE__){return JSON.stringify({count:count,gen:gen,text:''});}
var last=nodes[count-1];
function toMd(n){
  if(n.nodeType===3)return n.nodeValue||'';
  if(n.nodeType!==1)return '';
  var tag=n.tagName;
  if(tag==='BUTTON'||tag==='SVG')return '';
  if(tag==='PRE'){
    var code=n.querySelector('code');
    var lang='';
    if(code&&code.className){var m=code.className.match(/language-([a-zA-Z0-9_-]+)/);if(m)lang=m[1];}
    var raw=(code?code.innerText:n.innerText)||'';
    return '\n```'+lang+'\n'+raw.replace(/\n+$/,'')+'\n```\n';
  }
  if(tag==='CODE'){return '`'+n.innerText+'`';}
  var c='';for(var i=0;i<n.childNodes.length;i++)c+=toMd(n.childNodes[i]);
  if(tag==='P'||tag==='DIV'){return c?(c+'\n\n'):'';}
  if(tag==='BR'){return '\n';}
  if(tag==='LI'){return '- '+c.trim()+'\n';}
  if(tag==='TR'){var cells=[];for(var j=0;j<n.children.length;j++)cells.push((n.children[j].innerText||'').replace(/\n+/g,' ').trim());return '| '+cells.join(' | ')+' |\n';}
  if(tag==='TABLE'){return '\n'+c+'\n';}
  if(tag==='H1')return '# '+c.trim()+'\n\n';
  if(tag==='H2')return '## '+c.trim()+'\n\n';
  if(tag==='H3')return '### '+c.trim()+'\n\n';
  if(tag==='STRONG'||tag==='B')return '**'+c+'**';
  if(tag==='EM'||tag==='I')return '*'+c+'*';
  return c;
}
var txt=toMd(last).replace(/\n{3,}/g,'\n\n').trim();
if(!txt)txt=(last.innerText||'').trim();
return JSON.stringify({count:count,gen:gen,text:txt,url:location.href||''});
}catch(e){return JSON.stringify({count:0,gen:false,text:'',url:''});}})()"""

        private const val UNIFIED_ATTACH_JS = """(function(){try{
var list=window.__uFiles||[];if(!list.length)return 'empty';
var dt=new DataTransfer();
for(var i=0;i<list.length;i++){
  var item=list[i];
  var bin=atob(item.chunks.join(''));
  var arr=new Uint8Array(bin.length);
  for(var j=0;j<bin.length;j++)arr[j]=bin.charCodeAt(j);
  dt.items.add(new File([arr],item.name,{type:item.mime||'application/octet-stream'}));
}
window.__uFiles=[];
var inp=document.querySelector('input[type="file"]');
if(inp){
  try{
    var setter=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'files');
    if(setter&&setter.set)setter.set.call(inp,dt.files);
    else inp.files=dt.files;
  }catch(e){inp.files=dt.files;}
  inp.dispatchEvent(new Event('change',{bubbles:true}));
  inp.dispatchEvent(new Event('input',{bubbles:true}));
}else{
  var dropTarget=document.querySelector('div[contenteditable="true"]')||document.querySelector('form')||document.body;
  if(dropTarget){
    dropTarget.dispatchEvent(new DragEvent('dragenter',{dataTransfer:dt,bubbles:true,cancelable:true}));
    dropTarget.dispatchEvent(new DragEvent('dragover',{dataTransfer:dt,bubbles:true,cancelable:true}));
    dropTarget.dispatchEvent(new DragEvent('drop',{dataTransfer:dt,bubbles:true,cancelable:true}));
  }
}
return 'ok:'+dt.files.length;
}catch(e){return 'err:'+String(e);}})()"""

        private const val ERR_HTML = """<html><body style="background:#0C0C0B;color:#F5F5F2;font-family:sans-serif;text-align:center;padding:48px 24px">
<h3>Bağlantı kurulamadı</h3><p style="color:#9C9A92">İnternet bağlantını kontrol et.</p>
<p><a href="https://claude.ai/" style="color:#D97757;font-weight:bold;font-size:18px">Tekrar dene</a></p></body></html>"""
    }
}
