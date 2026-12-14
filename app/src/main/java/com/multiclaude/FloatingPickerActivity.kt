package com.multiclaude

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/** Yüzen pencere WebView'i için dosya seçici köprüsü. */
class FloatingPickerActivity : ComponentActivity() {
    private var delivered = false
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        val uris: Array<Uri>? = if (r.resultCode == RESULT_OK && d != null) {
            val cd = d.clipData
            if (cd != null && cd.itemCount > 0) Array(cd.itemCount) { i -> cd.getItemAt(i).uri }
            else d.data?.let { arrayOf(it) }
        } else null
        delivered = true
        FloatingService.deliverFileResult(uris)
        finish()
    }

    private fun makeIntent(action: String, multi: Boolean, mimes: Array<String>): Intent {
        return Intent(action).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (mimes.size == 1) mimes[0] else "*/*"
            if (mimes.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, mimes)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multi)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val multi = intent.getBooleanExtra("multi", false)
        val mimes = intent.getStringArrayExtra("mimes") ?: emptyArray()
        try {
            picker.launch(makeIntent(Intent.ACTION_OPEN_DOCUMENT, multi, mimes))
        } catch (_: Exception) {
            try {
                picker.launch(Intent.createChooser(makeIntent(Intent.ACTION_GET_CONTENT, multi, mimes), "Dosya seç"))
            } catch (_: Exception) {
                delivered = true
                FloatingService.deliverFileResult(null)
                finish()
            }
        }
    }

    override fun onDestroy() {
        if (!delivered && isFinishing) FloatingService.deliverFileResult(null)
        super.onDestroy()
    }
}
