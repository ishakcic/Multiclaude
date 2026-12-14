package com.multiclaude

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

object Termux {
    const val PKG = "com.termux"
    const val PERM = "com.termux.permission.RUN_COMMAND"
    var onResult: ((Int, String, String, Int, String) -> Unit)? = null
    @Volatile
    var sessionSecret: String = ""
}

/** Termux, komut bitince sonucu buraya gönderir. */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val secret = intent.getStringExtra("secret") ?: ""
        if (Termux.sessionSecret.isNotEmpty() && secret != Termux.sessionSecret) return
        val id = intent.getIntExtra("execId", 0)
        val b = intent.getBundleExtra("result")
        val out = b?.getString("stdout") ?: ""
        val err = b?.getString("stderr") ?: ""
        val code = b?.getInt("exitCode", -1) ?: -1
        val msg = b?.getString("errmsg") ?: ""
        Termux.onResult?.invoke(id, out, err, code, msg)
    }
}
