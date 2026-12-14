package com.multiclaude

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** GitHub Releases üzerinden yeni sürüm denetimi ve indirme. Ağ çağrıları arka plan iş parçacığında yapılmalı. */
object Updater {
    private val REPO_RE = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")

    fun check(c: Context, repo: String, token: String): JSONObject {
        val o = JSONObject()
        val cleanRepo = repo.trim()
        if (!REPO_RE.matches(cleanRepo)) {
            return o.put("ok", false).put("error", "Geçersiz depo adı (kullanıcı/depo)")
        }
        var h: HttpURLConnection? = null
        try {
            val cur = PackageInfoCompat.getLongVersionCode(c.packageManager.getPackageInfo(c.packageName, 0))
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
            val latest = tag.substringAfterLast('.').filter { it.isDigit() }.toLongOrNull() ?: 0L
            var asset = ""
            val assets = j.optJSONArray("assets")
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) asset = a.optString("url")
            }
            o.put("ok", true).put("current", cur).put("latest", latest).put("tag", tag)
                .put("available", latest > cur).put("page", j.optString("html_url"))
                .put("asset", asset).put("notes", j.optString("body").take(400))
        } catch (e: Exception) {
            o.put("ok", false).put("error", e.message ?: "hata")
        } finally {
            h?.disconnect()
        }
        return o
    }

    fun download(token: String, assetApiUrl: String): ByteArray? {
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
            conn.inputStream.use { it.readBytes() }
        } catch (_: Exception) {
            null
        } finally {
            if (conn !== h) conn?.disconnect()
            h?.disconnect()
        }
    }
}
