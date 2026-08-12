package com.connor.notes.ui.agenda

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.connor.notes.NotesApp
import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgParser
import com.connor.notes.org.OrgSection
import com.connor.notes.org.TodoEntry
import com.connor.notes.org.applyDefaultVisibility
import com.connor.notes.org.cycleVisibilityOf
import com.connor.notes.org.expandAll
import com.connor.notes.org.headlineLineMap
import com.connor.notes.org.todoEntries
import com.connor.notes.sync.NoteEntry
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
            _list.value = _list.value.copy(loading = true)
            val sync = app.sync
            val notes: List<NoteEntry> = if (sync != null) {
                withContext(Dispatchers.IO) { sync.listNotes() }
            } else emptyList()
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
                val file = app.sync?.localFile(entry.sourcePath)
                val text = if (file != null) withContext(Dispatchers.IO) { file.readText() } else ""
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
        fun factory(app: NotesApp): ViewModelProvider.Factory =
            com.connor.notes.ui.viewModelFactory { AgendaViewModel(app) }
    }
}
