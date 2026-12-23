package com.multiclaude

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

class ResetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val slot = intent.getIntExtra("slot", 0)
        if (slot > 0) {
            Alarms.forget(context, slot)
            SlotPrefs.clearTimer(context, slot)
        }
        val title = intent.getStringExtra("title") ?: "Oturum aktif!"
        val body = intent.getStringExtra("body") ?: "Yenileme saati geldi."
        show(context, slot, title, body)
    }

    companion object {
        const val CHANNEL = "mc_reset_high"
        private const val GROUP_KEY = "com.multiclaude.RESET_GROUP"

        fun show(context: Context, slot: Int, title: String, body: String) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                val ch = NotificationChannel(
                    CHANNEL,
                    "Oturum Yenilendi",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Claude hesap limiti bittiğinde bildirim gönderir"
                    enableVibration(true)
                }
                nm.createNotificationChannel(ch)
            }

            val open = Intent(context, MainActivity::class.java)
                .putExtra("open_slot", slot)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pi = PendingIntent.getActivity(
                context,
                slot,
                open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setGroup(GROUP_KEY)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()

            // Slot bazlı sabit bildirim ID'si: aynı hesabın tekrar eden bildirimleri üst üste binmez.
            val notifId = 2000 + slot.coerceAtLeast(0)
            try {
                nm.notify(notifId, n)
            } catch (_: SecurityException) { }
        }
    }
}
