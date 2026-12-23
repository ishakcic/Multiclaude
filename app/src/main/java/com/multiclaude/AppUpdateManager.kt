package com.multiclaude

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.webkit.URLUtil
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** GitHub Releases'tan güncelleme kontrolü yapar; kurulum Android'in onay ekranıyla tamamlanır. */
class AppUpdateManager(private val activity: Activity) {
    data class Release(val tag: String, val name: String, val url: String, val notes: String)

    private val executor = Executors.newSingleThreadExecutor()
    private val owner = "ishakcic"
    private val repo = "Multiclaude"

    fun checkLatest(callback: (Release?, String?) -> Unit) {
        executor.execute {
            var connection: HttpURLConnection? = null
            try {
                val endpoint = "https://api.github.com/repos/$owner/$repo/releases/latest"
                connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 12_000
                    readTimeout = 12_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "MultiClaude-Android")
                }
                if (connection.responseCode !in 200..299) throw IllegalStateException("GitHub HTTP ${connection.responseCode}")
                val json = connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
                val assets = json.optJSONArray("assets") ?: throw IllegalStateException("APK bulunamadı")
                var apkUrl = ""
                var fallbackUrl = ""
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    if (!name.endsWith(".apk", ignoreCase = true)) continue
                    val url = asset.optString("browser_download_url")
                    val lower = name.lowercase()
                    if (!lower.contains("debug") && !lower.contains("unsigned")) {
                        apkUrl = url
                        break
                    } else if (fallbackUrl.isBlank() && !lower.contains("unsigned")) {
                        fallbackUrl = url
                    }
                }
                if (apkUrl.isBlank()) apkUrl = fallbackUrl
                if (apkUrl.isBlank()) throw IllegalStateException("Release içinde APK yok")
                val release = Release(
                    json.optString("tag_name"),
                    json.optString("name", json.optString("tag_name")),
                    apkUrl,
                    json.optString("body")
                )
                activity.runOnUiThread { callback(release, null) }
            } catch (e: Exception) {
                activity.runOnUiThread { callback(null, e.message ?: "Güncelleme kontrolü başarısız") }
            } finally { connection?.disconnect() }
        }
    }

    fun downloadAndInstall(release: Release, progress: (Int) -> Unit, callback: (Boolean, String) -> Unit) {
        executor.execute {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(release.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "MultiClaude-Android")
                }
                if (connection.responseCode !in 200..299) throw IllegalStateException("APK indirilemedi")
                val total = connection.contentLengthLong
                val file = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "multiclaude-update.apk")
                file.parentFile?.mkdirs()
                var copied = 0L
                connection.inputStream.use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read: Int
                        while (input.read(buffer).also { read = it } >= 0) {
                            if (read == 0) continue
                            output.write(buffer, 0, read)
                            copied += read
                            if (total > 0) activity.runOnUiThread { progress(((copied * 100) / total).toInt().coerceIn(0, 100)) }
                        }
                    }
                }
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.runOnUiThread {
                    try { activity.startActivity(intent); callback(true, "Kurulum ekranı açıldı") }
                    catch (_: Exception) { callback(false, "Android kurulum ekranı açılamadı") }
                }
            } catch (e: Exception) {
                activity.runOnUiThread { callback(false, e.message ?: "Güncelleme indirilemedi") }
            } finally { connection?.disconnect() }
        }
    }

    fun shutdown() { executor.shutdownNow() }
}
