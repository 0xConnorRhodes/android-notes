package com.connor.notes.ui.editor

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.connor.notes.NotesApp
import com.connor.notes.data.WritableDataSource
import com.connor.notes.org.EditorFoldState
import com.connor.notes.org.editorFoldState
import com.connor.notes.org.normalizeProjPrefix
import com.connor.notes.org.parseExpanded
import com.connor.notes.sendtoagent.NoteSendContext
import com.connor.notes.sync.FileDataSource
import com.connor.notes.ui.resolveSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Local-write debounce for the editor's continuous autosave. Short on
 *  purpose — contents must survive a navigation/crash — while the actual
 *  CouchDB upload is coalesced separately by `CouchSync.pushLocal` (~1s). */
private const val AUTOSAVE_DEBOUNCE_MS = 500L

/** Document editor route: loads the full note text from the data source, then
 *  hands it to the shared [OrgEditor] in **autosave mode**. Every change is
 *  debounced to a durable local write on the app-lifetime scope (so contents
 *  are never lost — not even if this screen is dismissed mid-debounce), and
 *  each write enqueues a debounced CouchDB push via
 *  [WritableDataSource.write] → `CouchSync.pushLocal`.
 *
 *  There is no Save button: leaving the editor flushes the final text and
 *  hands it back via [onClose] so the document view re-renders.
 *
 *  [autoFocus] raises the soft keyboard and focuses the field — used only for
 *  notes just created in-app (empty create dialog / quick note / new task).
 *  [caret] optionally places the caret at a seed offset (e.g. after `- `). */
@Composable
fun EditorScreen(
    app: NotesApp,
    sourceType: String,
    sourceArg: String,
    onClose: (text: String, scrollLine: Int, foldState: EditorFoldState) -> Unit,
    autoFocus: Boolean = false,
    caret: Int = -1,
    /** 0-based source line to show at the top. -1 opens at the top of the note. */
    scrollLine: Int = -1,
    /** Screen Y (px) the tapped line sat at in view mode (double-tap
     *  entry): the editor keeps that line at that Y instead of pinning
     *  it to the top. -1 disables the anchor. */
    anchorY: Int = -1,
    /** Note-switcher search result: open [path] in view mode. [text] is the
     *  flushed buffer (already persisted) for the splice-back into the
     *  document below. Null disables the pull-to-search gesture. */
    onOpenNote: ((path: String, text: String, foldState: EditorFoldState) -> Unit)? = null,
    /** Note-search create result: create opens [path] in the editor
     *  (document under it). [text] is the flushed buffer, as [onOpenNote]. */
    onCreateNote: ((path: String, text: String, foldState: EditorFoldState) -> Unit)? = null,
    /** Fold state carried from view mode (decoded by the NavHost from the
     *  document entry's saved state). Null when the editor was opened
     *  without a document behind it: the loaded text's own defaults
     *  (`:VISIBILITY: folded`) then apply. */
    initialFoldState: EditorFoldState? = null,
) {
    val context = LocalContext.current
    val prefs by app.preferences.flow.collectAsState(initial = com.connor.notes.data.PreferencesData())
    val src = remember(sourceType, sourceArg) { resolveSource(context, app, sourceType, sourceArg) }
    var loaded by remember { mutableStateOf<Pair<String, String>?>(null) }
    // Cold-start shortcuts resolve a disk-only FileDataSource; attach the
    // engine when it comes up so autosave actually pushes. Do not key load
    // on this — the file is already on disk.
    LaunchedEffect(src) {
        val fds = src as? FileDataSource ?: return@LaunchedEffect
        if (fds.sync != null) return@LaunchedEffect
        app.syncReady.first { it }
        fds.sync = app.sync
    }
    LaunchedEffect(src) {
        val name = src?.name ?: "Edit"
        val text = if (src != null) withContext(Dispatchers.IO) { runCatching { src.content() }.getOrDefault("") } else ""
        loaded = name to text
        // Record the load-time byte count so a future "loaded empty then flushed
        // empty" data-loss incident is diagnosable — the editor's load is the
        // one step prior incident telemetry couldn't see.
        com.connor.notes.telemetry.Telemetry.event(
            "note_editor_open",
            mapOf("path" to sourceArg, "bytes" to text.length),
        )
    }
    val data = loaded
    if (data != null) {
        val writer = src as? WritableDataSource
        var latestText by remember { mutableStateOf(data.second) }
        val startFoldState = remember(data.second, initialFoldState) {
            initialFoldState ?: parseExpanded(data.second).editorFoldState()
        }
        var latestFoldState by remember { mutableStateOf(startFoldState) }
        var saveJob by remember { mutableStateOf<Job?>(null) }
        fun persist(text: String, immediate: Boolean) {
            val w = writer ?: return
            saveJob?.cancel()
            // appScope (not the screen's lifecycle) so a dismiss/clear can't
            // cancel a pending write — the whole point of "never lost".
            saveJob = app.appScope.launch {
                // Guard against wiping a note that has real content. This editor
                // autosaves on every change and flushes on close with no Save
                // button / discard guard, so a load race (content() threw → "",
                // or the file was momentarily empty during a sync pull) would
                // otherwise persist empty over the real note. Re-read the
                // *current* source content (not the stale load-time text) and
                // refuse a blank-over-nonblank write. A deliberate "empty this
                // note" edit isn't supported from this no-Save flow; it needs
                // an explicit confirm elsewhere. (CouchSync.pushOne is the
                // server-side backstop that enforces the same rule for every
                // write path.)
                if (text.isBlank()) {
                    val current = withContext(Dispatchers.IO) { runCatching { w.content() }.getOrDefault("") }
                    if (current.isNotBlank()) {
                        com.connor.notes.telemetry.Telemetry.event(
                            "note_save_refused_empty",
                            mapOf("sourceArg" to sourceArg, "current_bytes" to current.length),
                        )
                        return@launch
                    }
                }
                if (!immediate) delay(AUTOSAVE_DEBOUNCE_MS)
                withContext(Dispatchers.IO) { runCatching { w.write(text) } }
            }
        }
        OrgEditor(
            initialText = data.second,
            title = data.first,
            initialFoldState = startFoldState,
            onFoldStateChange = { latestFoldState = it },
            autoFocus = autoFocus,
            initialCaret = caret,
            initialScrollLine = scrollLine,
            initialAnchorY = anchorY,
            textScale = prefs.textScale.toFloat(),
            toolbar = prefs.toolbar,
            attachScope = app.appScope,
            onChange = { text ->
                latestText = text
                persist(text, immediate = false)
            },
            onClose = { line ->
                persist(latestText, immediate = true) // flush so nothing is lost
                // Hand back the normalized text: FileDataSource.write
                // stores the PROJ shorthand as a trailing :proj: tag, and
                // the document view re-renders from this hand-back, so it
                // must show the stored form, not the raw buffer. The
                // buffer itself is never rewritten while editing.
                onClose(normalizeProjPrefix(latestText), line, latestFoldState)
            },
            sendContext = { text, selStart, selEnd ->
                NoteSendContext.forEditor(sourceArg, data.first, text, selStart, selEnd)
            },
            linkNotesDir = (src as? FileDataSource)?.let { app.notesDir },
            linkCurrentPath = (src as? FileDataSource)?.relativePath ?: "",
            onCreateNote = onCreateNote?.let { create ->
                { path ->
                    persist(latestText, immediate = true)
                    create(path, normalizeProjPrefix(latestText), latestFoldState)
                }
            },
            onOpenNote = onOpenNote?.let { open ->
                { path ->
                    // Leaving via note-switch: flush the autosave so the
                    // picked note (and any Back to this one) sees the edits.
                    persist(latestText, immediate = true)
                    open(path, normalizeProjPrefix(latestText), latestFoldState)
                }
            },
        )
    } else {
        Text("Loading…")
    }
}
