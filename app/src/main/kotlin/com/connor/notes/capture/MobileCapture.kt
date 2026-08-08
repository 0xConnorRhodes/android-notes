package com.connor.notes.capture

import com.connor.notes.org.hasTag
import com.connor.notes.sync.CouchSync
import com.connor.notes.sync.NoteEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The org tag that opts a synced note into the mobile-capture target picker.
 *  Add it to a note as a headline tag (`* Foo :mobile-capture:`) or a
 *  document tag (`#+FILETAGS: :mobile-capture:`). */
const val MOBILE_CAPTURE_TAG = "mobile-capture"

/** Synced notes carrying [tag] (headline tag or `#+FILETAGS:`), newest-first.
 *  Reads + scans every note off disk on IO — the personal note set is small,
 *  so this is fast and avoids any server round-trip. */
suspend fun listNotesWithTag(sync: CouchSync, tag: String = MOBILE_CAPTURE_TAG): List<NoteEntry> =
    withContext(Dispatchers.IO) {
        sync.listNotes().filter { e ->
            runCatching { hasTag(e.file.readText(), tag) }.getOrDefault(false)
        }
    }

/** Splice a captured [snippet] (a headline + optional body, as typed in the
 *  capture buffer) onto the end of [existing] note text, with exactly one
 *  blank line separating it from the prior content (org convention).
 *
 *  A blank / star-only snippet (the user dismissed the buffer without typing)
 *  is treated as "nothing captured" and returns [existing] unchanged, so the
 *  caller can detect a no-op by reference/`==` equality and skip the push. */
fun appendCaptureSection(existing: String, snippet: String): String {
    val body = snippet.trim('\n', ' ', '\t', '\r')
    // Just the seed headline with no title → nothing to capture.
    if (body.isEmpty() || body == "*" || body == "* ") return existing
    val ex = existing.trimEnd()
    return if (ex.isEmpty()) body else "$ex\n\n$body"
}
