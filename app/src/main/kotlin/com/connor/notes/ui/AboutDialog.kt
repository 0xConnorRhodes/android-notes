package com.connor.notes.ui

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.connor.notes.BuildConfig

/** The About dialog — version + support/changelog links, mirroring the original's
 *  `components/about.dart`. Shown via a plain platform [AlertDialog] so it can
 *  be launched from the start-page menu without a Compose context. */
object AboutDialog {

    private const val SUPPORT_URL = "https://github.com/amake/the original app/issues"
    private const val CHANGELOG_URL = "https://github.com/amake/the original app/blob/main/CHANGELOG.md"

    fun show(context: Context) {
        AlertDialog.Builder(context)
            .setTitle("Notes")
            .setMessage(
                buildString {
                    append("Notes (Android, Kotlin port)\n")
                    val hash = BuildConfig.SOURCE_HASH.removePrefix("SRCHASH:")
                    val shortHash = if (hash == "dev") "dev" else hash.take(12)
                    append("Version ${BuildConfig.VERSION_NAME} ($shortHash)\n\n")
                    append("A native Org Mode file viewer with CouchDB sync.")
                }
            )
            .setPositiveButton("Support") { _, _ -> open(context, SUPPORT_URL) }
            .setNeutralButton("Changelog") { _, _ -> open(context, CHANGELOG_URL) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun open(context: Context, url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show() }
    }
}
