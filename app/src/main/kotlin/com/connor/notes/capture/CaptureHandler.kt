package com.connor.notes.capture

import android.content.Context
import android.net.Uri
import android.widget.Toast
import com.connor.notes.NotesApp
import com.connor.notes.sync.CouchSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** org-protocol capture — appends a captured headline to a configured note.
 *
 *  Mirrors the original's `capture.dart`. the original app offers a target picker
 *  (clipboard / scratch / document); this single-device port instead appends
 *  to a fixed "capture target" note (default `inbox.org` in the synced `notes`
 *  tree), creating it if absent, then lets the sync engine push it.
 *
 *  Accepted URI shapes (case-insensitive scheme/host):
 *    org-protocol://capture?url=…&title=…&body=…
 *    org-protocol://capture/url/title/body   (slash-encoded, as Emacs sends) */
object CaptureHandler {

    private val schemes = setOf("org-protocol", "org-protocol-debug", "org-protocol-profile")

    fun isCaptureUri(uri: Uri): Boolean = uri.scheme?.lowercase() in schemes &&
        uri.host?.lowercase() == "capture"

    /** Parse the url/title/body triple from either query or path form. */
    fun parsePayload(uri: Uri): Triple<String?, String?, String?> {
        val url = uri.getQueryParameter("url")
        if (url != null || uri.queryParameterNames.isNotEmpty()) {
            return Triple(url, uri.getQueryParameter("title"), uri.getQueryParameter("body"))
        }
        // Slash form: org-protocol://capture/<template>/<url>/<title>/<body>
        val segs = uri.pathSegments // ["capture", tpl?, url?, title?, body?]
        val after = segs.drop(1) // drop "capture"
        // The first segment may be a template key; if it has 3 remaining use them.
        val (u, t, b) = when (after.size) {
            in 0..1 -> Triple(null, null, null)
            3 -> Triple(after[0], after[1], after[2])
            else -> Triple(after[0], after.getOrNull(1), after.getOrNull(2)) // template + 2
        }
        return Triple(u?.let { decode(it) }, t?.let { decode(it) }, b?.let { decode(it) })
    }

    private fun decode(s: String): String =
        runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    /** Append the capture and nudge sync. Runs on IO; returns the target path. */
    suspend fun capture(app: NotesApp, uri: Uri): String? = withContext(Dispatchers.IO) {
        if (!isCaptureUri(uri)) return@withContext null
        val sync = app.sync ?: return@withContext null
        val (url, title, body) = parsePayload(uri)
        val target = app.preferences.load().captureTarget
        val headline = buildHeadline(url, title, body)
        appendToNote(sync, target, headline)
        target
    }

    private fun buildHeadline(url: String?, title: String?, body: String?): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd EEE HH:mm", Locale.getDefault()).format(Date())
        val header = when {
            !url.isNullOrEmpty() && !title.isNullOrEmpty() -> "[[$url][$title]]"
            !url.isNullOrEmpty() -> "[[$url]]"
            !title.isNullOrEmpty() -> title
            else -> "Captured: $stamp"
        }
        val sb = StringBuilder("\n* $header\n")
        sb.append("  :PROPERTIES:\n  :CAPTURED: $stamp\n  :END:\n")
        if ((!url.isNullOrEmpty() || !title.isNullOrEmpty())) sb.append("  Captured: $stamp\n")
        if (!body.isNullOrEmpty()) sb.append("\n  ").append(body.replace("\n", "\n  ")).append('\n')
        return sb.toString()
    }

    private fun appendToNote(sync: CouchSync, relPath: String, snippet: String) {
        val file: File = sync.localFile(relPath)
        file.parentFile?.mkdirs()
        val existing = if (file.exists()) file.readText().trimEnd() else ""
        val merged = if (existing.isEmpty()) snippet.trimStart('\n') else "$existing\n$snippet"
        file.writeText(merged)
        sync.pushLocal(relPath, merged)
        com.connor.notes.notifications.AgendaAlarms.refreshSoon()
    }

    /** Convenience: run capture off the main thread with a toast. */
    fun runWithToast(context: Context, app: NotesApp, uri: Uri) {
        app.appScope.launch {
            val target = runCatching { capture(app, uri) }.getOrNull()
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    target?.let { "Captured to $it" } ?: "Capture failed",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
}
