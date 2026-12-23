package com.multiclaude

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.EditText
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dosya indirme ve yönetim modülü:
 * - HTTP/HTTPS (DownloadManager + başarısızlıkta çerezli HttpURLConnection fallback)
 * - Büyük blob: dosyalar için parçalı (chunked) aktarım
 * - data: URL indirme
 * - İndirme öncesi yeniden adlandırma penceresi (27)
 * - Aynı isimli dosya çakışmasında noktanın önüne sayaç: mesela.zip -> mesela (1).zip (45)
 * - İndirilenler klasörü kısayolu (28)
 * - Başarısız indirmeyi tek tıkla yeniden dene (29)
 * - Panodaki metni doğrudan .txt/.md kaydetme (32)
 * - İndirme tamamlandı titreşimli & Aç/Paylaş aksiyonlu bildirim (34)
 */
class DownloadHandler(
    private val activity: Activity,
    private val multiProfile: () -> Boolean,
    private val onDownloadsChanged: () -> Unit
) {
    private class BlobBuffer(val name: String, val mime: String) {
        val stream = ByteArrayOutputStream()
    }

    private val activeBlobs = HashMap<String, BlobBuffer>()
    private val downloadIds = HashMap<Long, String>()
    private val notifSeq = AtomicInteger(5000)
    private val downloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val dmId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            val historyId = downloadIds[dmId] ?: return
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val q = DownloadManager.Query().setFilterById(dmId)
            dm.query(q)?.use { c ->
                if (!c.moveToFirst()) return
                val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val state = when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> "ok"
                    DownloadManager.STATUS_FAILED -> "failed"
                    else -> "pending"
                }
                val uri = if (state == "ok") dm.getUriForDownloadedFile(dmId)?.toString().orEmpty() else ""
                val size = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)).coerceAtLeast(0L)
                val downloaded = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)).coerceAtLeast(0L)
                SlotPrefs.updateDownloadProgress(activity, historyId, downloaded, size, state)
                if (state != "pending") SlotPrefs.updateDownload(activity, historyId, uri, size, state)
                if (state != "pending") {
                    downloadIds.remove(dmId)
                    onDownloadsChanged()
                    if (state == "ok" && uri.isNotBlank()) {
                        if (SlotPrefs.isAutoOpenDownload(activity)) openDownload(uri, "application/octet-stream")
                        if (SlotPrefs.isAutoShareDownload(activity)) shareDownload(uri, "application/octet-stream")
                    }
                    toast(if (state == "ok") "İndirme tamamlandı" else "İndirme başarısız")
                }
            }
        }
    }

    init {
        ContextCompat.registerReceiver(
            activity,
            downloadReceiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    fun shutdown() {
        try { activity.unregisterReceiver(downloadReceiver) } catch (_: Exception) { }
        downloadIds.clear()
    }

    fun refreshProgress() {
        val dm = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        for ((dmId, historyId) in downloadIds.toMap()) {
            dm.query(DownloadManager.Query().setFilterById(dmId))?.use { c ->
                if (c.moveToFirst()) {
                    val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    SlotPrefs.updateDownloadProgress(activity, historyId, done, total, "pending")
                }
            }
        }
    }

    private fun toast(msg: String) {
        activity.runOnUiThread {
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun cookieManagerFor(slotId: Int): CookieManager {
        return if (multiProfile() && slotId > 0) {
            try {
                ProfileStore.getInstance().getOrCreateProfile("slot_$slotId").cookieManager
            } catch (_: Exception) {
                CookieManager.getInstance()
            }
        } else {
            CookieManager.getInstance()
        }
    }

    private fun promptRenameIfEnabled(suggestedRaw: String, onConfirmed: (String) -> Unit) {
        val prefilled = resolveUniqueName(sanitizeName(suggestedRaw))
        if (!SlotPrefs.isRenameBeforeDownload(activity)) {
            onConfirmed(prefilled)
            return
        }
        activity.runOnUiThread {
            val input = EditText(activity).apply {
                setText(prefilled)
                setSingleLine(true)
                val dot = prefilled.lastIndexOf('.')
                if (dot > 0) setSelection(0, dot) else selectAll()
            }
            AlertDialog.Builder(activity)
                .setTitle("Dosya Adı")
                .setView(input)
                .setPositiveButton("Kaydet") { _, _ ->
                    val chosen = input.text.toString().trim().ifBlank { prefilled }
                    onConfirmed(resolveUniqueName(sanitizeName(chosen)))
                }
                .setNegativeButton("İptal", null)
                .show()
        }
    }

    fun handleDownload(slotId: Int, webView: WebView?, url: String, ua: String, cd: String?, mime: String?) {
        if (url.startsWith("blob:")) {
            if (webView != null) fetchBlobChunked(webView, url)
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

        val rawName = URLUtil.guessFileName(url, cd, mime)
        promptRenameIfEnabled(rawName) { safeName ->
            enqueueHttpDownload(slotId, url, ua, safeName, mime)
        }
    }

    private fun enqueueHttpDownload(slotId: Int, url: String, ua: String, safeName: String, mime: String?) {
        val cookies = cookieManagerFor(slotId).getCookie(url) ?: ""
        try {
            val req = DownloadManager.Request(Uri.parse(url))
                .addRequestHeader("Cookie", cookies)
                .addRequestHeader("User-Agent", ua)
                .setMimeType(mime)
                .setTitle(safeName)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            val canPublic = Build.VERSION.SDK_INT >= 29 ||
                ContextCompat.checkSelfPermission(activity, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            if (canPublic) {
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeName)
            } else {
                req.setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS, safeName)
            }
            val dm = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val dmId = dm.enqueue(req)
            val historyId = SlotPrefs.addDownload(activity, safeName, mime ?: "application/octet-stream", "", 0L, "pending", url)
            downloadIds[dmId] = historyId
            onDownloadsChanged()
            toast("İndirme başladı: $safeName")
        } catch (_: Exception) {
            downloadWithCookieFallback(slotId, url, ua, safeName, mime)
        }
    }

    /** Çerez ve User-Agent kullanarak dosyayı doğrudan indirip kaydeder (Cloudflare/DownloadManager fallback). */
    fun downloadWithCookieFallback(
        slotId: Int,
        url: String,
        ua: String,
        suggestedName: String? = null,
        suggestedMime: String? = null,
        shareAfter: Boolean = false
    ) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            toast("Desteklenmeyen adres")
            return
        }
        toast("İndiriliyor...")
        val cookies = cookieManagerFor(slotId).getCookie(url) ?: ""
        Thread {
            var conn: HttpURLConnection? = null
            val fallbackName = sanitizeName(suggestedName ?: URLUtil.guessFileName(url, null, suggestedMime))
            val fallbackMime = suggestedMime ?: "application/octet-stream"
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", ua)
                    if (cookies.isNotBlank()) setRequestProperty("Cookie", cookies)
                }
                conn.connect()
                if (conn.responseCode !in 200..299) {
                    SlotPrefs.addDownload(activity, fallbackName, fallbackMime, "", 0L, "failed", url)
                    onDownloadsChanged()
                    toast("İndirme başarısız (HTTP ${conn.responseCode})")
                    return@Thread
                }
                val cd = conn.getHeaderField("Content-Disposition")
                val mime = (conn.contentType ?: fallbackMime).substringBefore(';').trim()
                val rawName = suggestedName ?: URLUtil.guessFileName(url, cd, mime)
                val bytes = conn.inputStream.use { it.readBytes() }
                val saved = saveBytesToDownloads(rawName, mime, bytes, sourceUrl = url)
                if (shareAfter && saved != null) {
                    activity.runOnUiThread { shareUri(saved.first, mime) }
                }
            } catch (_: Exception) {
                SlotPrefs.addDownload(activity, fallbackName, fallbackMime, "", 0L, "failed", url)
                onDownloadsChanged()
                toast("Dosya indirilemedi")
            } finally {
                try { conn?.disconnect() } catch (_: Exception) { }
            }
        }.start()
    }

    /** Başarısız indirmeyi aynı kaynak URL üzerinden yeniden dener. */
    fun retryDownload(downloadId: String, slotId: Int, ua: String, sourceUrl: String, suggestedName: String, mime: String) {
        if (sourceUrl.isBlank()) {
            toast("Tekrar indirme bağlantısı bulunamadı")
            return
        }
        SlotPrefs.removeDownload(activity, downloadId)
        onDownloadsChanged()
        downloadWithCookieFallback(slotId, sourceUrl, ua, suggestedName, mime)
    }

    /** Panodaki metni doğrudan .txt veya .md olarak İndirilenler'e kaydeder. */
    fun saveClipboardText(ext: String) {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip
        val text = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0)?.coerceToText(activity)?.toString() ?: ""
        } else ""
        if (text.isBlank()) {
            toast("Panoda kaydedilecek metin yok")
            return
        }
        val cleanExt = if (ext == "md") "md" else "txt"
        val mime = if (cleanExt == "md") "text/markdown" else "text/plain"
        val defaultName = "multiclaude-not-${System.currentTimeMillis()}.$cleanExt"
        promptRenameIfEnabled(defaultName) { chosenName ->
            val finalName = if (chosenName.contains('.')) chosenName else "$chosenName.$cleanExt"
            saveBytesToDownloads(finalName, mime, text.toByteArray(Charsets.UTF_8))
        }
    }

    /** Arayüz sayfalarının ürettiği metin dosyalarını İndirilenler'e kaydeder. */
    fun saveTextFile(name: String, mime: String, text: String) {
        saveBytesToDownloads(sanitizeName(name), mime.substringBefore(';'), text.toByteArray(Charsets.UTF_8))
    }

    /** Telefonun sistem İndirilenler klasörünü açar. */
    fun openDownloadsFolder() {
        try {
            activity.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: Exception) {
            try {
                val uri = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload")
                val i = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "vnd.android.document/directory")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(i)
            } catch (_: Exception) {
                toast("İndirilenler klasörü açılamadı")
            }
        }
    }

    private fun fetchBlobChunked(webView: WebView, blobUrl: String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            toast("Bu cihazın WebView'i blob indirmeyi desteklemiyor")
            return
        }
        val js = """(function(){try{
var b = window.__getBlob && window.__getBlob(${JSONObject.quote(blobUrl)});
if(!b){ MCBlobBridge.postMessage(JSON.stringify({type:'err',msg:'missing'})); return; }
var tid = 'b_' + Date.now() + '_' + Math.floor(Math.random()*10000);
var name = window.__lastName || '';
var mime = b.type || 'application/octet-stream';
var chunkSize = 262144;
var offset = 0;
MCBlobBridge.postMessage(JSON.stringify({type:'start',id:tid,name:name,mime:mime}));
function nextChunk(){
  if(offset >= b.size){
    MCBlobBridge.postMessage(JSON.stringify({type:'end',id:tid}));
    return;
  }
  var slice = b.slice(offset, offset + chunkSize);
  offset += chunkSize;
  var r = new FileReader();
  r.onload = function(){
    var res = r.result || '';
    var c = res.indexOf(',');
    var b64 = c >= 0 ? res.substring(c+1) : '';
    MCBlobBridge.postMessage(JSON.stringify({type:'chunk',id:tid,data:b64}));
    setTimeout(nextChunk, 0);
  };
  r.onerror = function(){
    MCBlobBridge.postMessage(JSON.stringify({type:'err',id:tid,msg:'read'}));
  };
  r.readAsDataURL(slice);
}
nextChunk();
}catch(e){ MCBlobBridge.postMessage(JSON.stringify({type:'err',msg:String(e)})); }})();"""
        webView.evaluateJavascript(js, null)
    }

    fun handleBlobPayload(rawJson: String) {
        try {
            val o = JSONObject(rawJson)
            val type = o.optString("type", "")
            val tid = o.optString("id", "default")
            when (type) {
                "err" -> {
                    activeBlobs.remove(tid)
                    toast("Dosya indirilemedi")
                }
                "start" -> {
                    val name = o.optString("name", "").trim()
                    val mime = o.optString("mime", "application/octet-stream").ifBlank { "application/octet-stream" }
                    activeBlobs[tid] = BlobBuffer(name, mime)
                }
                "chunk" -> {
                    val buf = activeBlobs[tid] ?: return
                    val b64 = o.optString("data", "")
                    if (b64.isNotEmpty()) {
                        buf.stream.write(Base64.decode(b64, Base64.DEFAULT))
                    }
                }
                "end" -> {
                    val buf = activeBlobs.remove(tid) ?: return
                    val bytes = buf.stream.toByteArray()
                    var name = buf.name
                    if (name.isBlank()) {
                        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(buf.mime) ?: "bin"
                        name = "multiclaude-${System.currentTimeMillis()}.$ext"
                    }
                    promptRenameIfEnabled(name) { safeName ->
                        saveBytesToDownloads(safeName, buf.mime, bytes)
                    }
                }
                else -> {
                    val dataUrl = o.optString("data")
                    val comma = dataUrl.indexOf(',')
                    if (comma >= 0) {
                        val mime = o.optString("mime", "application/octet-stream")
                        var name = o.optString("name", "").trim()
                        if (name.isBlank()) {
                            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
                            name = "multiclaude-${System.currentTimeMillis()}.$ext"
                        }
                        val bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
                        promptRenameIfEnabled(name) { safeName ->
                            saveBytesToDownloads(safeName, mime, bytes)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            toast("Dosya kaydedilemedi")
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
            promptRenameIfEnabled(name) { safeName ->
                saveBytesToDownloads(safeName, mime, bytes)
            }
        } catch (_: Exception) {
            toast("Dosya kaydedilemedi")
        }
    }

    private fun sanitizeName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "multiclaude-file" }

    /**
     * Aynı isimli dosya varsa uzantı noktasının önüne (1), (2) ... ekler:
     * mesela.zip -> mesela (1).zip
     * README     -> README (1)
     */
    fun uniqueFileName(baseName: String, exists: (String) -> Boolean): String {
        val clean = sanitizeName(baseName)
        if (!exists(clean)) return clean

        val (stem, ext) = splitStemAndExt(clean)
        var counter = 1
        while (counter < 10_000) {
            val candidate = "$stem ($counter)$ext"
            if (!exists(candidate)) return candidate
            counter++
        }
        return "$stem (${System.currentTimeMillis()})$ext"
    }

    private fun splitStemAndExt(fileName: String): Pair<String, String> {
        val lastDot = fileName.lastIndexOf('.')
        if (lastDot <= 0) return fileName to ""
        val lower = fileName.lowercase()
        val compoundSuffixes = listOf(".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst")
        for (suffix in compoundSuffixes) {
            if (lower.endsWith(suffix) && fileName.length > suffix.length) {
                val idx = fileName.length - suffix.length
                return fileName.substring(0, idx) to fileName.substring(idx)
            }
        }
        return fileName.substring(0, lastDot) to fileName.substring(lastDot)
    }

    private fun existsInMediaStore(displayName: String): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        return try {
            val proj = arrayOf(MediaStore.Downloads._ID)
            val sel = "${MediaStore.Downloads.DISPLAY_NAME} = ?"
            activity.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                proj,
                sel,
                arrayOf(displayName),
                null
            )?.use { it.count > 0 } ?: false
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveUniqueName(rawName: String): String {
        val clean = sanitizeName(rawName)
        return if (Build.VERSION.SDK_INT >= 29) {
            uniqueFileName(clean) { existsInMediaStore(it) }
        } else {
            val dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: activity.filesDir
            uniqueFileName(clean) { File(dir, it).exists() }
        }
    }

    private fun saveBytesToDownloads(
        rawName: String,
        mime: String,
        bytes: ByteArray,
        sourceUrl: String = ""
    ): Pair<Uri, String>? {
        val safeName = resolveUniqueName(rawName)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = activity.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                if (uri != null) {
                    activity.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    SlotPrefs.addDownload(activity, safeName, mime, uri.toString(), bytes.size.toLong(), "ok", sourceUrl)
                    onDownloadsChanged()
                    notifyDownloadComplete(safeName, uri, mime)
                    toast("İndirilenler'e kaydedildi: $safeName")
                    return uri to safeName
                }
            }
            val dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: activity.filesDir
            if (!dir.exists()) dir.mkdirs()
            val f = File(dir, safeName)
            f.writeBytes(bytes)
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", f)
            SlotPrefs.addDownload(activity, safeName, mime, uri.toString(), bytes.size.toLong(), "ok", sourceUrl)
            onDownloadsChanged()
            notifyDownloadComplete(safeName, uri, mime)
            toast("Kaydedildi: $safeName")
            return uri to safeName
        } catch (_: Exception) {
            if (sourceUrl.isNotBlank()) {
                SlotPrefs.addDownload(activity, safeName, mime, "", 0L, "failed", sourceUrl)
                onDownloadsChanged()
            }
            toast("Dosya kaydedilemedi")
            return null
        }
    }

    /** İndirme tamamlandığında titreşimli ve Aç / Paylaş butonlu bildirim gösterir. */
    private fun notifyDownloadComplete(fileName: String, uri: Uri, mime: String) {
        val nm = activity.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(
                DL_CHANNEL,
                "İndirme Tamamlandı",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Dosya indirmeleri bittiğinde bildirim gönderir"
                enableVibration(true)
            }
            nm.createNotificationChannel(ch)
        }

        val nid = notifSeq.incrementAndGet()
        val safeMime = mime.ifBlank { "*/*" }

        val openIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, safeMime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val openPi = PendingIntent.getActivity(
            activity, nid, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val shareIntent = Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = safeMime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            "Paylaş"
        )
        val sharePi = PendingIntent.getActivity(
            activity, nid + 10000, shareIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val n = NotificationCompat.Builder(activity, DL_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("İndirme tamamlandı")
            .setContentText(fileName)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_menu_view, "Aç", openPi)
            .addAction(android.R.drawable.ic_menu_share, "Paylaş", sharePi)
            .build()

        try {
            nm.notify(nid, n)
        } catch (_: SecurityException) { }
    }

    fun openDownload(uriStr: String, mime: String) {
        try {
            val uri = Uri.parse(uriStr)
            val i = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(i)
        } catch (_: Exception) {
            toast("Bu dosyayı açacak uygulama bulunamadı")
        }
    }

    fun shareUri(uri: Uri, mime: String) {
        try {
            val i = Intent(Intent.ACTION_SEND).apply {
                type = mime.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(i, "Paylaş"))
        } catch (_: Exception) {
            toast("Paylaşılamadı")
        }
    }

    fun shareDownload(uriStr: String, mime: String) {
        shareUri(Uri.parse(uriStr), mime)
    }

    fun copyUrl(url: String) {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("multiclaude_url", url))
        toast("Bağlantı kopyalandı")
    }

    companion object {
        const val DL_CHANNEL = "mc_downloads"
        const val HOOK_JS = """(function(){if(window.__bh)return;window.__bh=1;var m=new Map();var c=URL.createObjectURL;URL.createObjectURL=function(o){var u=c.call(URL,o);try{if(o instanceof Blob){m.set(u,o);if(m.size>10)m.delete(m.keys().next().value)}}catch(e){}return u};window.__getBlob=function(u){return m.get(u)};var oc=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){try{if(this.download)window.__lastName=this.download}catch(e){}return oc.apply(this,arguments)};})();"""
    }
}
