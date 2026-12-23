package com.multiclaude

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** GitHub Releases'tan güncelleme kontrolü yapar; SemVer, izin ve SHA-256 doğrulaması içerir. */
class AppUpdateManager(private val activity: Activity) {
    data class Release(
        val tag: String,
        val name: String,
        val url: String,
        val notes: String,
        val expectedSha256: String? = null
    )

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
                if (connection.responseCode !in 200..299) {
                    throw IllegalStateException("GitHub HTTP ${connection.responseCode}")
                }
                val json = connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
                val assets = json.optJSONArray("assets") ?: throw IllegalStateException("APK bulunamadı")
                var apkUrl = ""
                var fallbackUrl = ""
                var foundUnsigned = false
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    if (!name.endsWith(".apk", ignoreCase = true)) continue
                    val url = asset.optString("browser_download_url")
                    val lower = name.lowercase()
                    if (lower.contains("unsigned")) {
                        foundUnsigned = true
                        continue
                    }
                    if (!lower.contains("debug")) {
                        apkUrl = url
                        break
                    } else if (fallbackUrl.isBlank()) {
                        fallbackUrl = url
                    }
                }
                if (apkUrl.isBlank()) apkUrl = fallbackUrl
                if (apkUrl.isBlank()) {
                    throw IllegalStateException(
                        if (foundUnsigned) "Release içinde yalnızca imzasız APK var; önce GitHub Secrets keystore ekleyin."
                        else "Release içinde kurulabilir APK yok"
                    )
                }
                val notes = json.optString("body")
                val sha = extractSha256(notes)
                val release = Release(
                    tag = json.optString("tag_name"),
                    name = json.optString("name", json.optString("tag_name")),
                    url = apkUrl,
                    notes = notes,
                    expectedSha256 = sha
                )
                activity.runOnUiThread { callback(release, null) }
            } catch (e: Exception) {
                activity.runOnUiThread { callback(null, e.message ?: "Güncelleme kontrolü başarısız") }
            } finally {
                connection?.disconnect()
            }
        }
    }

    fun canInstallPackages(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            activity.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openInstallPermissionSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")
                )
                activity.startActivity(intent)
            } catch (_: Exception) { }
        }
    }

    fun downloadAndInstall(release: Release, progress: (Int) -> Unit, callback: (Boolean, String) -> Unit) {
        if (!canInstallPackages()) {
            openInstallPermissionSettings()
            callback(false, "Önce 'Bilinmeyen uygulamaları yükle' iznini açıp tekrar deneyin")
            return
        }

        executor.execute {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(release.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "MultiClaude-Android")
                }
                if (connection.responseCode !in 200..299) throw IllegalStateException("APK indirilemedi (HTTP ${connection.responseCode})")
                val total = connection.contentLengthLong
                val file = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "multiclaude-update.apk")
                file.parentFile?.mkdirs()
                if (file.exists()) file.delete()

                val digest = MessageDigest.getInstance("SHA-256")
                var copied = 0L
                connection.inputStream.use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read: Int
                        while (input.read(buffer).also { read = it } >= 0) {
                            if (read == 0) continue
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            copied += read
                            if (total > 0) {
                                val pct = ((copied * 100) / total).toInt().coerceIn(0, 100)
                                activity.runOnUiThread { progress(pct) }
                            }
                        }
                    }
                }

                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                val expected = release.expectedSha256?.lowercase()
                if (!expected.isNullOrBlank() && actualSha != expected) {
                    file.delete()
                    throw IllegalStateException("APK bütünlük (SHA-256) doğrulaması başarısız")
                }

                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.runOnUiThread {
                    try {
                        activity.startActivity(intent)
                        callback(true, "Kurulum ekranı açıldı")
                    } catch (_: Exception) {
                        callback(false, "Android kurulum ekranı açılamadı")
                    }
                }
            } catch (e: Exception) {
                activity.runOnUiThread { callback(false, e.message ?: "Güncelleme indirilemedi") }
            } finally {
                connection?.disconnect()
            }
        }
    }

    fun shutdown() { executor.shutdownNow() }

    companion object {
        private val SHA_REGEX = Regex("\\b[a-fA-F0-9]{64}\\b")

        fun extractSha256(text: String?): String? {
            if (text.isNullOrBlank()) return null
            return SHA_REGEX.find(text)?.value?.lowercase()
        }

        /** remote sürümü current sürümünden büyükse true döner (SemVer uyumlu). */
        fun isNewerVersion(remote: String, current: String): Boolean {
            val rParts = parseVersion(remote)
            val cParts = parseVersion(current)
            val maxLen = maxOf(rParts.size, cParts.size)
            for (i in 0 until maxLen) {
                val r = rParts.getOrElse(i) { 0 }
                val c = cParts.getOrElse(i) { 0 }
                if (r != c) return r > c
            }
            return false
        }

        private fun parseVersion(raw: String): List<Int> {
            return raw.trim()
                .removePrefix("v")
                .removePrefix("V")
                .substringBefore('-')
                .split('.')
                .map { it.toIntOrNull() ?: 0 }
        }
    }
}
