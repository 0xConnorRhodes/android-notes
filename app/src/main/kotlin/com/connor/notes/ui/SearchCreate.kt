package com.connor.notes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.connor.notes.NotesApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Create-from-search (design approved 2026-11-25, option B), shared by
 * every note search: the files screen's search field and the
 * [NoteSearchOverlay] shown from an open note (viewer, editor, narrow).
 * While searching, a round "+" button inside the search field (before
 * the clear button) creates a note named after the query, and the
 * no-results screen offers the same action as a row under the
 * "No notes match" text. The results list itself never gets a
 * create row.
 *
 * The new file is named after the query with spaces replaced by
 * hyphens, plus `.org` ("my new note" -> "my-new-note.org"), in the
 * notes root, with casing and everything else exactly as typed. The
 * button and row show only when the query is non-empty, carries no
 * path separator, and no existing note's file name matches the
 * candidate. File-name comparison ignores case, the same case
 * handling the search itself uses (path contains, ignoreCase).
 */

/** Candidate filename for a search query, or "" when none can be created. */
internal fun candidateFilename(query: String): String {
    val q = query.trim()
    if (q.isEmpty() || q.contains('/') || q.contains('\\')) return ""
    return "${q.replace(' ', '-')}.org"
}

/** True when some note's filename (basename of its path) equals [candidate], ignoring case. */
internal fun exactNoteExists(candidate: String, notePaths: Iterable<String>): Boolean {
    if (candidate.isEmpty()) return false
    return notePaths.any { it.substringAfterLast('/').equals(candidate, ignoreCase = true) }
}

/** Visibility for the in-field "+" button and the no-results create row. */
internal fun showCreateFromSearch(query: String, notePaths: Iterable<String>): Boolean {
    val candidate = candidateFilename(query)
    return candidate.isNotEmpty() && !exactNoteExists(candidate, notePaths)
}

/**
 * Create the note for [candidate] (from [candidateFilename]) exactly as
 * the files screen's create-from-search always has: through the sync
 * engine when it is ready, otherwise the same local-file fallback.
 * Callers then open the returned path the way a freshly created note
 * is opened (document + editor with autofocus, via onCreateAndEdit).
 */
internal suspend fun createNoteFromSearch(app: NotesApp, candidate: String) {
    withContext(Dispatchers.IO) {
        val s = app.sync
        if (s != null) {
            s.createNote(candidate)
        } else {
            val f = File(app.notesDir, candidate)
            f.parentFile?.mkdirs()
            if (!f.exists()) f.writeText("")
            com.connor.notes.notifications.AgendaAlarms.refreshSoon()
        }
    }
}

/** The round "+" button inside a search field. Shared so the files
 *  screen and the overlay cannot drift. */
@Composable
internal fun SearchCreateButton(
    query: String,
    notePaths: Iterable<String>,
    onCreate: () -> Unit,
) {
    if (!showCreateFromSearch(query, notePaths)) return
    IconButton(
        onClick = onCreate,
        modifier = Modifier.size(30.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary),
    ) {
        Icon(
            Icons.Filled.Add,
            contentDescription = "Create note",
            tint = Color.White,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** The no-results "Create note \"<query>\"" row. Shared as above. */
@Composable
internal fun SearchCreateRow(query: String, onCreate: () -> Unit) {
    val q = query.trim()
    Row(
        modifier = Modifier.clickable { onCreate() }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Add, null, tint = MaterialTheme.colorScheme.primary)
        Text(
            "Create note \"$q\"",
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
