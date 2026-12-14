package com.multiclaude

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** GitHub Releases üzerinden yeni sürüm denetimi, ilerleme takibi ve SHA-256 doğrulamalı indirme. */
object Updater {
    private val REPO_RE = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
    private val SHA_RE = Regex("sha256[:=]\\s*([a-fA-F0-9]{64})")

    data class DownloadResult(val bytes: ByteArray, val sha256: String, val verified: Boolean?)

    fun check(c: Context, repo: String, token: String): JSONObject {
        val o = JSONObject()
        val cleanRepo = repo.trim()
        if (!REPO_RE.matches(cleanRepo)) {
            return o.put("ok", false).put("error", "Geçersiz depo adı (kullanıcı/depo)")
        }
        var h: HttpURLConnection? = null
        try {
            val pInfo = c.packageManager.getPackageInfo(c.packageName, 0)
            val cur = PackageInfoCompat.getLongVersionCode(pInfo)
            val curName = pInfo.versionName ?: "1.0.0"
            h = (URL("https://api.github.com/repos/$cleanRepo/releases/latest").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "MultiClaude")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
                connectTimeout = 10000
                readTimeout = 15000
            }
            if (h.responseCode != 200) return o.put("ok", false).put("error", "HTTP " + h.responseCode)
            val j = JSONObject(h.inputStream.bufferedReader().use { it.readText() })
            val tag = j.optString("tag_name")
            fun semverCode(s: String): Long {
                val nums = s.removePrefix("v").removePrefix("V").split('.').mapNotNull { it.filter(Char::isDigit).toLongOrNull() }
                val maj = nums.getOrElse(0) { 0L }
                val min = nums.getOrElse(1) { 0L }
                val pat = nums.getOrElse(2) { 0L }
                return maj * 1_000_000L + min * 1_000L + pat
            }
            val latestSem = semverCode(tag)
            val curSem = semverCode(curName)
            val latest = (tag.substringAfterLast('.').filter { it.isDigit() }.toLongOrNull() ?: 0L) + 1L
            var asset = ""
            val assets = j.optJSONArray("assets")
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) asset = a.optString("url")
            }
            val notes = j.optString("body")
            val expectedSha = SHA_RE.find(notes)?.groupValues?.getOrNull(1)?.lowercase() ?: ""
            o.put("ok", true).put("current", cur).put("latest", latest).put("tag", tag)
                .put("available", latestSem > curSem).put("currentName", curName).put("page", j.optString("html_url"))
                .put("asset", asset).put("notes", notes.take(400)).put("sha256", expectedSha)
        } catch (e: Exception) {
            o.put("ok", false).put("error", e.message ?: "hata")
        } finally {
            h?.disconnect()
        }
        return o
    }

    fun download(
        token: String,
        assetApiUrl: String,
        expectedSha256: String = "",
        onProgress: ((Int) -> Unit)? = null
    ): DownloadResult? {
        if (!assetApiUrl.startsWith("https://")) return null
        var h: HttpURLConnection? = null
        var conn: HttpURLConnection? = null
        return try {
            h = (URL(assetApiUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10000
                readTimeout = 30000
                setRequestProperty("Accept", "application/octet-stream")
                setRequestProperty("User-Agent", "MultiClaude")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            val code = h.responseCode
            conn = if (code in 300..399) {
                val loc = h.getHeaderField("Location") ?: return null
                if (!loc.startsWith("https://")) return null
                (URL(loc).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 30000
                    setRequestProperty("User-Agent", "MultiClaude")
                }
            } else h
            if (conn.responseCode !in 200..299) return null
            val total = conn.contentLengthLong
            val md = MessageDigest.getInstance("SHA-256")
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var readTotal = 0L
            var lastPct = -1
            conn.inputStream.use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    bos.write(buf, 0, n)
                    md.update(buf, 0, n)
                    readTotal += n
                    if (total > 0 && onProgress != null) {
                        val pct = ((readTotal * 100) / total).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                }
            }
            onProgress?.invoke(100)
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            val verified = if (expectedSha256.isNotBlank()) sha.equals(expectedSha256, ignoreCase = true) else null
            DownloadResult(bos.toByteArray(), sha, verified)
        } catch (_: Exception) {
            null
        } finally {
            if (conn !== h) conn?.disconnect()
            h?.disconnect()
        }
    }
}
