package com.multiclaude

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle

/** "Paylaş" ve "metin seçimi" menülerinden gelen tekli/çoklu içeriği MainActivity'ye aktarır. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        var text: String? = null
        val uris = ArrayList<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                text = intent.getStringExtra(Intent.EXTRA_TEXT)
                val u = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                        else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
                if (u != null) uris.add(u)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                text = intent.getStringExtra(Intent.EXTRA_TEXT)
                val list = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                           else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                if (list != null) uris.addAll(list)
            }
            Intent.ACTION_PROCESS_TEXT -> text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
        }
        val out = Intent(this, MainActivity::class.java)
            .setAction("com.multiclaude.SHARE")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (text != null) out.putExtra("share_text", text)
        if (uris.isNotEmpty()) {
            out.putExtra("share_uri", uris[0].toString())
            out.putStringArrayListExtra("share_uris", ArrayList(uris.map { it.toString() }))
            val cd = ClipData.newRawUri("", uris[0])
            for (i in 1 until uris.size) cd.addItem(ClipData.Item(uris[i]))
            out.clipData = cd
            out.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(out)
        finish()
    }
}
