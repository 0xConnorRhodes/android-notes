package com.connor.notes.capture

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.connor.notes.NotesApp

/** Headless receiver for `org-protocol://capture` and `android.intent.action.SEND`
 *  (text/plain) shares. Mirrors the original's `CaptureActivity`: it writes the
 *  captured content to the configured note via [CaptureHandler] and finishes
 *  immediately, surfacing a toast. */
class CaptureActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = NotesApp.get(this)
        val intent = intent
        val uri = intent.data
        if (uri != null && CaptureHandler.isCaptureUri(uri)) {
            CaptureHandler.runWithToast(this, app, uri)
        } else if (intent.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            val title = intent.getStringExtra(Intent.EXTRA_TITLE)
            val synthetic = android.net.Uri.Builder()
                .scheme("org-protocol").authority("capture")
            if (text != null) synthetic.appendQueryParameter("body", text)
            if (title != null) synthetic.appendQueryParameter("title", title)
            CaptureHandler.runWithToast(this, app, synthetic.build())
        }
        finish()
    }
}
