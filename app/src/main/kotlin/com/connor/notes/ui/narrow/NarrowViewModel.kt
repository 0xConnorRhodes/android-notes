package com.connor.notes.ui.narrow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.connor.notes.NotesApp
import com.connor.notes.data.WritableDataSource
import com.connor.notes.org.CheckboxState
import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgListItem
import com.connor.notes.org.OrgParser
import com.connor.notes.org.OrgSection
import com.connor.notes.org.OrgSerializer
import com.connor.notes.org.applyDefaultVisibility
import com.connor.notes.org.cycleVisibilityOf
import com.connor.notes.org.expandAll
import com.connor.notes.org.recalculateHeadlineStats
import com.connor.notes.org.recalculateListStats
import com.connor.notes.org.replaceNode
import com.connor.notes.org.sectionForTarget
import com.connor.notes.org.shouldRefreshNarrowSection
import com.connor.notes.org.toPlainText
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
            val doc = withContext(Dispatchers.Default) {
                OrgParser.parse(text).also { applyDefaultVisibility(it); expandAll(it) }
            }
            val section = doc.sectionForTarget(target)
            if (!shouldRefreshNarrowSection(_state.value.section, section)) return
            // Subtree changed: we replaced the in-memory doc with the re-parsed
            // file (siblings included). Advance knownDisk so the next serialize
            // is not a 3-way merge against the original load. Sibling-only
            // skips return above and keep the stale base on purpose.
            if (src is com.connor.notes.sync.FileDataSource) src.adoptDisk(text)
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

    /** Splice an edited section back into the parent doc and persist, debounced
     *  (immediate on editor close). No onResult callback — callers never toast
     *  from here: this runs on appScope (Dispatchers.IO), and Toast off the
     *  main thread crashes the app (see $home_repo/apps/android/learnings/narrow-save-toast-crash.md).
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
                val original = state.value.section ?: return@launch
                val doc = state.value.doc ?: return@launch
                val src = source as? WritableDataSource ?: return@launch
                val spliced = withContext(Dispatchers.Default) {
                    spliceSectionEdit(doc, original, editedMarkup)
                }
                if (spliced == null) {
                    // Blank buffer or a hand-crafted multi-top-level edit — refuse
                    // rather than splice a wrong section over the subtree. Never
                    // silent: an unseen refusal loses the buffer when the editor
                    // closes (2026-09-12 penance notes lost this way; see
                    // $home_repo/apps/android/learnings/silent-narrow-refusal-data-loss.md).
                    Telemetry.event(
                        "note_narrow_save_refused",
                        mapOf("target" to target, "immediate" to immediate),
                    )
                    _state.value = _state.value.copy(
                        error = "NOT SAVED — keep exactly one section and keep its " +
                            "headline line (extra top-level * lines block saving). " +
                            "Fix the text and it will save; copy it out before closing.",
                    )
                    return@launch
                }
                withContext(Dispatchers.IO) { src.write(OrgSerializer.serialize(spliced.doc)) }
                _state.value = _state.value.copy(section = spliced.section, doc = spliced.doc, error = null)
                if (immediate) {
                    Telemetry.event("note_narrow_save", mapOf("target" to target))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Debounce superseded or scope shutdown — not an error.
                throw e
            } catch (e: Exception) {
                Telemetry.event("note_narrow_save_error", mapOf("error" to (e.message ?: e.toString())))
            }
        }
    }

    // --- Visibility (transient, not persisted) ---------------------------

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

/** A successful splice: the rewritten parent doc plus the spliced-in node
 *  (already re-leveled), so callers can keep pointing at the section without
 *  re-resolving a possibly-renamed target. */
internal data class SplicedSection(val doc: OrgDocument, val section: OrgSection)

/** Pure splice of an edited section back into its parent doc — the heart of
 *  the narrow editor's autosave. Null when the edit must be refused: a
 *  blank/section-less buffer, or a hand-crafted edit with more than one
 *  top-level section (splicing only the first would silently drop the rest
 *  of the buffer, or worse, replace the whole subtree with it). */
internal fun spliceSectionEdit(doc: OrgDocument, original: OrgSection, editedMarkup: String): SplicedSection? {
    val editedDoc = OrgParser.parse(editedMarkup)
    // A root section with a null headline is the prologue before the first
    // `* ` line — i.e. the edit deleted the headline. Refuse: splicing a
    // headline-less node back would dissolve the subtree into its parent.
    if (editedDoc.sections.size != 1) return null
    val editedSection = editedDoc.sections.first()
    if (editedSection.headline == null) return null
    // Re-level the edited section to match the original's depth so the splice
    // doesn't change the tree structure.
    val relabeled = relabelSection(editedSection, original.headline?.level ?: 1)
    val newDoc = doc.replaceNode(original, relabeled) as OrgDocument
    return SplicedSection(newDoc, relabeled)
}

private fun relabelSection(section: OrgSection, level: Int): OrgSection {
    val h = section.headline ?: return section
    val newH = h.copy(level = level)
    return OrgSection(newH, section.body)
}
