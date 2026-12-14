package com.multiclaude

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/** Yüzen pencere WebView'i için dosya seçici köprüsü. */
class FloatingPickerActivity : ComponentActivity() {
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        val uris: Array<Uri>? = if (r.resultCode == RESULT_OK && d != null) {
            val cd = d.clipData
            if (cd != null && cd.itemCount > 0) Array(cd.itemCount) { i -> cd.getItemAt(i).uri }
            else d.data?.let { arrayOf(it) }
        } else null
        FloatingService.deliverFileResult(uris)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val multi = intent.getBooleanExtra("multi", false)
        val mimes = intent.getStringArrayExtra("mimes") ?: emptyArray()
        val i = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
        i.type = if (mimes.size == 1) mimes[0] else "*/*"
        if (mimes.size > 1) i.putExtra(Intent.EXTRA_MIME_TYPES, mimes)
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multi)
        try {
            picker.launch(Intent.createChooser(i, "Dosya seç"))
        } catch (_: Exception) {
            FloatingService.deliverFileResult(null)
            finish()
        }
    }
}
