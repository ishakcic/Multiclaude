package com.multiclaude

import android.app.ActivityManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Native tek-kaynak durum yöneticisi (SharedPreferences):
 * - Hesap kartları (ad, etiket, renk, resetAt, resetStartAt, desktop, lastUrl, needsAuth, resetDurations, limitHitsToday)
 * - Uygulama ayarları (tema, görünüm modu, max_live / oto RAM, son açılan hesaba devam et, yeniden adlandırma, uygulama kilidi)
 * - İndirme geçmişi (başarılı / başarısız + tekrar deneme URL'si)
 */
object SlotPrefs {
    private const val PREF_NAME = "mc_state"
    private const val KEY_SLOTS = "slots"
    private const val KEY_THEME = "theme"
    private const val KEY_VIEW_MODE = "view_mode"
    private const val KEY_MAX_LIVE = "max_live"
    private const val KEY_AUTO_RAM = "auto_ram"
    private const val KEY_AUTO_RESUME = "auto_resume"
    private const val KEY_LAST_SLOT = "last_active_slot"
    private const val KEY_DOWNLOADS = "downloads"
    private const val KEY_MIGRATED = "migrated_from_web_v2"
    private const val KEY_RENAME_BEFORE_DL = "rename_before_dl"
    private const val KEY_APP_LOCK = "app_lock_enabled"
    private const val KEY_AUTO_OPEN_DL = "auto_open_download"
    private const val KEY_AUTO_SHARE_DL = "auto_share_download"

    private const val DEFAULT_URL = "https://claude.ai/"
    private const val MAX_DURATION_SAMPLES = 8
    private const val MAX_DOWNLOAD_HISTORY = 100

    private val COLORS = arrayOf(
        "#D97757", "#34D399", "#38BDF8", "#A78BFA",
        "#FBBF24", "#FB7185", "#2DD4BF", "#818CF8"
    )

    private fun prefs(c: Context) = c.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private fun pad2(n: Int) = n.toString().padStart(2, '0')
    private fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    @Synchronized
    fun getSlots(c: Context): JSONArray {
        val raw = prefs(c).getString(KEY_SLOTS, null)
        if (!raw.isNullOrBlank()) {
            try {
                val arr = JSONArray(raw)
                if (arr.length() > 0) return arr
            } catch (_: Exception) { }
        }
        val defaults = JSONArray()
        for (i in 1..6) defaults.put(defaultSlot(i))
        prefs(c).edit().putString(KEY_SLOTS, defaults.toString()).apply()
        return defaults
    }

    fun defaultSlot(id: Int): JSONObject = JSONObject().apply {
        put("id", id)
        put("code", "S${pad2(id)}")
        put("name", "Hesap $id")
        put("tag", "Genel")
        put("color", COLORS[(id - 1).coerceAtLeast(0) % COLORS.size])
        put("resetAt", 0L)
        put("resetStartAt", 0L)
        put("desktop", false)
        put("lastUrl", DEFAULT_URL)
        put("needsAuth", false)
        put("resetDurations", JSONArray())
        put("limitHitsToday", 0)
        put("limitHitsDate", todayKey())
    }

    @Synchronized
    private fun saveSlots(c: Context, arr: JSONArray) {
        prefs(c).edit().putString(KEY_SLOTS, arr.toString()).apply()
    }

    /** Eski index.html localStorage verisini tek seferlik native yapıya taşır. */
    @Synchronized
    fun migrateFromWebIfNeeded(c: Context, legacyJson: String) {
        val p = prefs(c)
        if (p.getBoolean(KEY_MIGRATED, false)) return
        p.edit().putBoolean(KEY_MIGRATED, true).apply()
        if (legacyJson.isBlank() || legacyJson == "null") return
        try {
            val raw = JSONObject(legacyJson)
            val theme = raw.optString("theme", "warm")
            if (theme == "oled" || theme == "warm" || theme == "material") {
                setTheme(c, theme)
            }
            val arr = raw.optJSONArray("slots") ?: return
            if (arr.length() == 0) return
            val cleaned = JSONArray()
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                val id = s.optInt("id", i + 1)
                val obj = defaultSlot(id).apply {
                    put("code", s.optString("code", "S${pad2(id)}"))
                    put("name", s.optString("name", "Hesap $id"))
                    put("tag", s.optString("tag", "Genel"))
                    put("color", s.optString("color", COLORS[i % COLORS.size]))
                    val rAt = s.optLong("resetAt", 0L)
                    put("resetAt", rAt)
                    if (rAt > System.currentTimeMillis()) {
                        put("resetStartAt", System.currentTimeMillis())
                    }
                }
                cleaned.put(obj)
            }
            saveSlots(c, cleaned)
        } catch (_: Exception) { }
    }

    @Synchronized
    fun getSlot(c: Context, id: Int): JSONObject? {
        val arr = getSlots(c)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optInt("id") == id) return o
        }
        return null
    }

    @Synchronized
    fun updateSlot(c: Context, id: Int, block: (JSONObject) -> Unit): JSONObject? {
        val arr = getSlots(c)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optInt("id") == id) {
                block(o)
                saveSlots(c, arr)
                return o
            }
        }
        return null
    }

    @Synchronized
    fun addSlot(c: Context): JSONObject {
        val arr = getSlots(c)
        var maxId = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optInt("id") > maxId) maxId = o.optInt("id")
        }
        val nextId = (maxId + 1).coerceAtMost(12)
        val created = defaultSlot(nextId)
        arr.put(created)
        saveSlots(c, arr)
        return created
    }

    /** Son slotu kaldırır ve kaldırılan slotun ID'sini döndürür. */
    @Synchronized
    fun removeLastSlot(c: Context): Int {
        val arr = getSlots(c)
        if (arr.length() <= 1) return -1
        val last = arr.optJSONObject(arr.length() - 1) ?: return -1
        val removedId = last.optInt("id", -1)
        val next = JSONArray()
        for (i in 0 until arr.length() - 1) next.put(arr.get(i))
        saveSlots(c, next)
        if (getLastActiveSlot(c) == removedId) setLastActiveSlot(c, 0)
        return removedId
    }

    /** Günlük ve son 14 günlük kısıtlama geçmişini 1 artırır. */
    private fun incrementLimitHistory(o: JSONObject, today: String) {
        val storedDate = o.optString("limitHitsDate", "")
        val current = if (storedDate == today) o.optInt("limitHitsToday", 0) else 0
        o.put("limitHitsDate", today)
        o.put("limitHitsToday", current + 1)

        val history = o.optJSONObject("limitDailyHistory") ?: JSONObject()
        history.put(today, history.optInt(today, 0) + 1)
        // Sadece son 14 günü tutarak SharedPreferences boyutunu küçük bırak.
        val validKeys = HashSet<String>()
        val cal = java.util.Calendar.getInstance()
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        for (d in 0 until 14) {
            validKeys.add(sdf.format(cal.time))
            cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
        }
        val cleaned = JSONObject()
        val keys = history.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (validKeys.contains(k)) cleaned.put(k, history.optInt(k, 0))
        }
        o.put("limitDailyHistory", cleaned)
    }

    /** Bugün o slotun kaç kez limite takıldığını 1 artırır. */
    @Synchronized
    fun recordLimitHit(c: Context, id: Int) {
        val today = todayKey()
        updateSlot(c, id) { o -> incrementLimitHistory(o, today) }
    }

    @Synchronized
    fun setTimer(c: Context, id: Int, resetAt: Long, recordLearning: Boolean = true, countHit: Boolean = false) {
        val now = System.currentTimeMillis()
        updateSlot(c, id) { o ->
            o.put("resetAt", resetAt)
            o.put("resetStartAt", if (resetAt > now) now else 0L)
            if (recordLearning && resetAt > now) {
                val dur = resetAt - now
                if (dur in (5L * 60_000L)..(24L * 3600_000L)) {
                    val durs = o.optJSONArray("resetDurations") ?: JSONArray()
                    durs.put(dur)
                    val trimmed = JSONArray()
                    val start = (durs.length() - MAX_DURATION_SAMPLES).coerceAtLeast(0)
                    for (i in start until durs.length()) trimmed.put(durs.getLong(i))
                    o.put("resetDurations", trimmed)
                }
            }
            if (countHit && resetAt > now) {
                incrementLimitHistory(o, todayKey())
            }
        }
    }

    @Synchronized
    fun clearTimer(c: Context, id: Int) {
        updateSlot(c, id) { o ->
            o.put("resetAt", 0L)
            o.put("resetStartAt", 0L)
        }
    }

    /** Önceki reset sürelerine göre slotun ortalama yenileme süresini (ms) hesaplar. */
    @Synchronized
    fun getAverageResetDurationMs(c: Context, id: Int): Long {
        val o = getSlot(c, id) ?: return 0L
        val durs = o.optJSONArray("resetDurations") ?: return 0L
        if (durs.length() == 0) return 0L
        var sum = 0L
        var count = 0
        for (i in 0 until durs.length()) {
            val v = durs.optLong(i, 0L)
            if (v > 0L) {
                sum += v
                count++
            }
        }
        return if (count == 0) 0L else (sum.toDouble() / count.toDouble()).roundToLong()
    }

    fun isDesktop(c: Context, id: Int): Boolean = getSlot(c, id)?.optBoolean("desktop", false) ?: false

    fun setDesktop(c: Context, id: Int, enabled: Boolean) {
        updateSlot(c, id) { it.put("desktop", enabled) }
    }

    fun getLastUrl(c: Context, id: Int): String {
        val u = getSlot(c, id)?.optString("lastUrl", DEFAULT_URL) ?: DEFAULT_URL
        return if (u.startsWith("https://claude.ai")) u else DEFAULT_URL
    }

    fun setLastUrl(c: Context, id: Int, url: String) {
        if (!url.startsWith("https://claude.ai")) return
        updateSlot(c, id) { it.put("lastUrl", url) }
    }

    fun setNeedsAuth(c: Context, id: Int, needed: Boolean) {
        updateSlot(c, id) { it.put("needsAuth", needed) }
    }

    fun getTheme(c: Context): String = prefs(c).getString(KEY_THEME, "warm") ?: "warm"
    fun setTheme(c: Context, theme: String) {
        val t = when (theme) {
            "oled", "material", "warm" -> theme
            else -> "warm"
        }
        prefs(c).edit().putString(KEY_THEME, t).apply()
    }

    fun getViewMode(c: Context): String = prefs(c).getString(KEY_VIEW_MODE, "grid") ?: "grid"
    fun setViewMode(c: Context, mode: String) {
        val m = when (mode) {
            "grid", "compact", "list" -> mode
            else -> "grid"
        }
        prefs(c).edit().putString(KEY_VIEW_MODE, m).apply()
    }

    fun isAutoRam(c: Context): Boolean = prefs(c).getBoolean(KEY_AUTO_RAM, true)
    fun setAutoRam(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean(KEY_AUTO_RAM, enabled).apply()
    }

    fun getMaxLiveManual(c: Context): Int = prefs(c).getInt(KEY_MAX_LIVE, 4).coerceIn(2, 12)
    fun setMaxLiveManual(c: Context, n: Int) {
        prefs(c).edit().putInt(KEY_MAX_LIVE, n.coerceIn(2, 12)).apply()
    }

    /** Cihaz RAM bilgisine göre güvenli açık WebView sayısını önerir. */
    fun computeRecommendedMaxLive(c: Context): Int {
        return try {
            val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val totalGb = mi.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
            val base = when {
                totalGb >= 11.0 -> 8
                totalGb >= 7.5 -> 6
                totalGb >= 5.5 -> 4
                totalGb >= 3.5 -> 3
                else -> 2
            }
            if (mi.lowMemory) (base - 1).coerceAtLeast(2) else base
        } catch (_: Exception) {
            4
        }
    }

    fun getEffectiveMaxLive(c: Context): Int =
        if (isAutoRam(c)) computeRecommendedMaxLive(c) else getMaxLiveManual(c)

    fun isAutoResumeLastSlot(c: Context): Boolean = prefs(c).getBoolean(KEY_AUTO_RESUME, false)
    fun setAutoResumeLastSlot(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean(KEY_AUTO_RESUME, enabled).apply()
    }

    fun isRenameBeforeDownload(c: Context): Boolean = prefs(c).getBoolean(KEY_RENAME_BEFORE_DL, true)
    fun setRenameBeforeDownload(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean(KEY_RENAME_BEFORE_DL, enabled).apply()
    }

    fun isAutoOpenDownload(c: Context): Boolean = prefs(c).getBoolean(KEY_AUTO_OPEN_DL, false)
    fun setAutoOpenDownload(c: Context, enabled: Boolean) { prefs(c).edit().putBoolean(KEY_AUTO_OPEN_DL, enabled).apply() }
    fun isAutoShareDownload(c: Context): Boolean = prefs(c).getBoolean(KEY_AUTO_SHARE_DL, false)
    fun setAutoShareDownload(c: Context, enabled: Boolean) { prefs(c).edit().putBoolean(KEY_AUTO_SHARE_DL, enabled).apply() }

    fun isAppLockEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_APP_LOCK, false)
    fun setAppLockEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean(KEY_APP_LOCK, enabled).apply()
    }

    fun getLastActiveSlot(c: Context): Int = prefs(c).getInt(KEY_LAST_SLOT, 0)
    fun setLastActiveSlot(c: Context, id: Int) {
        prefs(c).edit().putInt(KEY_LAST_SLOT, id).apply()
    }

    // ---- İndirme Geçmişi ----
    @Synchronized
    fun getDownloads(c: Context): JSONArray {
        val raw = prefs(c).getString(KEY_DOWNLOADS, "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }

    @Synchronized
    fun addDownload(
        c: Context,
        name: String,
        mime: String,
        uri: String,
        sizeBytes: Long,
        status: String = "ok",
        sourceUrl: String = ""
    ): String {
        val arr = getDownloads(c)
        val id = System.currentTimeMillis().toString()
        val item = JSONObject().apply {
            put("id", id)
            put("name", name)
            put("mime", mime)
            put("uri", uri)
            put("size", sizeBytes)
            put("ts", System.currentTimeMillis())
            put("status", status)
            put("sourceUrl", sourceUrl)
        }
        val next = JSONArray()
        next.put(item)
        val limit = (MAX_DOWNLOAD_HISTORY - 1).coerceAtMost(arr.length())
        for (i in 0 until limit) next.put(arr.get(i))
        prefs(c).edit().putString(KEY_DOWNLOADS, next.toString()).apply()
        return id
    }

    @Synchronized
    fun updateDownloadProgress(c: Context, downloadId: String, downloaded: Long, total: Long, status: String) {
        val arr = getDownloads(c)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == downloadId) {
                o.put("downloaded", downloaded.coerceAtLeast(0L))
                o.put("total", total.coerceAtLeast(0L))
                o.put("progress", if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else -1)
                o.put("status", status)
                break
            }
        }
        prefs(c).edit().putString(KEY_DOWNLOADS, arr.toString()).apply()
    }

    @Synchronized
    fun updateDownload(c: Context, downloadId: String, uri: String, sizeBytes: Long, status: String) {
        val arr = getDownloads(c)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == downloadId) {
                o.put("uri", uri)
                o.put("size", sizeBytes)
                o.put("status", status)
                o.put("updatedAt", System.currentTimeMillis())
                break
            }
        }
        prefs(c).edit().putString(KEY_DOWNLOADS, arr.toString()).apply()
    }

    @Synchronized
    fun removeDownload(c: Context, downloadId: String) {
        val arr = getDownloads(c)
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") != downloadId) next.put(o)
        }
        prefs(c).edit().putString(KEY_DOWNLOADS, next.toString()).apply()
    }

    @Synchronized
    fun clearDownloads(c: Context) {
        prefs(c).edit().putString(KEY_DOWNLOADS, "[]").apply()
    }

    /** Kullanıcının hesap kartı ve uygulama ayarlarını dışa aktarmak için güvenli yedek. */
    @Synchronized
    fun buildBackupJson(c: Context): String = JSONObject().apply {
        put("format", "multiclaude-backup")
        put("version", 1)
        put("theme", getTheme(c))
        put("viewMode", getViewMode(c))
        put("autoRam", isAutoRam(c))
        put("maxLive", getMaxLiveManual(c))
        put("autoResume", isAutoResumeLastSlot(c))
        put("renameBeforeDl", isRenameBeforeDownload(c))
        put("slots", getSlots(c))
    }.toString()

    /** Oturum çerezlerini değil, yalnızca kullanıcı ayarlarını geri yükler. */
    @Synchronized
    fun restoreBackup(c: Context, raw: String): Boolean {
        return try {
            val o = JSONObject(raw)
            if (o.optString("format") != "multiclaude-backup") return false
            val incoming = o.optJSONArray("slots") ?: return false
            if (incoming.length() !in 1..12) return false
            val clean = JSONArray()
            for (i in 0 until incoming.length()) {
                val src = incoming.optJSONObject(i) ?: return false
                val id = (i + 1).coerceAtMost(12)
                clean.put(defaultSlot(id).apply {
                    put("code", src.optString("code", "S${pad2(id)}"))
                    put("name", src.optString("name", "Hesap $id"))
                    put("tag", src.optString("tag", "Genel"))
                    put("color", src.optString("color", COLORS[i % COLORS.size]))
                    put("desktop", src.optBoolean("desktop", false))
                })
            }
            saveSlots(c, clean)
            setTheme(c, o.optString("theme", "warm"))
            setViewMode(c, o.optString("viewMode", "grid"))
            setAutoRam(c, o.optBoolean("autoRam", true))
            setMaxLiveManual(c, o.optInt("maxLive", 4))
            setAutoResumeLastSlot(c, o.optBoolean("autoResume", false))
            setRenameBeforeDownload(c, o.optBoolean("renameBeforeDl", true))
            true
        } catch (_: Exception) { false }
    }

    @Synchronized
    fun buildDashboardStateJson(c: Context, materialAccentHex: String?): String {
        val today = todayKey()
        val dayLabels = arrayOf("", "Paz", "Pzt", "Sal", "Çar", "Per", "Cum", "Cmt")
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val weekKeys = ArrayList<Pair<String, String>>()
        val cal = java.util.Calendar.getInstance()
        cal.add(java.util.Calendar.DAY_OF_YEAR, -6)
        for (i in 0..6) {
            val key = sdf.format(cal.time)
            val lbl = dayLabels[cal.get(java.util.Calendar.DAY_OF_WEEK)]
            weekKeys.add(key to lbl)
            cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        }
        val dayTotals = HashMap<String, Int>()
        val slots = getSlots(c)
        val enriched = JSONArray()
        var totalHitsToday = 0
        var totalHitsWeek = 0

        for (i in 0 until slots.length()) {
            val src = slots.optJSONObject(i) ?: continue
            val copy = JSONObject(src.toString())
            val id = copy.optInt("id", i + 1)
            copy.put("avgResetMs", getAverageResetDurationMs(c, id))
            val hist = copy.optJSONObject("limitDailyHistory")
            val hitsToday = hist?.optInt(today, 0) ?: if (copy.optString("limitHitsDate", "") == today) {
                copy.optInt("limitHitsToday", 0)
            } else 0
            var hitsWeek = 0
            for ((wk, _) in weekKeys) {
                val cnt = hist?.optInt(wk, 0) ?: if (wk == today && copy.optString("limitHitsDate", "") == today) {
                    copy.optInt("limitHitsToday", 0)
                } else 0
                hitsWeek += cnt
                dayTotals[wk] = (dayTotals[wk] ?: 0) + cnt
            }
            totalHitsToday += hitsToday
            totalHitsWeek += hitsWeek
            copy.put("limitHitsToday", hitsToday)
            copy.put("limitHitsWeek", hitsWeek)
            enriched.put(copy)
        }

        val weeklyBars = JSONArray()
        for ((wk, lbl) in weekKeys) {
            weeklyBars.put(JSONObject().apply {
                put("date", wk)
                put("label", lbl)
                put("count", dayTotals[wk] ?: 0)
            })
        }

        return JSONObject().apply {
            put("theme", getTheme(c))
            put("viewMode", getViewMode(c))
            put("autoRam", isAutoRam(c))
            put("maxLive", getMaxLiveManual(c))
            put("recommendedMaxLive", computeRecommendedMaxLive(c))
            put("effectiveMaxLive", getEffectiveMaxLive(c))
            put("autoResume", isAutoResumeLastSlot(c))
            put("renameBeforeDl", isRenameBeforeDownload(c))
            put("autoOpenDl", isAutoOpenDownload(c))
            put("autoShareDl", isAutoShareDownload(c))
            put("appLock", isAppLockEnabled(c))
            put("materialAccent", materialAccentHex ?: "")
            put("totalHitsToday", totalHitsToday)
            put("totalHitsWeek", totalHitsWeek)
            put("weeklyBars", weeklyBars)
            put("slots", enriched)
        }.toString()
    }
}
