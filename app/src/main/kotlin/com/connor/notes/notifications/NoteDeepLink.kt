package com.connor.notes.notifications

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.connor.notes.MainActivity

/** Deep link for opening a synced note by path: `orgnotes://note/<path>`.
 *
 *  Agenda notifications carry one per note (distinct data URI + distinct
 *  PendingIntent request code, so outstanding notifications for different
 *  notes never collide) and MainActivity maps it back to
 *  `document/couch/<path>` — the same identifier the home list navigates
 *  with. The path is Uri-encoded with `/` kept, so `dn/260214.org` survives
 *  as two segments and an encoded path round-trips through pathSegments. */
object NoteDeepLink {
    const val SCHEME = "orgnotes"
    const val HOST = "note"
    const val ACTION_TEST_AGENDA = "com.connor.notes.debugtools.AGENDA_TEST"

    /** Same flags as the launcher shortcuts (see QuickActions): CLEAR_TOP is
     *  what forces `onNewIntent` when MainActivity's singleTask task already
     *  exists — without it a warm tap just resumes whatever was on screen. */
    private const val FLAGS =
        Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP

    fun uriFor(path: String): Uri =
        Uri.parse("$SCHEME://$HOST/${Uri.encode(path, "/")}")

    /** The note path carried by [uri], or null for other URIs. */
    fun pathFrom(uri: Uri): String? {
        if (!SCHEME.equals(uri.scheme, true) || uri.host != HOST) return null
        return uri.pathSegments.takeIf { it.isNotEmpty() }
            ?.joinToString("/")
            ?.takeIf { it.isNotBlank() }
    }

    /** Content intent for an agenda notification. Explicit component: no
     *  resolver dialog. The manifest filter exists so `am start -d` and
     *  implicit VIEWs of the same URI resolve too. */
    fun openIntent(context: Context, path: String): Intent =
        Intent(Intent.ACTION_VIEW, uriFor(path), context, MainActivity::class.java)
            .addFlags(FLAGS)
}
