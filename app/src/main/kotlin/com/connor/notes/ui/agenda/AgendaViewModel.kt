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

    init { reload() }

    /** Re-scan every synced note for TODO headlines. Cheap (disk reads + parse),
     *  so safe to call on sync updates / resume. */
    fun reload() {
        viewModelScope.launch {
            val t0 = android.os.SystemClock.elapsedRealtime()
            _list.value = _list.value.copy(loading = true)
            val sync = app.sync
            val notes: List<NoteEntry> = withContext(Dispatchers.IO) {
                // The sync engine's list is just the local .org files; when
                // there is no engine (e2e sync opt-out) list the notes dir
                // directly, the same local-only pattern AgendaAlarms uses,
                // so the agenda still reflects what is on disk.
                if (sync != null) sync.listNotes() else listOrgFiles(app.notesDir)
            }
            val scanned = notes.filter { e -> AGENDA_SKIP_PREFIXES.none { e.path.startsWith(it) } }
            val all = mutableListOf<TodoEntry>()
            for (note in scanned) {
                try {
                    val text = withContext(Dispatchers.IO) { note.file.readText() }
                    val parsed = withContext(Dispatchers.Default) {
                        OrgParser.parse(text).also { applyDefaultVisibility(it); expandAll(it) }
                    }
                    all += parsed.todoEntries(note.path, text)
                } catch (_: Exception) { /* skip unparseable / missing note */ }
            }
            all.sortWith(compareBy({ it.keyword.lowercase() }, { it.sourcePath }, { it.line }))
            _list.value = AgendaListState(loading = false, entries = all)
            // One line per scan, on the app's own clock: the agenda-corpus
            // e2e scenario reads it as the tap->populated measurement, and
            // it is the per-scan telemetry for "why is the Agenda slow".
            val ms = android.os.SystemClock.elapsedRealtime() - t0
            Log.i(TAG, "agenda_scan_ms=$ms files=${scanned.size} entries=${all.size}")
            Telemetry.event(
                "agenda_scan",
                mapOf("ms" to ms, "files" to scanned.size, "entries" to all.size),
            )
        }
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
