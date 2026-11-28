package com.connor.notes.ui.agenda

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.connor.notes.NotesApp
import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgParser
import com.connor.notes.org.OrgSection
import com.connor.notes.org.OrgSerializer
import com.connor.notes.org.PlanningEdit
import com.connor.notes.org.TodoEntry
import com.connor.notes.org.recalculateHeadlineStats
import com.connor.notes.org.refileSection
import com.connor.notes.org.replaceNode
import com.connor.notes.org.unfoldForRefile
import com.connor.notes.org.withCycledTodo
import com.connor.notes.sync.FileDataSource
import com.connor.notes.org.applyDefaultVisibility
import com.connor.notes.org.cycleVisibilityOf
import com.connor.notes.org.expandAll
import com.connor.notes.org.headlineLineMap
import com.connor.notes.org.todoEntries
import com.connor.notes.sync.NoteEntry
import com.connor.notes.sync.listOrgFiles
import com.connor.notes.ui.SingleFlight
import com.connor.notes.telemetry.Telemetry
import android.util.Log
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Note folders excluded from the agenda, mirroring Emacs'
 *  `me/collect-org-agenda-files` skip list: `s/` holds saved-article dumps
 *  with no actionable TODOs; `.git/` is the repo metadata. Paths are relative
 *  to the notes vault root (the same relpaths the sync engine stores). */
private val AGENDA_SKIP_PREFIXES = listOf("s/", ".git/")

data class AgendaListState(
    val loading: Boolean = true,
    val entries: List<TodoEntry> = emptyList(),
)

/** State of the reader pane (the top half of the Agenda split view). */
data class AgendaDocState(
    val path: String? = null,
    val loading: Boolean = false,
    val doc: OrgDocument? = null,
    /** headline section → 1-based source line, for scroll-to-line. */
    val lineFor: Map<OrgSection, Int> = emptyMap(),
    val error: String? = null,
    /** Line the reader pane should scroll to; cleared once consumed. */
    val scrollToLine: Int? = null,
    /** The (path, line) of the entry the user last tapped — drives the list
     *  row highlight. Unlike [scrollToLine] it is NOT consumed. */
    val selectedLine: Int? = null,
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

    // The Agenda page is composed off-screen from app launch (the home
    // pager keeps both tabs), so this scan runs at launch and the list is
    // normally ready before the tab is first tapped.
    init { reload() }

    private class ScanResult(val entries: List<TodoEntry>, val files: Int, val skipped: Int)

    /** Re-scan every synced note for TODO headlines. Safe to call on sync
     *  updates / resume / tab activation; concurrent calls coalesce. */
    fun reload() = scans.request { scan() }

    private suspend fun scan() {
        val t0 = android.os.SystemClock.elapsedRealtime()
        _list.value = _list.value.copy(loading = true)
        val sync = app.sync
        // The whole scan runs on background dispatchers, one hop in and one
        // out. It used to return to the main thread three times per note
        // (after listing, reading and parsing) and ran todoEntries — a
        // regex pass over every line of the note — on the main thread;
        // with ~1.8k notes that kept the main looper busy for the whole
        // scan and the system declared the app unresponsive (2026-11-27).
        val result = withContext(Dispatchers.IO) {
            // The sync engine's list is just the local .org files; when
            // there is no engine (e2e sync opt-out) list the notes dir
            // directly, the same local-only pattern AgendaAlarms uses,
            // so the agenda still reflects what is on disk.
            val notes = if (sync != null) sync.listNotes() else listOrgFiles(app.notesDir)
            val scanned = notes.filter { e -> AGENDA_SKIP_PREFIXES.none { e.path.startsWith(it) } }
            // Read and gate on IO, parse on Default. Most notes have no
            // active TODO headline at all (79% of the bytes on the vault
            // this ships against) and are dropped here, without an AST.
            val candidates = ArrayList<Pair<String, String>>()
            var skipped = 0
            for (note in scanned) {
                val text = try { note.file.readText() } catch (_: Exception) { continue }
                try {
                    if (OrgParser.mayHaveActiveTodo(text)) candidates += note.path to text else skipped++
                } catch (_: Exception) { /* skip unreadable note */ }
            }
            val entries = withContext(Dispatchers.Default) { parseEntries(candidates) }
            ScanResult(entries, scanned.size, skipped)
        }
        _list.value = AgendaListState(loading = false, entries = result.entries)
        // One line per scan, on the app's own clock: the agenda-corpus e2e
        // scenario reads it as the tap->populated measurement, and it is
        // the per-scan telemetry for "why is the Agenda slow".
        val ms = android.os.SystemClock.elapsedRealtime() - t0
        Log.i(TAG, "agenda_scan_ms=$ms files=${result.files} skipped=${result.skipped} entries=${result.entries.size}")
        Telemetry.event(
            "agenda_scan",
            mapOf(
                "ms" to ms, "files" to result.files,
                "skipped" to result.skipped, "entries" to result.entries.size,
            ),
        )
    }

    /** Full parse of the notes that passed the gate, then their TODO
     *  entries in list order. No visibility work: todoEntries walks every
     *  section regardless of fold state. */
    private fun parseEntries(candidates: List<Pair<String, String>>): List<TodoEntry> {
        val all = ArrayList<TodoEntry>()
        for ((path, text) in candidates) {
            try {
                all += OrgParser.parse(text).todoEntries(path, text)
            } catch (_: Exception) { /* skip unparseable note */ }
        }
        all.sortWith(compareBy({ it.keyword.lowercase() }, { it.sourcePath }, { it.line }))
        return all
    }

    /** Load [entry]'s note into the reader pane (if not already open) and
     *  scroll to its headline line. */
    fun select(entry: TodoEntry) {
        if (_doc.value.path == entry.sourcePath) {
            _doc.value = _doc.value.copy(scrollToLine = entry.line, selectedLine = entry.line)
            return
        }
        _doc.value = AgendaDocState(
            path = entry.sourcePath, loading = true,
            scrollToLine = entry.line, selectedLine = entry.line,
        )
        viewModelScope.launch {
            try {
                val file = app.sync?.localFile(entry.sourcePath) ?: File(app.notesDir, entry.sourcePath)
                val text = withContext(Dispatchers.IO) { file.readText() }
                val parsed = withContext(Dispatchers.Default) {
                    OrgParser.parse(text).also { applyDefaultVisibility(it); expandAll(it) }
                }
                val lineFor = withContext(Dispatchers.Default) { headlineLineMap(text, parsed) }
                _doc.value = AgendaDocState(
                    path = entry.sourcePath,
                    doc = parsed,
                    lineFor = lineFor,
                    scrollToLine = entry.line,
                    selectedLine = entry.line,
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
    // note in view mode: cycle TODO, Schedule, Refile. Every edit serializes
    // the whole document and writes it through FileDataSource, so the sync
    // push, merge-on-write and agenda-alarm refresh all apply, then the task
    // list is re-scanned.

    /** Cycle a reader-pane heading's TODO keyword forward and persist. */
    fun cycleTodo(section: OrgSection) {
        val doc = _doc.value.doc ?: return
        val path = _doc.value.path ?: return
        commitDoc(path, cycled(doc, section))
    }

    /** Cycle the TODO keyword of the task [entry] (a list-row swipe) in its
     *  source note and persist, without opening the reader pane. */
    fun cycleEntry(entry: TodoEntry) {
        withEntrySection(entry) { doc, section -> commitDoc(entry.sourcePath, cycled(doc, section)) }
    }

    /** Load [entry]'s source document and the section at its line, for the
     *  list-row swipe-left menu actions (Schedule / Refile). */
    fun loadEntrySection(entry: TodoEntry, onReady: (OrgDocument, OrgSection) -> Unit) {
        withEntrySection(entry, onReady)
    }

    private fun withEntrySection(entry: TodoEntry, block: (OrgDocument, OrgSection) -> Unit) {
        viewModelScope.launch {
            try {
                val file = app.sync?.localFile(entry.sourcePath) ?: File(app.notesDir, entry.sourcePath)
                val text = withContext(Dispatchers.IO) { file.readText() }
                val parsed = withContext(Dispatchers.Default) {
                    OrgParser.parse(text).also { applyDefaultVisibility(it); expandAll(it) }
                }
                val section = withContext(Dispatchers.Default) {
                    headlineLineMap(text, parsed).entries.firstOrNull { it.value == entry.line }?.key
                } ?: return@launch
                block(parsed, section)
            } catch (_: Exception) { /* note vanished mid-gesture: no-op */ }
        }
    }

    private fun cycled(doc: OrgDocument, section: OrgSection): OrgDocument {
        val h = section.headline ?: return doc
        val newHeadline = h.withCycledTodo(doc.todoSettings)
        val after = doc.replaceNode(section, OrgSection(newHeadline, section.body)) as OrgDocument
        return recalculateHeadlineStats(after, newHeadline)
    }

    /** Apply the Schedule overlay's picks to [section] in the document at
     *  [path] (the reader doc, or one loaded for a list-row entry). Returns
     *  null on success or the raw refusal text, like DocumentViewModel. */
    fun applySchedule(path: String, doc: OrgDocument, section: OrgSection,
                      scheduled: PlanningEdit.Pick?, deadline: PlanningEdit.Pick?): String? {
        val next = PlanningEdit.applyToSection(section, scheduled, deadline)
            ?: return "Nothing to set: no date picked"
        commitDoc(path, doc.replaceNode(section, next) as OrgDocument)
        return null
    }

    /** Refile [moving] under [destination] (null = Top level) in the
     *  document at [path]. Returns the moved section's new instance. */
    fun refileHeading(path: String, doc: OrgDocument, moving: OrgSection, destination: OrgSection?): OrgSection? {
        doc.unfoldForRefile(destination)
        val result = doc.refileSection(moving, destination) ?: return null
        commitDoc(path, result.doc)
        return result.moved
    }

    /** Persist [newDoc] as the note at [path]; if the reader pane has that
     *  note open, swap its document too, and re-scan the task list. */
    private fun commitDoc(path: String, newDoc: OrgDocument) {
        if (_doc.value.path == path) {
            _doc.value = _doc.value.copy(doc = newDoc, revision = _doc.value.revision + 1)
        }
        val text = OrgSerializer.serialize(newDoc)
        app.appScope.launch {
            runCatching { FileDataSource.at(path, app.notesDir, app.sync).write(text) }
            reload()
        }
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
