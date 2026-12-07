package com.connor.notes.ui.narrow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.connor.notes.NotesApp
import com.connor.notes.data.WritableDataSource
import com.connor.notes.org.CheckboxState
import com.connor.notes.org.NarrowSlot
import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgListItem
import com.connor.notes.org.OrgParser
import com.connor.notes.org.OrgSection
import com.connor.notes.org.OrgSerializer
import com.connor.notes.org.applyDefaultVisibility
import com.connor.notes.org.carryFoldState
import com.connor.notes.org.applySubtreeEditorFoldState
import com.connor.notes.org.cycleVisibilityOf
import com.connor.notes.org.subtreeEditorFoldState
import com.connor.notes.org.expandAll
import com.connor.notes.org.headlineLineMap
import com.connor.notes.org.pathTo
import com.connor.notes.org.recalculateHeadlineStats
import com.connor.notes.org.recalculateListStats
import com.connor.notes.org.refileSection
import com.connor.notes.org.replaceNode
import com.connor.notes.org.sectionForTarget
import com.connor.notes.org.shouldRefreshNarrowSection
import com.connor.notes.org.spliceSectionEdit
import com.connor.notes.org.toPlainText
import com.connor.notes.org.unfoldForRefile
import com.connor.notes.org.withCycledTodo
import com.connor.notes.ui.bindEngine
import com.connor.notes.ui.resolveSource
import com.connor.notes.telemetry.Telemetry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Debounce for the narrow editor's continuous autosave — mirrors
 *  EditorScreen's AUTOSAVE_DEBOUNCE_MS. */
private const val NARROW_AUTOSAVE_DEBOUNCE_MS = 500L

data class NarrowUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val title: String = "",
    val doc: OrgDocument? = null,
    val section: OrgSection? = null,
    /** Bumped on in-place visibility mutations so the StateFlow emits (see
     *  $home_repo/apps/android/learnings/folding-narrowing-noop-stateflow-bump.md). */
    val revision: Int = 0,
)

/** Loads the parent document and resolves the narrow [target] to a section.
 *  The narrow editor autosaves: every edit is spliced back into the parent
 *  doc and persisted (debounced), with an immediate flush on editor close —
 *  no Save button, same UX as the document editor. */
class NarrowViewModel(
    private val app: NotesApp,
    val sourceType: String,
    val sourceArg: String,
    private val target: String,
) : ViewModel() {

    private val _state = MutableStateFlow(NarrowUiState())
    val state = _state.asStateFlow()
    val source = resolveSource(app, app, sourceType, sourceArg)
    private var autosaveJob: Job? = null
    /** The narrow editor's splice anchor: a path-addressed slot (see
     *  [spliceSectionEdit]) captured on the first autosave. Path-addressed so
     *  it survives every-save tree rebuilds and buffer edits that change the
     *  section's own shape. Cleared when a remote reload re-resolves the
     *  section underneath us. */
    private var slot: NarrowSlot? = null

    init {
        load()
        val src = source
        if (src is com.connor.notes.sync.FileDataSource) {
            src.bindEngine(app, viewModelScope) { engine ->
                engine.remoteFileChanges.collectLatest { path ->
                    if (path == src.relativePath) reloadFromDisk()
                }
            }
        }
    }

    private fun load() {
        val src = source ?: run {
            _state.value = NarrowUiState(loading = false, error = "No data source"); return
        }
        viewModelScope.launch {
            try {
                val text = src.content()
                val doc = withContext(Dispatchers.Default) {
                    OrgParser.parse(text).also { applyDefaultVisibility(it); expandAll(it) }
                }
                val section = doc.sectionForTarget(target)
                _state.value = NarrowUiState(
                    loading = false,
                    title = section?.headline?.toPlainText() ?: target,
                    doc = doc,
                    section = section,
                )
                if (section == null) _state.value = _state.value.copy(error = "Section not found: $target")
            } catch (e: Exception) {
                _state.value = NarrowUiState(loading = false, error = e.message ?: e.toString())
            }
        }
    }

    /** Re-parse the parent file and, if the narrowed subtree's markup changed,
     *  swap in the new section so view mode updates in place. Sibling-only
     *  edits leave the current AST (and its fold state) alone. */
    private suspend fun reloadFromDisk() {
        val src = source ?: return
        try {
            val text = src.content()
            val previous = _state.value.doc
            val doc = withContext(Dispatchers.Default) {
                OrgParser.parse(text).also { applyDefaultVisibility(it); expandAll(it) }
                    .also { fresh -> if (previous != null) carryFoldState(previous, fresh) }
            }
            val section = doc.sectionForTarget(target)
            if (!shouldRefreshNarrowSection(_state.value.section, section)) return
            // Subtree changed: we replaced the in-memory doc with the re-parsed
            // file (siblings included). Advance knownDisk so the next serialize
            // is not a 3-way merge against the original load. Sibling-only
            // skips return above and keep the stale base on purpose.
            if (src is com.connor.notes.sync.FileDataSource) src.adoptDisk(text)
            slot = null
            _state.value = _state.value.copy(
                doc = doc,
                section = section,
                title = section?.headline?.toPlainText() ?: target,
                error = null,
                revision = _state.value.revision + 1,
            )
            Telemetry.event(
                "note_remote_reload",
                mapOf("path" to sourceArg, "target" to target, "narrow" to true),
            )
        } catch (_: Exception) {
            // Keep the current subtree; a later change will retry.
        }
    }

    /** The text to seed the editor with: just this section's serialization. */
    fun sectionMarkup(): String? =
        state.value.section?.let { OrgSerializer.serializeSection(it) }

    /** Splice the edited buffer back into the parent doc and persist, debounced
     *  (immediate on editor close). No onResult callback — callers never toast
     *  from here: this runs on appScope (Dispatchers.IO), and Toast off the
     *  main thread crashes the app (see $home_repo/apps/android/learnings/narrow-save-toast-crash.md).
     *
     *  The buffer REPLACES its slot's span wholesale (extra top-level
     *  headlines become siblings, a deleted headline degrades the section to
     *  slot text, a blank buffer deletes it) — nothing typed is ever refused,
     *  so the editor is never the only copy of the text.
     *
     *  Runs on the durable app scope (not viewModelScope) so a save can't be
     *  dropped if this ViewModel is cleared mid-splice — same fix as the
     *  document editor's [com.connor.notes.ui.DocumentViewModel.applyEditText]
     *  ($home_repo/apps/android/learnings/editor-save-dropped-on-viewmodel-clear.md). */
    fun autosaveSectionEdit(editedMarkup: String, immediate: Boolean = false) {
        autosaveJob?.cancel()
        autosaveJob = app.appScope.launch {
            if (!immediate) delay(NARROW_AUTOSAVE_DEBOUNCE_MS)
            try {
                val doc = state.value.doc ?: return@launch
                val src = source as? WritableDataSource ?: return@launch
                if (slot == null) {
                    val anchor = state.value.section ?: return@launch
                    val path = doc.pathTo(anchor) ?: return@launch
                    slot = NarrowSlot(path.dropLast(1), path.last(), anchor.headline?.level ?: 1)
                }
                val spliced = withContext(Dispatchers.Default) {
                    spliceSectionEdit(doc, slot!!, editedMarkup)
                }
                if (spliced == null) {
                    // Stale slot (the file was restructured elsewhere). Never
                    // drop the buffer silently — keep it in the editor, say so.
                    Telemetry.event("note_narrow_save_stale_slot", mapOf("target" to target))
                    _state.value = _state.value.copy(
                        error = "Not saved: this section moved in the file. Copy the text out, close, and re-narrow.",
                    )
                    return@launch
                }
                withContext(Dispatchers.IO) { src.write(OrgSerializer.serialize(spliced.doc)) }
                _state.value = _state.value.copy(
                    section = spliced.section,
                    doc = spliced.doc,
                    error = when {
                        spliced.section != null -> null
                        editedMarkup.isBlank() -> "Section deleted."
                        else -> "Saved without a headline — the text now belongs to the section above."
                    },
                )
                if (immediate) {
                    Telemetry.event("note_narrow_save", mapOf("target" to target))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Debounce superseded or scope shutdown — not an error.
                throw e
            } catch (e: Exception) {
                Telemetry.event("note_narrow_save_error", mapOf("error" to (e.message ?: e.toString())))
                _state.value = _state.value.copy(
                    error = "Save failed: ${e.message ?: e}. Text is still in the editor — retry or copy it out.",
                )
            }
        }
    }

    // --- Visibility (transient, not persisted) ---------------------------

    /** The narrowed subtree's fold state, for the section editor. */
    fun subtreeEditorFoldState(): com.connor.notes.org.EditorFoldState =
        state.value.section?.subtreeEditorFoldState()
            ?: com.connor.notes.org.EditorFoldState.NONE

    /** Apply the section editor's fold state back onto the narrowed
     *  subtree (the root itself always stays expanded). */
    fun applyEditorFoldState(fold: com.connor.notes.org.EditorFoldState) {
        val section = _state.value.section ?: return
        section.applySubtreeEditorFoldState(fold)
        bump()
    }

    /** Fold/unfold a sub-section inside the narrowed view. */
    fun toggleSection(section: OrgSection) {
        val doc = _state.value.doc ?: return
        doc.cycleVisibilityOf(section)
        bump()
    }

    // --- Structural edits (persisted) ------------------------------------

    /** Toggle a list-item checkbox and recalc the parent cookie. */
    fun toggleCheckbox(item: OrgListItem) {
        val doc = _state.value.doc ?: return
        val next = when (item.checkbox) {
            null, CheckboxState.off, CheckboxState.started -> CheckboxState.done
            CheckboxState.done -> CheckboxState.off
        }
        val replacement = OrgListItem(item.bullet, item.counter, next, item.content, item.body, item.tag)
        val afterToggle = doc.replaceNode(item, replacement) as OrgDocument
        commitEdit(recalculateListStats(afterToggle, replacement))
    }

    /** Cycle a section's TODO keyword forward. */
    fun cycleTodo(section: OrgSection) {
        val doc = _state.value.doc ?: return
        val h = section.headline ?: return
        val newHeadline = h.withCycledTodo(doc.todoSettings)
        val newSection = OrgSection(newHeadline, section.body)
        val after = doc.replaceNode(section, newSection) as OrgDocument
        commitEdit(recalculateHeadlineStats(after, newHeadline))
    }

    /** Clock in/out on [section] inside the narrow view. */
    fun clockToggle(section: OrgSection) {
        val doc = _state.value.doc ?: return
        val h = section.headline ?: return
        val now = java.time.LocalDateTime.now()
        val newH = if (com.connor.notes.org.OrgClock.headlineHasOpenClock(h)) {
            com.connor.notes.org.OrgClock.clockOutHeadline(h, now) ?: return
        } else {
            if (app.clockActive.value != null) return
            com.connor.notes.org.OrgClock.clockInHeadline(h, now) ?: return
        }
        commitEdit(doc.replaceNode(section, OrgSection(newH, section.body)) as OrgDocument)
        app.refreshClock()
    }

    /** Clock in/out on the narrowed root heading itself. */
    fun clockToggleRoot() { _state.value.section?.let { clockToggle(it) } }

    /** Apply the Schedule/deadline overlay's picks to [section] (any heading
     *  shown inside the narrow view, including the narrowed root — unlike
     *  refile, a planning-line rewrite needs no nav handoff). Same write
     *  rules as the document view's [DocumentViewModel.applySchedule]; the
     *  raw refusal text goes back to the overlay. */
    fun applySchedule(
        section: OrgSection,
        scheduled: com.connor.notes.org.PlanningEdit.Pick?,
        deadline: com.connor.notes.org.PlanningEdit.Pick?,
    ): String? {
        val doc = _state.value.doc ?: return "No document loaded"
        if (source !is WritableDataSource) return "Note is not writable (source: ${source?.let { it.javaClass.simpleName } ?: "none"})"
        val next = com.connor.notes.org.PlanningEdit.applyToSection(section, scheduled, deadline)
            ?: return "Nothing to set: no date picked"
        commitEdit(doc.replaceNode(section, next) as OrgDocument)
        return null
    }

    /** Refile a heading shown inside the narrowed view (a descendant) under
     *  [destination] — null = Top level. The view STAYS narrowed: the
     *  subtree is re-resolved from the rewritten doc. Goes through
     *  [commitEdit] (write + push). Returns the moved section's instance in
     *  the new tree for scroll-to, or null when invalid / read-only. */
    fun refileInsideNarrow(moving: OrgSection, destination: OrgSection?): OrgSection? {
        val doc = _state.value.doc ?: return null
        if (source !is WritableDataSource) return null
        doc.unfoldForRefile(destination)
        val result = doc.refileSection(moving, destination) ?: return null
        commitEdit(result.doc)
        return result.moved
    }

    /** Refile the narrowed heading itself. Performs the move against the
     *  parent doc and hands the whole serialized file back to the document
     *  view through the same savedStateHandle channel the editor uses — the
     *  document VM's commitEdit owns undo/redo, the save and the scroll
     *  (this VM has no undo stack, and its own write would leave the doc
     *  VM's in-memory AST stale). Returns (markup, 0-based line of the moved
     *  heading in that markup) for the scroll, or null when invalid /
     *  read-only. Does NOT touch narrow state — the caller widens back. */
    fun refileNarrowedHeading(moving: OrgSection, destination: OrgSection?): Pair<String, Int>? {
        if (source !is WritableDataSource) return null
        val doc = _state.value.doc ?: return null
        val result = doc.refileSection(moving, destination) ?: return null
        val markup = OrgSerializer.serialize(result.doc)
        val line = (headlineLineMap(markup, result.doc)[result.moved] ?: 1) - 1
        return markup to line
    }

    /** Splice an edited doc back into the parent note, persist, and re-resolve
     *  the narrowed section so the view stays pointed at the right subtree. */
    private fun commitEdit(newDoc: OrgDocument) {
        val newSection = newDoc.sectionForTarget(target) ?: return
        val src = source as? WritableDataSource
        viewModelScope.launch {
            if (src != null) {
                withContext(Dispatchers.IO) { runCatching { src.write(OrgSerializer.serialize(newDoc)) } }
            }
            _state.value = _state.value.copy(
                doc = newDoc, section = newSection, revision = _state.value.revision + 1,
            )
        }
    }

    private fun bump() {
        _state.value = _state.value.copy(revision = _state.value.revision + 1)
    }

    companion object {
        fun factory(app: NotesApp, type: String, arg: String, target: String): ViewModelProvider.Factory =
            com.connor.notes.ui.viewModelFactory { NarrowViewModel(app, type, arg, target) }
    }
}
