package com.connor.notes.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.connor.notes.NotesApp
import com.connor.notes.data.AssetDataSource
import com.connor.notes.data.DataSource
import com.connor.notes.data.NativeDataSource
import com.connor.notes.data.WritableDataSource
import com.connor.notes.data.WebDataSource
import com.connor.notes.org.CheckboxState
import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgListItem
import com.connor.notes.org.OrgParser
import com.connor.notes.org.OrgSection
import com.connor.notes.org.allSections
import com.connor.notes.org.OrgSerializer
import com.connor.notes.org.OrgTimestamp
import com.connor.notes.org.Visibility
import com.connor.notes.org.applyDefaultVisibility
import com.connor.notes.org.EditorFoldState
import com.connor.notes.org.applyEditorFoldState
import com.connor.notes.org.carryFoldState
import com.connor.notes.org.editorFoldState
import com.connor.notes.org.expandAll
import com.connor.notes.org.analyze
import com.connor.notes.org.bibliographies
import com.connor.notes.org.cycleVisibilityGlobal
import com.connor.notes.org.cycleVisibilityOf
import com.connor.notes.org.recalculateHeadlineStats
import com.connor.notes.org.recalculateListStats
import com.connor.notes.org.replaceNode
import com.connor.notes.org.refileSection
import com.connor.notes.org.resolveTransclusions
import com.connor.notes.org.unfoldForRefile
import com.connor.notes.org.withCycledTodo
import com.connor.notes.org.BibTeX
import com.connor.notes.sync.CouchSync
import com.connor.notes.sync.FileDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class DocumentUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val title: String = "",
    val doc: OrgDocument? = null,
    val savedMessage: String? = null,
    val searchQuery: SearchQuery? = null,
    val searchMode: Boolean = false,
    val filter: FilterData = FilterData(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** Monotonic counter bumped on in-place visibility mutations so the
     *  StateFlow actually emits (visibility is mutated on the same OrgDocument
     *  instance, so a plain `copy()` is structurally `==` to the previous
     *  value and StateFlow would silently drop it — which is why folding and
     *  the global visibility cycle used to do nothing). */
    val revision: Int = 0,
    /** 0-based source line view mode should scroll to after the editor
     *  closes. Cleared once the list has moved. */
    val pendingScrollLine: Int? = null,
    /** The raw source text [doc] was parsed from, kept in step with every
     *  edit so view mode can map a double tap to a source caret offset. */
    val sourceText: String = "",
)

/** The state after a sync replaced the open note's text. Everything that is
 *  navigation rather than content carries over unchanged: the title, search
 *  and filter, the pending scroll line. The view model, its StateFlow and the
 *  list's scroll position are untouched by construction (same objects), so
 *  the note stays open where the user left it. Undo history belongs to the
 *  text that was replaced and is dropped; a "not on this device" error is
 *  cleared, because the note is evidently back. */
internal fun DocumentUiState.reloadedWith(doc: OrgDocument, text: String): DocumentUiState = copy(
    doc = doc,
    sourceText = text,
    canUndo = false,
    canRedo = false,
    error = null,
    revision = revision + 1,
)

/** Resolves a [sourceType]/[sourceArg] pair into a concrete [DataSource].
 *
 *  Couch sources are disk-first: [NotesApp.notesDir] is created synchronously
 *  in [NotesApp.onCreate], but [NotesApp.sync] is assigned later on a
 *  background coroutine. Gating on the engine returned null here and the
 *  Daily Note launcher shortcut showed "No data source" on every cold start. */
fun resolveSource(context: Context, app: NotesApp, type: String, arg: String): DataSource? {
    return when (type) {
        "asset" -> AssetDataSource(context, arg)
        "web" -> WebDataSource(arg)
        "native" -> NativeDataSource(context, arg, arg.substringAfterLast('/'))
        "couch" -> FileDataSource.at(arg, app.notesDir, app.sync)
        else -> null
    }
}

/** Attach [NotesApp.sync] to a disk-only [FileDataSource] once the engine is
 *  up, then run [onReady]. Used so cold-start document/narrow views still
 *  subscribe to remote auto-reload and so editor writes push. */
fun FileDataSource.bindEngine(
    app: NotesApp,
    scope: CoroutineScope,
    onReady: suspend (CouchSync) -> Unit = {},
) {
    scope.launch {
        // Follow engine swaps: when sync settings change in-process the
        // controller replaces the engine, and this source must push and
        // subscribe through the new one, not the stopped old one.
        app.syncEngine.collectLatest { engine ->
            sync = engine
            if (engine != null) onReady(engine)
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DocumentViewModel(
    private val app: NotesApp,
    val sourceType: String,
    val sourceArg: String,
) : ViewModel() {

    private val _state = MutableStateFlow(DocumentUiState())
    val state: StateFlow<DocumentUiState> = _state.asStateFlow()

    val source: DataSource? = resolveSource(app, app, sourceType, sourceArg)

    private val undoStack = mutableListOf<OrgDocument>()
    private val redoStack = mutableListOf<OrgDocument>()
    private var saveJob: Job? = null
    /** Serializes file writes so a superseded toggle cannot finish last and
     *  put the pre-tap bytes back on disk. */
    private val saveMutex = Mutex()
    /** Bumped on every [scheduleSave]. An in-flight write whose generation
     *  no longer matches bails out instead of clobbering a newer toggle. */
    @Volatile private var saveGeneration = 0
    /** True while [saveJob] is sitting in the coalesce delay, not writing.
     *  [awaitPersisted] must not freeze the Edit button for that window. */
    @Volatile private var saveWaitingToCoalesce = false

    init {
        viewModelScope.launch {
            load()
            val src = source as? FileDataSource ?: return@launch
            val engine = src.sync ?: run { app.syncReady.first { it }; app.sync } ?: return@launch
            src.sync = engine
            // Subscribe FIRST, then look at the file once more. On a cold start
            // the note was read from the on-disk cache before this collector
            // existed, and the flow keeps no replay: a pull landing between
            // that read and this subscription would never be delivered, and
            // the view would keep the stale bytes until some later change to
            // the same path. The first emission re-reads only if the file
            // differs from what is on screen.
            //
            // The path filter sits before collectLatest on purpose: inside
            // it, a change to any OTHER note cancelled the re-read this one
            // was waiting for, so a pull that touched several notes left an
            // open note stale unless its own change happened to land last.
            engine.remoteFileChanges
                .onSubscription { emit(src.relativePath) }
                .filter { it == src.relativePath }
                .collectLatest { refreshFromRemote() }
        }
    }

    private suspend fun load() {
        val src = source ?: run {
            _state.value = DocumentUiState(loading = false, error = "No data source")
            return
        }
        run {
            try {
                val text = src.content()
                val doc = withContext(Dispatchers.Default) {
                    OrgParser.parse(text).also { applyDefaultVisibility(it); expandAll(it) }
                }
                // Resolve #+INCLUDE transclusions (file links spliced inline).
                val resolved = runCatching {
                    withContext(Dispatchers.IO) { doc.resolveTransclusions(src) }
                }.getOrDefault(doc)
                // Pre-flight the analysis the renderer depends on. If the engine
                // throws on this note, surface a readable error (with telemetry)
                // instead of letting it crash during Compose rendering.
                runCatching { analyze(resolved) }.onFailure { e ->
                    com.connor.notes.telemetry.Telemetry.event(
                        "note_render_error",
                        mapOf(
                            "path" to sourceArg, "phase" to "analyze",
                            "error" to (e.message ?: e.toString()),
                            "stack" to e.stackTraceToString(),
                        ),
                    )
                    _state.value = DocumentUiState(
                        loading = false,
                        title = doc.title ?: src.name,
                        error = "Could not render this note: ${e.message ?: e.javaClass.simpleName}.",
                    )
                    return
                }
                _state.value = DocumentUiState(
                    loading = false,
                    title = doc.title ?: src.name,
                    doc = resolved,
                    sourceText = text,
                )
                com.connor.notes.telemetry.Telemetry.event(
                    "note_open", mapOf("path" to sourceArg, "bytes" to text.length, "type" to sourceType)
                )
            } catch (e: Exception) {
                com.connor.notes.telemetry.Telemetry.event(
                    "note_open_error",
                    mapOf("path" to sourceArg, "error" to (e.message ?: e.toString())),
                )
                _state.value = DocumentUiState(loading = false, error = e.message ?: e.toString())
            }
        }
    }

    /** The file changed under the open note: a sync pull, a remote delete, or
     *  a push that merged in the server's version. Waits out any local save so
     *  the re-read sees the merged file, then re-reads. A local edit that
     *  starts while the re-read is parsing wins: re-read again rather than
     *  swap in a tree that lacks it. */
    private suspend fun refreshFromRemote() {
        repeat(3) {
            awaitSaves()
            val generation = saveGeneration
            reloadFromDisk()
            if (generation == saveGeneration) return
        }
    }

    /** Join the newest save, including one still inside its coalesce delay
     *  (the job covers both the delay and the write). Joining a superseded
     *  save returns early, so follow its replacement. */
    private suspend fun awaitSaves() {
        while (true) {
            val job = saveJob ?: return
            job.join()
            if (saveJob === job) return
        }
    }

    /** Re-parse the on-disk file and replace the rendered document. View mode
     *  calls this automatically on a remote change (no reload banner). The
     *  same ViewModel, state and list stay on screen: only [DocumentUiState.doc]
     *  and its source text are swapped. */
    private suspend fun reloadFromDisk() {
        val src = source ?: return
        // A local edit that starts after this read (a checkbox tapped while
        // the new text is parsing) must not be swapped out for a tree that
        // lacks it; the caller re-reads when it sees the generation move.
        val generation = saveGeneration
        try {
            if (src is FileDataSource && !src.file.exists()) {
                // A remote delete, or a rename on another device, removed the
                // note under the open view (or it has not synced yet).
                // Rendering the missing file reads as a blanked note.
                if (generation != saveGeneration) return
                undoStack.clear()
                redoStack.clear()
                _state.value = _state.value.copy(
                    error = NOTE_NOT_ON_DEVICE,
                    canUndo = false,
                    canRedo = false,
                    revision = _state.value.revision + 1,
                )
                return
            }
            val text = src.content()
            // Unchanged on disk: nothing to swap. This is the common case for
            // the check made right after subscribing (most opens), so a note
            // is not re-parsed and its rows are not rebuilt every time it is
            // opened. A screen showing an error is refreshed even by equal
            // text: the note may have come back exactly as it was.
            val shown = _state.value
            if (shown.error == null && shown.doc != null && text == shown.sourceText) return
            val previous = shown.doc
            val doc = withContext(Dispatchers.Default) {
                OrgParser.parse(text).also { applyDefaultVisibility(it); expandAll(it) }
                    .also { fresh -> if (previous != null) carryFoldState(previous, fresh) }
            }
            val resolved = runCatching {
                withContext(Dispatchers.IO) { doc.resolveTransclusions(src) }
            }.getOrDefault(doc)
            if (generation != saveGeneration) return
            // The AST now matches disk. Advance the merge base so a later
            // serialize (checkbox / TODO swipe) is a plain write, not a 3-way
            // merge against the last *write* from an hour ago.
            if (src is FileDataSource) src.adoptDisk(text)
            undoStack.clear()
            redoStack.clear()
            _state.value = _state.value.reloadedWith(resolved, text)
            com.connor.notes.telemetry.Telemetry.event(
                "note_remote_reload",
                mapOf("path" to sourceArg, "bytes" to text.length),
            )
        } catch (_: Exception) {
            // Keep showing the current buffer; a later change will retry.
        }
    }

    // --- Visibility (view toggle, NOT an undoable edit) ------------------

    /** Toolbar action: cycle the whole document's visibility, mirroring
     *  the upstream Flutter package's `OrgController.cycleVisibility()`. Long-press the toolbar
     *  button to jump straight to fully expanded (subtree). */
    fun cycleVisibility(toSubtree: Boolean = false) {
        val doc = _state.value.doc ?: return
        doc.cycleVisibilityGlobal(if (toSubtree) Visibility.subtree else null)
        bump()
    }

    /** Headline tap: content-aware fold/unfold of this section's subtree. */
    fun toggleSection(section: OrgSection) {
        val doc = _state.value.doc ?: return
        doc.cycleVisibilityOf(section)
        bump()
    }

    // --- Search / filter -------------------------------------------------

    fun setSearchMode(enabled: Boolean) { _state.value = _state.value.copy(searchMode = enabled) }
    fun setQuery(q: SearchQuery?) {
        _state.value = _state.value.copy(searchQuery = q, searchMode = q != null && !q.isEmpty)
    }
    fun setFilter(f: FilterData) { _state.value = _state.value.copy(filter = f) }

    // --- Structural edits (undoable + save-back) -------------------------

    /** Toggle a list-item checkbox, recalc the parent headline cookie, persist. */
    fun toggleCheckbox(item: OrgListItem) {
        val doc = _state.value.doc ?: return
        val next = when (item.checkbox) {
            null, CheckboxState.off, CheckboxState.started -> CheckboxState.done
            CheckboxState.done -> CheckboxState.off
        }
        val replacement = OrgListItem(item.bullet, item.counter, next, item.content, item.body, item.tag)
        val afterToggle = doc.replaceNode(item, replacement) as OrgDocument
        val recalc = recalculateListStats(afterToggle, replacement)
        // A checkbox tap is one discrete action. The editor (and any other
        // disk read) must see it immediately — the 3s coalesce window used
        // to leave the pre-tap file on disk, so Edit opened the old box and
        // its close-flush wrote that stale text back over the toggle.
        // No "Saved" toast: the box itself is the confirmation, and a snackbar
        // over the note was noise once the write stopped being delayed.
        commitEdit(recalc, immediate = true, announce = false)
    }

    /** Cycle a section's TODO keyword forward, recalc headline cookie, persist. */
    fun cycleTodo(section: OrgSection) {
        val doc = _state.value.doc ?: return
        val h = section.headline ?: return
        val newHeadline = h.withCycledTodo(doc.todoSettings)
        val newSection = OrgSection(newHeadline, section.body)
        val after = doc.replaceNode(section, newSection) as OrgDocument
        val recalc = recalculateHeadlineStats(after, newHeadline)
        commitEdit(recalc)
    }

    /** Clock in/out on [section] (heading menu). One clock runs globally:
     *  clock-in is refused here only in the sense that the menu item is
     *  disabled when another heading is clocked; a stale tap no-ops. */
    fun clockToggle(section: OrgSection) {
        val doc = _state.value.doc ?: return
        val h = section.headline ?: return
        val now = java.time.LocalDateTime.now()
        val newH = if (com.connor.notes.org.OrgClock.headlineHasOpenClock(h)) {
            com.connor.notes.org.OrgClock.clockOutHeadline(h, now) ?: return
        } else {
            val active = app.clockActive.value
            if (active != null && active.path == sourceArg) {
                // A clock is running in this same note on another heading.
                return
            }
            if (active != null) return
            com.connor.notes.org.OrgClock.clockInHeadline(h, now) ?: return
        }
        val after = doc.replaceNode(section, OrgSection(newH, section.body)) as OrgDocument
        commitEdit(after, immediate = true, announce = false)
        app.refreshClock()
    }

    /** Clock out of whatever heading in this note is clocked (top bar). */
    fun clockOutActive() {
        val doc = _state.value.doc ?: return
        val target = doc.allSections().firstOrNull { com.connor.notes.org.OrgClock.headlineHasOpenClock(it.headline) } ?: return
        clockToggle(target)
    }

    /** Replace a timestamp (inline editing via date/time pickers), persist. */
    fun updateTimestamp(old: OrgTimestamp, newRaw: String) {
        val doc = _state.value.doc ?: return
        val parsed = com.connor.notes.org.OrgInline.parseTimestamp(newRaw) ?: return
        commitEdit(doc.replaceNode(old, parsed) as OrgDocument)
    }

    /** Apply the Schedule/deadline overlay's picks to [section]: rewrite the
     *  heading's planning line (SCHEDULED/DEADLINE set or replaced; CLOSED and
     *  the rest of the line untouched; repeater/warning carried), add TODO to
     *  a bare heading, persist. Returns null on success or the raw refusal
     *  text for the overlay to show (Connor's standing preference: system
     *  errors surface verbatim in the UI, never swallowed). */
    fun applySchedule(
        section: OrgSection,
        scheduled: com.connor.notes.org.PlanningEdit.Pick?,
        deadline: com.connor.notes.org.PlanningEdit.Pick?,
    ): String? {
        val doc = _state.value.doc ?: return "No document loaded"
        if (source !is WritableDataSource) return "Note is not writable (source: ${source?.let { it.javaClass.simpleName } ?: "none"})"
        val next = com.connor.notes.org.PlanningEdit.applyToSection(section, scheduled, deadline)
            ?: return "Nothing to set: no date picked"
        commitEdit(doc.replaceNode(section, next) as OrgDocument, immediate = true, announce = false)
        return null
    }

    /** Resolve citation keys against #+BIBLIOGRAPHY files; returns entries. */
    suspend fun resolveCitations(keys: List<String>): List<BibTeX.Entry> {
        val doc = _state.value.doc ?: return emptyList()
        val src = source ?: return emptyList()
        val bibPaths = doc.bibliographies()
        if (bibPaths.isEmpty()) return emptyList()
        val remaining = keys.map { it.lowercase() }.toMutableSet()
        val out = mutableListOf<BibTeX.Entry>()
        for (bibPath in bibPaths.asReversed()) {
            if (remaining.isEmpty()) break
            val bytes = withContext(Dispatchers.IO) {
                runCatching { src.resolveRelative(bibPath).content() }.getOrNull()
            } ?: continue
            val entries = BibTeX.parse(bytes)
            for (e in entries) {
                if (e.key.lowercase() in remaining) {
                    out += e
                    remaining.remove(e.key.lowercase())
                }
            }
        }
        return out
    }

    /** Replace a section (used by narrow edit-back). */
    fun replaceSection(original: OrgSection, replacement: OrgSection) {
        val doc = _state.value.doc ?: return
        commitEdit(doc.replaceNode(original, replacement) as OrgDocument)
    }

    /** Refile [moving] under [destination] (null = Top level, lands last) —
     *  the swipe-left heading menu → target picker flow. The whole subtree
     *  moves with levels adjusted; goes through [commitEdit] so undo/redo,
     *  the whole-document serialization, the debounced save, merge-on-write
     *  and the CouchDB push all apply. Read-only sources no-op (the same
     *  guard pattern as [scheduleSave]). Returns the moved section's
     *  instance in the new tree so the view can scroll to its new location,
     *  or null when the move is invalid. */
    fun refileHeading(moving: OrgSection, destination: OrgSection?): OrgSection? {
        if (source !is WritableDataSource) return null
        val doc = _state.value.doc ?: return null
        // Folded destination (or an ancestor of it) would hide the moved
        // heading from the scroll-to; open one level first.
        doc.unfoldForRefile(destination)
        val result = doc.refileSection(moving, destination) ?: return null
        commitEdit(result.doc)
        return result.moved
    }

    /** The open document's fold state, for handing to the editor so a
     *  heading folded in view mode starts folded in edit mode. */
    fun editorFoldState(): EditorFoldState =
        _state.value.doc?.editorFoldState() ?: EditorFoldState.NONE

    fun applyEditText(newText: String, scrollLine: Int = -1, foldState: EditorFoldState? = null) {
        // Update the rendered doc on the VM scope (UI only)…
        viewModelScope.launch {
            val previous = _state.value.doc
            val newDoc = withContext(Dispatchers.Default) {
                OrgParser.parse(newText).also { applyDefaultVisibility(it); expandAll(it) }
                    .also { fresh ->
                        // An editor return carries the editor's own fold
                        // state (it is the newer word); other re-parses
                        // keep carrying the open document's state.
                        if (foldState != null) fresh.applyEditorFoldState(foldState)
                        else if (previous != null) carryFoldState(previous, fresh)
                    }
            }
            // Same emission as the new doc, so the list scrolls against the
            // re-parsed tree (fresh source lines) rather than the one the
            // editor just replaced.
            commitEdit(newDoc, serialize = false, scrollLine = scrollLine, sourceTextOverride = newText)
        }
        // …but persist on the durable app scope, outside viewModelScope. The
        // editor's Save is a discrete, user-initiated action — it must reach
        // disk + the sync push queue at the moment of the tap, not on the 3s
        // autosave debounce, and it must survive this ViewModel being cleared
        // (which cancels viewModelScope and used to silently drop the pending
        // write — the root cause of "I saved but my edits disappeared").
        scheduleSave(newText, debounce = false)
    }

    private fun commitEdit(
        newDoc: OrgDocument,
        serialize: Boolean = true,
        scrollLine: Int = -1,
        immediate: Boolean = false,
        announce: Boolean = true,
        sourceTextOverride: String? = null,
    ) {
        val old = _state.value.doc
        if (old != null) {
            undoStack.add(old)
            if (undoStack.size > 50) undoStack.removeAt(0)
            redoStack.clear()
        }
        val serialized = if (serialize) OrgSerializer.serialize(newDoc) else null
        _state.value = _state.value.copy(
            doc = newDoc,
            sourceText = sourceTextOverride ?: serialized ?: _state.value.sourceText,
            canUndo = undoStack.isNotEmpty(),
            canRedo = false,
            // An edit produced a document, so whatever kept it off screen
            // (a remote delete that was since written over) no longer applies.
            error = null,
            pendingScrollLine = if (scrollLine >= 0) scrollLine else _state.value.pendingScrollLine,
        )
        if (serialized != null) {
            scheduleSave(
                serialized,
                debounce = !immediate,
                announce = announce,
            )
        }
    }

    /** Block until the newest immediate save (a checkbox toggle) is on disk.
     *  The editor route loads the note by re-reading the file, so opening it
     *  in the same moment as a toggle must not observe the pre-tap bytes.
     *  A save still inside the coalesce delay is not waited out — that would
     *  freeze Edit for the whole window. */
    suspend fun awaitPersisted() {
        while (true) {
            if (saveWaitingToCoalesce) return
            val job = saveJob ?: return
            if (!job.isActive) return
            job.join()
            if (saveJob === job || saveJob?.isActive != true) return
        }
    }

    fun consumePendingScroll() {
        if (_state.value.pendingScrollLine != null) {
            _state.value = _state.value.copy(pendingScrollLine = null)
        }
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val current = _state.value.doc ?: return
        redoStack.add(current)
        val prev = undoStack.removeAt(undoStack.lastIndex)
        val serializedPrev = OrgSerializer.serialize(prev)
        _state.value = _state.value.copy(
            doc = prev, sourceText = serializedPrev,
            canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty(),
        )
        scheduleSave(serializedPrev)
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val current = _state.value.doc ?: return
        undoStack.add(current)
        val next = redoStack.removeAt(redoStack.lastIndex)
        val serializedNext = OrgSerializer.serialize(next)
        _state.value = _state.value.copy(
            doc = next, sourceText = serializedNext,
            canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty(),
        )
        scheduleSave(serializedNext)
    }

    private fun scheduleSave(markup: String, debounce: Boolean = true, announce: Boolean = true) {
        val src = source as? WritableDataSource ?: return
        val generation = ++saveGeneration
        saveWaitingToCoalesce = debounce
        saveJob?.cancel()
        // Run on the app-lifetime scope, NOT viewModelScope: a cleared
        // ViewModel cancels viewModelScope, which used to silently drop a
        // pending debounced save. The app scope keeps the write alive until it
        // completes; src.write → CouchSync.pushLocal then enqueues the actual
        // PUT on the sync engine's own durable scope.
        saveJob = app.appScope.launch {
            try {
                // Blank-over-content guard, mirroring EditorScreen.persist. The
                // editor's no-Save autosave hands the buffer back here on close;
                // if it loaded empty (a load race), it would hand back "" and
                // this save would overwrite the local file with empty. FileData-
                // source.write re-checks (defense in depth), but refusing here
                // keeps the note_save telemetry honest and avoids a pointless
                // write + push cycle.
                if (markup.isBlank()) {
                    val current = withContext(Dispatchers.IO) { runCatching { src.content() }.getOrDefault("") }
                    if (current.isNotBlank()) {
                        com.connor.notes.telemetry.Telemetry.event(
                            "note_save_refused_empty",
                            mapOf("path" to sourceArg, "current_bytes" to current.length, "layer" to "viewmodel"),
                        )
                        return@launch
                    }
                }
                // Checkbox toggles pass debounce=false and hit disk now. Other
                // structural edits (TODO swipe, undo) still coalesce so a burst
                // becomes one write. The delay is the cancellation point for
                // that burst; immediate saves skip it.
                if (debounce) delay(3000)
                if (generation != saveGeneration) return@launch
                // Leave saveWaitingToCoalesce to scheduleSave. Clearing it
                // here races a newer save that has already set the flag.
                saveMutex.withLock {
                    if (generation != saveGeneration) return@withLock
                    withContext(Dispatchers.IO) { src.write(markup) }
                }
                if (generation != saveGeneration) return@launch
                // Checkbox toggles pass announce=false. The rendered box is
                // the feedback; a "Saved" snackbar on this path is noise.
                if (announce) _state.value = _state.value.copy(savedMessage = "Saved")
                com.connor.notes.telemetry.Telemetry.event(
                    "note_save",
                    mapOf("path" to sourceArg, "bytes" to markup.length, "debounced" to debounce),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != saveGeneration) return@launch
                _state.value = _state.value.copy(savedMessage = "Save failed: ${e.message}")
                com.connor.notes.telemetry.Telemetry.event(
                    "note_save_error",
                    mapOf("path" to sourceArg, "error" to (e.message ?: e.toString())),
                )
            }
        }
    }

    fun showSaved(msg: String?) { _state.value = _state.value.copy(savedMessage = msg) }

    /** Force recomposition after an in-place visibility mutation. Bumps a
     *  revision counter so the StateFlow emits a distinct value. */
    private fun bump() {
        _state.value = _state.value.copy(revision = _state.value.revision + 1)
    }

    companion object {
        /** Shown in place of the note when a sync removed its file. */
        const val NOTE_NOT_ON_DEVICE =
            "This note is not on this device. It was deleted, renamed or moved on another device, or it has not synced yet."

        fun factory(app: NotesApp, sourceType: String, sourceArg: String): ViewModelProvider.Factory =
            viewModelFactory { DocumentViewModel(app, sourceType, sourceArg) }
    }
}

fun viewModelFactory(init: () -> ViewModel): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = init() as T
}
