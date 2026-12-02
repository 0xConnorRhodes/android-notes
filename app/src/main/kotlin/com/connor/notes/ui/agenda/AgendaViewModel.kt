package com.connor.notes.ui.agenda

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.connor.notes.NotesApp
import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgSection
import com.connor.notes.org.PlanningEdit
import com.connor.notes.org.HeadlineId
import com.connor.notes.org.HeadlineRef
import com.connor.notes.org.NoteEdits
import com.connor.notes.org.TodoEntry
import com.connor.notes.org.Visibility
import com.connor.notes.org.findSection
import com.connor.notes.org.headlineId
import com.connor.notes.org.headlineIds
import com.connor.notes.org.parseExpanded
import com.connor.notes.org.recalculateHeadlineStats
import com.connor.notes.org.refileSection
import com.connor.notes.org.replaceNode
import com.connor.notes.org.unfoldForRefile
import com.connor.notes.org.withCycledTodo
import com.connor.notes.sync.FileDataSource
import com.connor.notes.org.cycleVisibilityOf
import com.connor.notes.org.headlineLineMap
import com.connor.notes.org.todoEntries
import com.connor.notes.sync.NoteEntry
import com.connor.notes.sync.listOrgFiles
import com.connor.notes.ui.SingleFlight
import com.connor.notes.telemetry.Telemetry
import android.util.Log
import android.widget.Toast
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AgendaListState(
    val loading: Boolean = true,
    val entries: List<TodoEntry> = emptyList(),
)

/** State of the reader pane (the top half of the Agenda split view). */
data class AgendaDocState(
    val path: String? = null,
    val loading: Boolean = false,
    val doc: OrgDocument? = null,
    /** Raw source text of [doc], exactly as read from disk. The reader
     *  pane maps a double tap to a source caret offset against this
     *  (OrgDocumentView's sourceText), the same mapping view mode uses. */
    val sourceText: String = "",
    /** headline section → 1-based source line, for scroll-to-line. Recomputed
     *  from the serialized text on every edit, so it matches the file. */
    val lineFor: Map<OrgSection, Int> = emptyMap(),
    val error: String? = null,
    /** Line the reader pane should scroll to; cleared once consumed. */
    val scrollToLine: Int? = null,
    /** The id of the entry the user last tapped — drives the list row
     *  highlight, and keeps doing so when an edit shifts its line. Unlike
     *  [scrollToLine] it is NOT consumed. */
    val selectedId: HeadlineId? = null,
    /** Bumped on in-place visibility mutations so the StateFlow emits even
     *  though the OrgDocument instance is unchanged (same fix as the document
     *  + narrow view models — folding mutates in place). */
    val revision: Int = 0,
)

/** Powers the Agenda tab: scans every synced note (except the skip folders)
 *  for active TODO headlines, and loads the selected note into the reader
 *  pane on demand. */
class AgendaViewModel(private val app: NotesApp) : ViewModel() {

    private val _list = MutableStateFlow(AgendaListState())
    val list: StateFlow<AgendaListState> = _list.asStateFlow()

    private val _doc = MutableStateFlow(AgendaDocState())
    val doc: StateFlow<AgendaDocState> = _doc.asStateFlow()

    /** Vault scans are single-flight: the tab fires up to three reload
     *  effects per activation (become-active, sync snapshot, resume) on top
     *  of its launch-time scan, and each used to be a full concurrent scan
     *  of every note. They now cost one running scan plus at most one
     *  queued rerun.
     *
     *  Initialisers run in textual order, and the `init` block below calls
     *  [reload], so this must stay declared ABOVE it (2026-11-28: declared
     *  below, the app crashed at launch with an NPE on a null `scans`). */
    private val scans = SingleFlight(viewModelScope)

    /** The scan + its per-note cache: one scan at a time (single-flight
     *  above), so this instance is confined and needs no locking.
     *  Above `init` for the same reason as [scans]: the scan hops to
     *  Dispatchers.Default, and that thread reached this field before the
     *  main thread had run the initializer (2026-12-02: a cold start
     *  crashed with an NPE on a null `todoScan`; it depends on which
     *  thread gets there first, so it is intermittent). */
    private val todoScan = TodoScan()

    // The Agenda page is composed off-screen from app launch (the home
    // pager keeps both tabs), so this scan runs at launch and the list is
    // normally ready before the tab is first tapped.
    init { reload() }

    /** Re-scan every synced note for TODO headlines. Safe to call on sync
     *  updates / resume / tab activation; concurrent calls coalesce, and
     *  notes whose mtime+size are unchanged are not read again. */
    fun reload() = scans.request { scan() }

    private suspend fun scan() {
        val t0 = android.os.SystemClock.elapsedRealtime()
        _list.value = _list.value.copy(loading = true)
        val sync = app.sync
        // The whole scan runs on a background dispatcher, one hop in and one
        // out. It used to return to the main thread three times per note
        // (after listing, reading and parsing) and ran todoEntries — a
        // regex pass over every line of the note — on the main thread;
        // with ~1.8k notes that kept the main looper busy for the whole
        // scan and the system declared the app unresponsive (2026-11-27).
        val result = withContext(Dispatchers.Default) {
            // The sync engine's list is just the local .org files; when
            // there is no engine (e2e sync opt-out) list the notes dir
            // directly, the same local-only pattern AgendaAlarms uses,
            // so the agenda still reflects what is on disk.
            val notes = if (sync != null) sync.listNotes() else listOrgFiles(app.notesDir)
            todoScan.scan(notes)
        }
        _list.value = AgendaListState(loading = false, entries = result.entries)
        // One line per scan, on the app's own clock: the agenda-corpus e2e
        // scenario reads it as the tap->populated measurement, and it is
        // the per-scan telemetry for "why is the Agenda slow".
        val ms = android.os.SystemClock.elapsedRealtime() - t0
        Log.i(
            TAG,
            "agenda_scan_ms=$ms files=${result.files} cached=${result.cached} " +
                "gated=${result.gated} parsed=${result.parsed} entries=${result.entries.size}",
        )
        Telemetry.event(
            "agenda_scan",
            mapOf(
                "ms" to ms, "files" to result.files, "cached" to result.cached,
                "gated" to result.gated, "parsed" to result.parsed,
                "entries" to result.entries.size,
            ),
        )
    }

    /** Load [entry]'s note into the reader pane (if not already open) and
     *  scroll to its headline line. The entry's line is a hint from scan
     *  time: the headline is located by [HeadlineRef] against the document
     *  on screen / on disk now, so an edit that shifted lines since the scan
     *  does not send the reader to the wrong heading. */
    fun select(entry: TodoEntry) {
        val cur = _doc.value
        if (cur.path == entry.sourcePath) {
            val line = cur.doc?.findSection(entry.ref)?.let { cur.lineFor[it] } ?: entry.line
            _doc.value = cur.copy(scrollToLine = line, selectedId = entry.id)
            return
        }
        _doc.value = AgendaDocState(
            path = entry.sourcePath, loading = true,
            scrollToLine = entry.line, selectedId = entry.id,
        )
        viewModelScope.launch {
            try {
                val text = readNote(entry.sourcePath)
                val parsed = withContext(Dispatchers.Default) { parseExpanded(text) }
                val lineFor = withContext(Dispatchers.Default) { headlineLineMap(text, parsed) }
                _doc.value = AgendaDocState(
                    path = entry.sourcePath,
                    doc = parsed,
                    sourceText = text,
                    lineFor = lineFor,
                    scrollToLine = lineFor[parsed.findSection(entry.ref)] ?: entry.line,
                    selectedId = entry.id,
                )
            } catch (e: Exception) {
                _doc.value = AgendaDocState(path = entry.sourcePath, error = e.message ?: e.toString())
            }
        }
    }

    /** UI calls this after scrolling so the same line isn't re-targeted. */
    fun consumeScrollTarget() {
        if (_doc.value.scrollToLine != null) {
            _doc.value = _doc.value.copy(scrollToLine = null)
        }
    }

    // --- Heading edits (the Agenda side of the view-mode swipe gestures) ---
    // Agenda task headers and reader-pane headings run the same edits as a
    // note in view mode: cycle TODO, Schedule, Refile. Every edit is one
    // read-modify-write of the note ([editNote]), so the sync push,
    // merge-on-write and agenda-alarm refresh all apply, then the task list
    // is re-scanned.

    /** Edits run one at a time, each on the note as it is on disk now (see
     *  [NoteEdits]): the list-row edit used to read, edit and write with no
     *  ordering against the next tap, so two swipes a few ms apart both
     *  edited the pre-edit text and the second write reverted the first. */
    private val edits = NoteEdits(app.appScope)

    /** Cycle a reader-pane heading's TODO keyword forward and persist. */
    fun cycleTodo(section: OrgSection) {
        val d = _doc.value
        val doc = d.doc ?: return
        val path = d.path ?: return
        val ref = refOf(doc, section, d.lineFor) ?: return
        editNote(path, notFound(path, ref)) { it.findSection(ref)?.let { s -> cycled(it, s) } }
    }

    /** Cycle the TODO keyword of the task [entry] (a list-row swipe) in its
     *  source note and persist, without opening the reader pane. [entry] may
     *  be from before the previous edit's re-scan: it is located by what the
     *  headline IS ([HeadlineRef]), not by where it was. */
    fun cycleEntry(entry: TodoEntry) {
        editNote(entry.sourcePath, notFound(entry.sourcePath, entry.ref)) { doc ->
            doc.findSection(entry.ref)?.let { cycled(doc, it) }
        }
    }

    /** Load [entry]'s source document and its headline, for the list-row
     *  swipe-left menu actions (Schedule / Refile). */
    fun loadEntrySection(entry: TodoEntry, onReady: (OrgDocument, OrgSection) -> Unit) {
        viewModelScope.launch {
            try {
                val text = readNote(entry.sourcePath)
                val parsed = withContext(Dispatchers.Default) { parseExpanded(text) }
                val section = withContext(Dispatchers.Default) { parsed.findSection(entry.ref) }
                    ?: run { say(notFound(entry.sourcePath, entry.ref)); return@launch }
                onReady(parsed, section)
            } catch (e: Exception) { say(notSaved(e)) }
        }
    }

    /** Clock in/out on the heading [section] (as seen in [doc]) in [path]. */
    fun clockToggle(path: String, doc: OrgDocument, section: OrgSection) {
        val ref = refOf(doc, section) ?: return
        val now = java.time.LocalDateTime.now()
        editNote(path, notFound(path, ref)) { fresh ->
            val s = fresh.findSection(ref) ?: return@editNote null
            val h = s.headline ?: return@editNote null
            val newH = if (com.connor.notes.org.OrgClock.headlineHasOpenClock(h)) {
                com.connor.notes.org.OrgClock.clockOutHeadline(h, now)
            } else {
                if (app.clockActive.value != null) null else com.connor.notes.org.OrgClock.clockInHeadline(h, now)
            } ?: return@editNote null
            fresh.replaceNode(s, OrgSection(newH, s.body)) as OrgDocument
        }
        app.refreshClock()
    }

    /** Clock in/out on a list-row [entry] in its source note. */
    fun clockEntry(entry: TodoEntry) {
        val now = java.time.LocalDateTime.now()
        editNote(entry.sourcePath, notFound(entry.sourcePath, entry.ref)) { fresh ->
            val s = fresh.findSection(entry.ref) ?: return@editNote null
            val h = s.headline ?: return@editNote null
            val newH = if (com.connor.notes.org.OrgClock.headlineHasOpenClock(h)) {
                com.connor.notes.org.OrgClock.clockOutHeadline(h, now)
            } else {
                if (app.clockActive.value != null) null else com.connor.notes.org.OrgClock.clockInHeadline(h, now)
            } ?: return@editNote null
            fresh.replaceNode(s, OrgSection(newH, s.body)) as OrgDocument
        }
        app.refreshClock()
    }

    /** Apply the Schedule overlay's picks to the heading [section] (as seen
     *  in [doc]) in the note at [path]. */
    fun applySchedule(path: String, doc: OrgDocument, section: OrgSection,
                      scheduled: PlanningEdit.Pick?, deadline: PlanningEdit.Pick?) {
        val ref = refOf(doc, section) ?: return
        val problem = if (scheduled == null && deadline == null) "Nothing to set: no date picked" else notFound(path, ref)
        editNote(path, problem) { fresh ->
            val s = fresh.findSection(ref) ?: return@editNote null
            PlanningEdit.applyToSection(s, scheduled, deadline)?.let { fresh.replaceNode(s, it) as OrgDocument }
        }
    }

    /** Refile [moving] under [destination] (null = Top level), both as seen
     *  in [doc], in the note at [path]. */
    fun refileHeading(path: String, doc: OrgDocument, moving: OrgSection, destination: OrgSection?) {
        val movingRef = refOf(doc, moving) ?: return
        val destRef = destination?.let { refOf(doc, it) }
        editNote(path, "Refile did not apply in ${path.substringAfterLast('/')}") { fresh ->
            val m = fresh.findSection(movingRef) ?: return@editNote null
            val dest = destRef?.let { fresh.findSection(it) }
            fresh.unfoldForRefile(dest)
            fresh.refileSection(m, dest)?.doc
        }
    }

    /** One read-modify-write of the note at [path] ([NoteEdits]): on the app
     *  scope so a write is never dropped with this ViewModel; through
     *  [FileDataSource] so a sync pull landing between the read and the
     *  write is merged, not clobbered, and the push and alarm refresh fire.
     *  [edit] sees the note as it is on disk NOW and returns the edited
     *  document, or null for nothing to write, in which case the user hears
     *  [problem] (a tap is never dropped silently). If the reader pane shows
     *  this note it gets the edited document, then the task list re-scans. */
    private fun editNote(path: String, problem: String, edit: (OrgDocument) -> OrgDocument?) {
        val source = FileDataSource.at(path, app.notesDir, app.sync)
        val job = edits.submit(
            read = { source.content() },
            write = { source.write(it) },
            edit = edit,
            prepare = { fresh -> _doc.value.takeIf { it.path == path }?.doc?.let { carryFolds(it, fresh) } },
            onOutcome = { outcome ->
                when (outcome) {
                    is NoteEdits.Outcome.Edited -> if (_doc.value.path == path) {
                        _doc.value = _doc.value.copy(
                            doc = outcome.doc, sourceText = outcome.text, lineFor = headlineLineMap(outcome.text, outcome.doc),
                            revision = _doc.value.revision + 1,
                        )
                    }
                    NoteEdits.Outcome.Nothing -> {
                        Telemetry.event("agenda_edit_miss", mapOf("path" to path, "problem" to problem))
                        say(problem)
                    }
                    is NoteEdits.Outcome.Failed -> {
                        Telemetry.event(
                            "agenda_edit_failed",
                            mapOf("path" to path, "error" to (outcome.error.message ?: outcome.error.toString())),
                        )
                        say(notSaved(outcome.error))
                    }
                }
            },
        )
        job.invokeOnCompletion { reload() }
    }

    /** Copy each headline's fold state from the reader's [old] document to
     *  the freshly parsed [fresh] one, by id — the old in-memory edit kept
     *  folds; a fresh parse would have reset them. */
    private fun carryFolds(old: OrgDocument, fresh: OrgDocument) {
        val before = HashMap<HeadlineId, Visibility>()
        for ((s, id) in old.headlineIds()) s.headline?.let { before[id] = it.visibility }
        for ((s, id) in fresh.headlineIds()) before[id]?.let { s.headline?.visibility = it }
    }

    /** [section]'s address as the caller last saw it: its id plus its line
     *  in the document it was taken from ([lineFor] when the caller has a
     *  current map, else the parse-time line). */
    private fun refOf(doc: OrgDocument, section: OrgSection, lineFor: Map<OrgSection, Int> = emptyMap()): HeadlineRef? =
        doc.headlineId(section)?.let { HeadlineRef(it, lineFor[section] ?: section.sourceLine + 1) }

    private fun readNote(path: String): String =
        (app.sync?.localFile(path) ?: File(app.notesDir, path)).readText()

    private fun cycled(doc: OrgDocument, section: OrgSection): OrgDocument {
        val h = section.headline ?: return doc
        val newHeadline = h.withCycledTodo(doc.todoSettings)
        val after = doc.replaceNode(section, OrgSection(newHeadline, section.body)) as OrgDocument
        return recalculateHeadlineStats(after, newHeadline)
    }

    private fun notFound(path: String, ref: HeadlineRef): String =
        "Not found in ${path.substringAfterLast('/')}: ${ref.id.title}"

    private fun notSaved(e: Exception): String = "Not saved: ${e.message ?: e.javaClass.simpleName}"

    /** Tell the user why an edit did not happen (Toast needs the main thread). */
    private fun say(message: String) {
        Log.w(TAG, "agenda edit: $message")
        viewModelScope.launch { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
    }

    /** Drop the open note and return to the full-screen task list. */
    fun clearSelection() {
        _doc.value = AgendaDocState()
    }

    /** Fold/unfold a section in the reader pane (transient — not persisted). */
    fun toggleSection(section: OrgSection) {
        val d = _doc.value.doc ?: return
        d.cycleVisibilityOf(section)
        _doc.value = _doc.value.copy(revision = _doc.value.revision + 1)
    }

    companion object {
        private const val TAG = "AgendaViewModel"

        fun factory(app: NotesApp): ViewModelProvider.Factory =
            com.connor.notes.ui.viewModelFactory { AgendaViewModel(app) }
    }
}
