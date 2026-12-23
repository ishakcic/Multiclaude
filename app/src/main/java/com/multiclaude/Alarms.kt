package com.multiclaude

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONObject

object Alarms {
    private const val KEY = "alarms"

    private fun prefs(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE)

    private fun load(c: Context): JSONObject =
        try { JSONObject(prefs(c).getString(KEY, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }

    private fun pending(c: Context, id: Int, title: String, body: String): PendingIntent {
        val i = Intent(c, ResetReceiver::class.java)
            .putExtra("slot", id)
            .putExtra("title", title)
            .putExtra("body", body)
        return PendingIntent.getBroadcast(
            c, id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openIntent(c: Context, id: Int): Intent =
        Intent(c, MainActivity::class.java)
            .putExtra("open_slot", id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    fun canExact(c: Context): Boolean {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    fun schedule(c: Context, id: Int, at: Long, title: String, body: String) {
        if (at <= System.currentTimeMillis()) return
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pending(c, id, title, body)
        try {
            val show = PendingIntent.getActivity(
                c, 7000 + id, openIntent(c, id),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi)
        } catch (_: SecurityException) {
            try {
                if (canExact(c)) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                }
            } catch (_: Exception) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
        val o = load(c)
        o.put(id.toString(), JSONObject().put("at", at).put("t", title).put("b", body))
        prefs(c).edit().putString(KEY, o.toString()).apply()
    }

    fun cancel(c: Context, id: Int) {
        val pi = PendingIntent.getBroadcast(
            c, id, Intent(c, ResetReceiver::class.java),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi)
            pi.cancel()
        }
        forget(c, id)
    }

    fun forget(c: Context, id: Int) {
        val o = load(c)
        o.remove(id.toString())
        prefs(c).edit().putString(KEY, o.toString()).apply()
    }

    fun restore(c: Context) {
        val o = load(c)
        val now = System.currentTimeMillis()
        val keys = ArrayList<String>()
        val it = o.keys()
        while (it.hasNext()) keys.add(it.next())
        for (k in keys) {
            val id = k.toIntOrNull() ?: continue
            val a = o.optJSONObject(k) ?: continue
            val at = a.optLong("at", 0L)
            val t = a.optString("t", "Oturum aktif!")
            val b = a.optString("b", "Yenileme saati geldi.")
            if (at > now) {
                schedule(c, id, at, t, b)
            } else {
                if (at > 0L) ResetReceiver.show(c, id, t, b)
                forget(c, id)
            }
        }
    }
}
