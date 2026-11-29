package com.connor.notes.ui.document

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import com.connor.notes.ui.PullToSearchState
import com.connor.notes.ui.pullToSearch
import com.connor.notes.ui.rememberPullToSearchState
import com.connor.notes.ui.titlePullToSearch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.connor.notes.data.Policy
import com.connor.notes.data.PreferencesData
import com.connor.notes.data.WritableDataSource
import com.connor.notes.data.toNavArg
import com.connor.notes.org.BibTeX
import com.connor.notes.org.OrgSection
import com.connor.notes.org.allSections
import com.connor.notes.org.OrgTimestamp
import com.connor.notes.org.rawTitle
import com.connor.notes.org.targetString
import com.connor.notes.org.expandAbbreviatedUrl
import com.connor.notes.org.looksLikeOrgLink
import com.connor.notes.org.relativeFileTarget
import com.connor.notes.org.toPlainText
import com.connor.notes.sendtoagent.NoteSendContext
import com.connor.notes.sendtoagent.SendToAgentOverlay
import com.connor.notes.ui.DocumentViewModel
import com.connor.notes.ui.FilterData
import com.connor.notes.ui.MovePickerDialog
import com.connor.notes.ui.NoteSearchOverlay
import com.connor.notes.ui.PullSearchPill
import com.connor.notes.ui.QueryType
import com.connor.notes.ui.RenameDialog
import com.connor.notes.ui.RenameMoveResult
import com.connor.notes.ui.SearchQuery
import com.connor.notes.ui.performRenameMove
import com.connor.notes.ui.renameMoveConfirmation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentScreen(
    vm: DocumentViewModel,
    prefs: PreferencesData,
    onEdit: (scrollLine: Int) -> Unit,
    /** Double tap on the note body: open the editor with the caret at this
     *  source character offset on this source line (keyboard up, ready to
     *  type there), keeping the tapped line at this screen Y (px; -1
     *  unknown) instead of scrolling it to the top. */
    onDoubleTapEdit: (caret: Int, scrollLine: Int, anchorY: Int) -> Unit,
    onNarrow: (target: String) -> Unit,
    onOpenDocument: (type: String, arg: String) -> Unit,
    onOpenNote: (path: String) -> Unit,
    onCreateNote: (path: String) -> Unit,
    onBack: () -> Unit,
) {
    val state by vm.state.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }
    // Back (toolbar arrow or system/gesture) drops the in-document search
    // overlay first if it's open, otherwise navigates up. Each link-opened
    // note is its own back-stack entry, so up returns to the previous note
    // when this one was reached via a link and to the notes list otherwise.
    val goBack: () -> Unit = {
        if (state.searchMode) { vm.setSearchMode(false); vm.setQuery(null) } else onBack()
    }
    BackHandler { goBack() }

    var renderError by remember { mutableStateOf<String?>(null) }

    // Reader-mode / text-scale / font / line-spacing: bound to persisted prefs (defaults).
    val readerMode = prefs.readerMode
    val textScale = prefs.textScale.toFloat()
    val fontFamily = prefs.fontFamily
    val lineSpacing = prefs.lineSpacing.toFloat()
    // Remote images: resolved from the policy + a session toggle for the "ask" path.
    var remoteImages by remember { mutableStateOf(prefs.remoteImagesPolicy != Policy.Deny) }
    var remoteAsked by remember { mutableStateOf(false) }

    val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    var imageViewer by remember { mutableStateOf<String?>(null) }
    var pendingTimestamp by remember { mutableStateOf<OrgTimestamp?>(null) }
    var pendingCitation by remember { mutableStateOf<List<String>?>(null) }
    // Refile: the heading whose swipe-left menu opened the picker, and the
    // moved subtree's new instance (set on a successful pick) so the list
    // scrolls to its new location. Identity-based: the AST's source lines
    // are stale after a structural move.
    var refileMoving by remember { mutableStateOf<OrgSection?>(null) }
    var refileScrollTo by remember { mutableStateOf<OrgSection?>(null) }
    // Schedule/deadline overlay target: the heading whose swipe-left menu
    // picked "Schedule".
    var scheduleFor by remember { mutableStateOf<OrgSection?>(null) }
    val clockApp = remember { com.connor.notes.NotesApp.get(context) }
    val clockActive by clockApp.clockActive.collectAsState()
    var clockFocusSection by remember { mutableStateOf<OrgSection?>(null) }
    LaunchedEffect(state.doc) { if (state.doc != null) clockApp.refreshClock() }
    // Pull down at the top of the note → the note-switcher search overlay
    // (same gesture as the files screen's pull-to-search).
    var noteSearchOpen by remember { mutableStateOf(false) }
    val pullSearch = rememberPullToSearchState { noteSearchOpen = true }
    // Rename / move this note from the overflow menu (couch-synced notes only;
    // same shared dialogs as the files screen's long-press menu).
    var renameOpen by remember { mutableStateOf(false) }
    var moveOpen by remember { mutableStateOf(false) }
    var moveFolders by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(state.savedMessage) {
        state.savedMessage?.let { snackbar.showSnackbar(it); vm.showSaved(null) }
    }

    val analysis = remember(state.doc) {
        runCatching { state.doc?.let { com.connor.notes.org.analyze(it) } }
            .getOrElse { renderError = it.message ?: it.toString(); null }
    }
    val rows = remember(state.doc, state.filter, state.revision) {
        runCatching {
            state.doc?.let { flattenDocument(it, state.filter) } ?: emptyList()
        }.getOrElse { renderError = it.message ?: it.toString(); emptyList() }
    }
    val localClockSection = state.doc?.allSections()?.firstOrNull { com.connor.notes.org.OrgClock.headlineHasOpenClock(it.headline) }
    val localClockEntry = localClockSection?.let { sec -> com.connor.notes.org.OrgClock.entriesOf(sec).firstOrNull { it.isOpen } }
    // Bottom-strip tap (org-clock-goto): scroll to and highlight the clocked heading.
    LaunchedEffect(state.doc, rows) {
        val focus = clockApp.pendingClockFocus ?: return@LaunchedEffect
        val doc = state.doc ?: return@LaunchedEffect
        if (focus.path != vm.sourceArg && !focus.path.endsWith("/" + vm.sourceArg)) return@LaunchedEffect
        if (rows.isEmpty()) return@LaunchedEffect
        val sec = doc.allSections().firstOrNull { it.headline?.toPlainText() == focus.title } ?: return@LaunchedEffect
        clockFocusSection = sec
        val idx = headlineRowIndex(rows, sec)
        if (idx >= 0) listState.scrollToItem(idx)
        clockApp.pendingClockFocus = null
    }
    // Editor closed: put the source line that was at the top of the editor
    // at the top of this list. Waits until the re-parsed doc's rows exist
    // (applyEditText sets pendingScrollLine on the same emission as the doc).
    LaunchedEffect(state.doc, state.pendingScrollLine, rows) {
        val line = state.pendingScrollLine ?: return@LaunchedEffect
        val doc = state.doc ?: return@LaunchedEffect
        if (rows.isEmpty()) return@LaunchedEffect
        listState.alignToSource(documentScrollTarget(doc, line, state.filter))
        vm.consumePendingScroll()
    }
    fun viewportSourceLine(): Int {
        val doc = state.doc ?: return -1
        val idx = listState.firstVisibleItemIndex
        val size = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == idx }?.size ?: 0
        return documentSourceLineAt(doc, idx, listState.firstVisibleItemScrollOffset, size, state.filter)
    }
    // Report a renderer failure once (don't spam telemetry on recomposition).
    LaunchedEffect(renderError) {
        renderError?.let {
            com.connor.notes.telemetry.Telemetry.event(
                "note_render_error",
                mapOf("path" to vm.sourceArg, "phase" to "render", "error" to it),
            )
        }
    }
    val matchedIndices by remember(rows, state.searchQuery) {
        derivedStateOf {
            val q = state.searchQuery ?: return@derivedStateOf emptyList()
            rows.indices.filter { q.matches(rows[it].searchText()).isNotEmpty() }
        }
    }
    var matchCursor by remember { mutableIntStateOf(-1) }

    fun navigateMatches(forward: Boolean) {
        if (matchedIndices.isEmpty()) return
        val rel = if (matchCursor < 0) 0 else if (forward) 1 else -1
        val size = matchedIndices.size
        val curIdx = if (matchCursor < 0) -1 else matchedIndices.indexOf(matchCursor)
        val nextIdx = ((curIdx + rel) % size + size) % size
        matchCursor = matchedIndices[nextIdx]
        scope.launch { listState.animateScrollToItem(matchCursor) }
    }

    // Scroll to a just-refiled heading. Waits for the rows rebuilt from the
    // committed document (the effect restarts on the new rows instance).
    LaunchedEffect(refileScrollTo, rows) {
        val moved = refileScrollTo ?: return@LaunchedEffect
        if (rows.isEmpty()) return@LaunchedEffect
        val idx = headlineRowIndex(rows, moved)
        if (idx >= 0) listState.scrollToItem(idx)
        refileScrollTo = null
    }

    Box(Modifier.fillMaxSize()) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                // Pull down on the title bar → same search trigger and pill
                // animation as the at-top overscroll pull, so a deep scroll
                // position doesn't force a swipe back to the top first.
                // Drag-detector only: taps (back, icons) are untouched.
                modifier = Modifier.titlePullToSearch(pullSearch),
                title = {
                    if (state.searchMode) {
                        SearchField(
                            query = state.searchQuery?.queryString ?: "",
                            type = state.searchQuery?.type ?: QueryType.plain,
                            onQueryChange = { text, type ->
                                vm.setQuery(if (text.isBlank()) null else SearchQuery(text, type))
                            },
                            onToggleType = { t ->
                                val q = state.searchQuery
                                vm.setQuery(q?.copy(type = t))
                            },
                            onClose = { vm.setQuery(null); vm.setSearchMode(false) },
                        )
                    } else {
                        Text(state.title, maxLines = 1)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = goBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    if (!state.searchMode) {
                        // the Flutter original's top-bar cycle-visibility button uses
                        // `Icons.repeat`: tap cycles overview→contents→subtree,
                        // long-press jumps straight to fully-expanded (subtree).
                        Box(
                            contentAlignment = androidx.compose.ui.Alignment.Center,
                            modifier = Modifier
                                .size(48.dp)
                                .pointerInput(Unit) {
                                    detectTapGestures(
                                        onTap = { vm.cycleVisibility() },
                                        onLongPress = { vm.cycleVisibility(toSubtree = true) },
                                    )
                                },
                        ) {
                            Icon(Icons.Filled.Repeat, "Cycle visibility")
                        }
                        IconButton(onClick = {
                            // EditorScreen loads the file from disk. Wait out
                            // an in-flight checkbox write so a tap-then-Edit
                            // cannot open the pre-tap bytes and flush them
                            // back over the toggle.
                            val line = viewportSourceLine()
                            scope.launch {
                                vm.awaitPersisted()
                                onEdit(line)
                            }
                        }) {
                            Icon(Icons.Filled.Edit, "Edit")
                        }
                        IconButton(onClick = { vm.setSearchMode(true) }) {
                            Icon(Icons.Filled.Search, "Search")
                        }
                    }
                    IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, "More") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(if (remoteImages) "Hide remote images" else "Show remote images") },
                            onClick = {
                                remoteImages = !remoteImages; menuOpen = false
                                // Persist so a one-time choice (banner or menu)
                                // sticks across sessions instead of resetting
                                // to the stale policy on next open.
                                scope.launch {
                                    com.connor.notes.NotesApp.get(context).preferences
                                        .setRemoteImagesPolicy(
                                            if (remoteImages) Policy.Allow else Policy.Deny
                                        )
                                }
                            },
                            leadingIcon = { Icon(Icons.Filled.Check, null) },
                        )
                        if (state.canUndo) DropdownMenuItem(
                            text = { Text("Undo") },
                            onClick = { vm.undo(); menuOpen = false },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Undo, null) },
                        )
                        if (state.canRedo) DropdownMenuItem(
                            text = { Text("Redo") },
                            onClick = { vm.redo(); menuOpen = false },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Redo, null) },
                        )
                        if (vm.sourceType == "couch" && state.doc != null) {
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                leadingIcon = { Icon(Icons.Filled.DriveFileRenameOutline, null) },
                                onClick = { menuOpen = false; renameOpen = true },
                            )
                            DropdownMenuItem(
                                text = { Text("Move") },
                                leadingIcon = { Icon(Icons.Filled.DriveFileMove, null) },
                                onClick = {
                                    menuOpen = false
                                    scope.launch {
                                        val app = com.connor.notes.NotesApp.get(context)
                                        moveFolders = withContext(Dispatchers.IO) {
                                            com.connor.notes.sync.NoteRenameMove.folders(
                                                com.connor.notes.sync.listOrgFiles(app.notesDir).map { it.path }
                                            )
                                        }
                                        moveOpen = true
                                    }
                                },
                            )
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (state.searchMode && matchedIndices.isNotEmpty()) {
                SearchResultsNav(
                    cursor = matchCursor,
                    total = matchedIndices.size,
                    onPrev = { navigateMatches(false) },
                    onNext = { navigateMatches(true) },
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                renderError != null -> Text(
                    "Could not render this note.\n\n$renderError",
                    Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.error,
                )
                state.error != null -> Text("Error: ${state.error}", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                state.doc != null -> {
                    Box(Modifier.fillMaxSize().pullToSearch(pullSearch)) {
                        // Content follows the pull (with resistance) so the
                        // pill sits in the opened gap instead of over text.
                        Column(
                            Modifier.fillMaxSize().graphicsLayer {
                                translationY = pullSearch.fraction * 64.dp.toPx()
                            },
                        ) {
                            // First-run prompt for remote images (mirrors the original's banner).
                            // Also re-offers once per session when the policy is Deny:
                            // a one-time banner dismissal used to hide images forever
                            // with no visible recovery (see
                            // $home_repo/apps/android/learnings/remote-images-authelia-gate-blank.md).
                            if (!remoteAsked && analysis?.hasRemoteImages == true && !remoteImages &&
                                prefs.remoteImagesPolicy != Policy.Allow
                            ) {
                                InlineBanner(
                                    message = if (prefs.remoteImagesPolicy == Policy.Deny)
                                        "Remote images are hidden for this app. Load them?"
                                    else
                                        "This document references remote images. Load them?",
                                    actionLabel = "Allow",
                                    onAction = {
                                        remoteImages = true; remoteAsked = true
                                        scope.launch { com.connor.notes.NotesApp.get(context).preferences.setRemoteImagesPolicy(Policy.Allow) }
                                    },
                                    onDismiss = {
                                        remoteImages = false; remoteAsked = true
                                        scope.launch { com.connor.notes.NotesApp.get(context).preferences.setRemoteImagesPolicy(Policy.Deny) }
                                    },
                                )
                            }
                            if (localClockSection != null && localClockEntry != null) {
                                ClockTopBar(
                                    active = com.connor.notes.org.OrgClock.Active(vm.sourceArg, localClockSection.headline?.toPlainText() ?: "", localClockEntry.start, localClockEntry.line, localClockSection.sourceLine + 1),
                                    onClockOut = { vm.clockOutActive() },
                                )
                            }
                            if (state.searchMode || !state.filter.isEmpty) {
                                FilterChipBar(
                                    analysis = analysis,
                                    current = state.filter,
                                    onFilter = { vm.setFilter(it) },
                                )
                            }
                            OrgDocumentView(
                                doc = state.doc!!,
                                settings = OrgRenderSettings(textScale, readerMode, remoteImages, fontFamily, lineSpacing),
                                searchQuery = state.searchQuery,
                                filter = state.filter,
                                onToggleSection = { vm.toggleSection(it) },
                                onLongPressSection = { section -> onNarrow(sectionTarget(section)) },
                                onLinkTap = { target ->
                                    scope.launch { openLink(context, vm, target, onNarrow, onOpenDocument) { imageViewer = it } }
                                },
                                onCheckboxToggle = { vm.toggleCheckbox(it) },
                                onTimestampTap = { pendingTimestamp = it },
                                onCitationTap = { pendingCitation = it },
                                onImageTap = { imageViewer = it },
                                onCycleTodo = { vm.cycleTodo(it) },
                                onSchedule = { scheduleFor = it },
                                onRefile = { refileMoving = it },
                                onClock = { vm.clockToggle(it) },
                                clockStateFor = { sec -> when { com.connor.notes.org.OrgClock.headlineHasOpenClock(sec.headline) -> ClockMenuState.ClockOut; clockActive != null -> ClockMenuState.Elsewhere; else -> ClockMenuState.CanClockIn } },
                                highlightedSection = clockFocusSection,
                                revision = state.revision,
                                modifier = Modifier.weight(1f),
                                listState = listState,
                                sourceText = state.sourceText,
                                onDoubleTapEdit = { caret, anchorY ->
                                    val line = com.connor.notes.org.sourceLineAtChar(state.sourceText, caret)
                                    if (com.connor.notes.BuildConfig.E2E) {
                                        android.util.Log.d(
                                            "NotesEditorScroll",
                                            "view anchorY=$anchorY firstLine=${viewportSourceLine()} tappedLine=$line",
                                        )
                                    }
                                    scope.launch {
                                        vm.awaitPersisted()
                                        onDoubleTapEdit(caret, line, anchorY)
                                    }
                                },
                            )
                        }
                        if (localClockSection == null) {
                            clockActive?.let { act ->
                                Box(Modifier.align(Alignment.BottomCenter)) {
                                    ClockBottomStrip(act) {
                                        clockApp.pendingClockFocus = act
                                        onOpenNote(act.path)
                                    }
                                }
                            }
                        }
                        PullSearchPill(pullSearch, Modifier.align(Alignment.TopCenter))
                    }
                }
            }
        }
    }

    // Composed after the Scaffold's own back handling so the overlay's inner
    // BackHandler wins while it is up: gesture back closes the search first.
    if (noteSearchOpen) {
        NoteSearchOverlay(
            app = com.connor.notes.NotesApp.get(context),
            onOpenNote = { path -> noteSearchOpen = false; onOpenNote(path) },
            onCreateNote = { path -> noteSearchOpen = false; onCreateNote(path) },
            onDismiss = { noteSearchOpen = false },
        )
    }

    imageViewer?.let { ImageViewerOverlay(it) { imageViewer = null } }

    refileMoving?.let { moving ->
        val doc = state.doc
        if (doc != null) {
            RefilePicker(
                doc = doc,
                moving = moving,
                onPick = { destination ->
                    refileMoving = null
                    val moved = vm.refileHeading(moving, destination)
                    if (moved != null) refileScrollTo = moved
                },
                onDismiss = { refileMoving = null },
            )
        }
    }

    scheduleFor?.let { schedSection ->
        ScheduleOverlay(
            section = schedSection,
            onInsert = { scheduled, deadline -> vm.applySchedule(schedSection, scheduled, deadline) },
            onDismiss = { scheduleFor = null },
        )
    }

    // Rename / move the open note. On success the note lives at a new path —
    // replace this screen's destination so further edits hit the new file
    // (onOpenNote pops the current entry), and toast what changed.
    if (renameOpen) {
        val sourcePath = vm.sourceArg
        RenameDialog(
            initialPath = sourcePath,
            onExecute = { newPath ->
                performRenameMove(com.connor.notes.NotesApp.get(context), sourcePath, newPath)
            },
            onDone = { outcome ->
                renameOpen = false
                if (outcome != null) {
                    Toast.makeText(context, renameMoveConfirmation(outcome), Toast.LENGTH_LONG).show()
                    onOpenNote(outcome.newPath)
                }
            },
        )
    }
    if (moveOpen) {
        val sourcePath = vm.sourceArg
        MovePickerDialog(
            notePath = sourcePath,
            folders = moveFolders,
            onExecute = { newPath ->
                performRenameMove(com.connor.notes.NotesApp.get(context), sourcePath, newPath)
            },
            onDone = { outcome ->
                moveOpen = false
                if (outcome != null) {
                    Toast.makeText(context, renameMoveConfirmation(outcome), Toast.LENGTH_LONG).show()
                    onOpenNote(outcome.newPath)
                }
            },
        )
    }

    pendingTimestamp?.let { ts ->
        TimestampEditDialog(ts, onDone = { newRaw ->
            vm.updateTimestamp(ts, newRaw); pendingTimestamp = null
        }, onCancel = { pendingTimestamp = null })
    }

    pendingCitation?.let { keys ->
        CitationDialog(
            keys = keys,
            resolve = { vm.resolveCitations(it) },
            onDismiss = { pendingCitation = null },
        )
    }

    // Send to Agent: floating snowflake, bottom-right, over the
    // rendered view. Context is the whole note (state.sourceText is
    // kept in step with every edit).
    SendToAgentOverlay(
        captureContext = {
            NoteSendContext.forDocument(vm.sourceArg, state.title, state.sourceText)
        },
    )
    }
}

private fun sectionTarget(section: OrgSection): String =
    section.targetString() ?: "*${section.rawTitle ?: ""}"

@Composable
private fun SearchField(
    query: String,
    type: QueryType,
    onQueryChange: (String, QueryType) -> Unit,
    onToggleType: (QueryType) -> Unit,
    onClose: () -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = { onQueryChange(it, type) },
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text("Search") },
        singleLine = true,
        trailingIcon = {
            Row {
                TextButton(onClick = { onToggleType(if (type == QueryType.plain) QueryType.regex else QueryType.plain) }) {
                    Text(if (type == QueryType.plain) "Aa" else ".*")
                }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close search") }
            }
        },
    )
}

@Composable
private fun FilterChipBar(
    analysis: com.connor.notes.org.DocumentAnalysis?,
    current: FilterData,
    onFilter: (FilterData) -> Unit,
) {
    if (analysis == null) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        analysis.keywords.filter { it.isNotBlank() }.distinct().forEach { kw ->
            val active = current.keywords.any { it.equals(kw, true) }
            AssistChip(
                onClick = {
                    val newKw = if (active) current.keywords.filter { !it.equals(kw, true) }
                    else current.keywords + kw
                    onFilter(current.copy(keywords = newKw))
                },
                label = { Text(kw) },
                leadingIcon = if (active) { { Icon(Icons.Filled.Check, null) } } else null,
            )
        }
        analysis.tags.forEach { tag ->
            val active = current.tags.any { it.equals(tag, true) }
            AssistChip(
                onClick = {
                    val newTags = if (active) current.tags.filter { !it.equals(tag, true) }
                    else current.tags + tag
                    onFilter(current.copy(tags = newTags))
                },
                label = { Text(":$tag:") },
                leadingIcon = if (active) { { Icon(Icons.Filled.Check, null) } } else null,
            )
        }
        analysis.priorities.forEach { p ->
            val active = current.priorities.any { it.equals(p, true) }
            AssistChip(
                onClick = {
                    val newP = if (active) current.priorities.filter { !it.equals(p, true) }
                    else current.priorities + p
                    onFilter(current.copy(priorities = newP))
                },
                label = { Text("#$p") },
                leadingIcon = if (active) { { Icon(Icons.Filled.Check, null) } } else null,
            )
        }
    }
    HorizontalDivider()
}

@Composable
private fun SearchResultsNav(
    cursor: Int,
    total: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    androidx.compose.foundation.layout.Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        modifier = Modifier.padding(16.dp),
    ) {
        FloatingActionButton(onClick = onPrev, containerColor = MaterialTheme.colorScheme.secondary) {
            Icon(Icons.Filled.KeyboardArrowUp, "Previous", tint = MaterialTheme.colorScheme.onSecondary)
        }
        Card { Text(if (cursor < 0) "$total" else "${cursor + 1}/$total", Modifier.padding(8.dp)) }
        FloatingActionButton(onClick = onNext, containerColor = MaterialTheme.colorScheme.secondary) {
            Icon(Icons.Filled.KeyboardArrowDown, "Next", tint = MaterialTheme.colorScheme.onSecondary)
        }
    }
}

/** Date + (optional) time picker for editing a timestamp, mirroring the original's
 *  `timestamps.dart` onTimestampTap flow. */
@Composable
private fun TimestampEditDialog(ts: OrgTimestamp, onDone: (String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val cal = Calendar.getInstance().apply {
        set(ts.year, ts.month - 1, ts.day, ts.hour ?: 0, ts.minute ?: 0)
    }
    LaunchedEffect(ts) {
        DatePickerDialog(context, { _, y, m, d ->
            val cal2 = Calendar.getInstance().apply { set(y, m, d, ts.hour ?: 0, ts.minute ?: 0) }
            if (ts.hour != null && ts.minute != null) {
                TimePickerDialog(context, { _, h, min ->
                    onDone(formatTs(ts, cal2, h, min))
                }, ts.hour, ts.minute, true).show()
            } else {
                onDone(formatTs(ts, cal2, null, null))
            }
        }, ts.year, ts.month - 1, ts.day).show()
        onCancel() // dismiss the placeholder composable; the picker drives the result
    }
}

private fun formatTs(ts: OrgTimestamp, cal: Calendar, h: Int?, m: Int?): String {
    val open = if (ts.isActive) "<" else "["
    val close = if (ts.isActive) ">" else "]"
    val dayName = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")[cal.get(Calendar.DAY_OF_WEEK) - 1]
    val date = "%04d-%02d-%02d %s".format(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH), dayName)
    val time = if (h != null && m != null) " %02d:%02d".format(h, m) else ""
    return open + date + time + (ts.repeater?.let { " $it" } ?: "") + close
}

/** Resolve citation keys against #+BIBLIOGRAPHY and show the entries. */
@Composable
private fun CitationDialog(
    keys: List<String>,
    resolve: suspend (List<String>) -> List<BibTeX.Entry>,
    onDismiss: () -> Unit,
) {
    var entries by remember { mutableStateOf<List<BibTeX.Entry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(keys) {
        error = null
        entries = withContext(Dispatchers.IO) {
            runCatching { resolve(keys) }.getOrElse { error = it.message ?: "Failed"; emptyList() }
        }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Citations") },
        text = {
            Column {
                when {
                    error != null -> Text("Error: $error", color = MaterialTheme.colorScheme.error)
                    entries == null -> Text("Searching…")
                    entries!!.isEmpty() -> Text("No matching bibliography entries found.")
                    else -> entries!!.forEach { e ->
                        val title = BibTeX.prettyValue(e.fields, "title") ?: e.key
                        Text(title, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                        val detail = e.fields.keys
                            .filter { it != "title" }
                            .mapNotNull { BibTeX.prettyValue(e.fields, it) }
                            .joinToString(" • ")
                        if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall)
                        androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Open an org link target — a richer port of the original's `links.dart`: relative
 *  `.org` files open as new documents, image links open in the viewer,
 *  `#+LINK:` abbreviations expand, remote `.org` URLs download+open,
 *  org-protocol targets capture, and everything else hands off to the system. */
private suspend fun openLink(
    context: android.content.Context,
    vm: DocumentViewModel,
    target: String,
    onNarrow: (String) -> Unit,
    onOpenDocument: (String, String) -> Unit,
    onImageView: (String) -> Unit,
) {
    // org-protocol capture
    val uri = runCatching { Uri.parse(target) }.getOrNull()
    if (uri != null && (uri.scheme?.equals("org-protocol", true) == true ||
            uri.scheme?.startsWith("org-protocol", true) == true)) {
        val app = com.connor.notes.NotesApp.get(context)
        com.connor.notes.capture.CaptureHandler.runWithToast(context, app, uri)
        return
    }
    // Internal links → narrow.
    if (target.startsWith("#") || target.startsWith("*") || target.startsWith("id:", true)) {
        onNarrow(target); return
    }
    // Relative file link: try to resolve against the current source.
    val rel = relativeFileTarget(target)
    if (rel != null && vm.source != null) {
        val src = vm.source!!
        val resolved = withContext(Dispatchers.IO) { runCatching { src.resolveRelative(rel) }.getOrNull() }
        if (resolved != null) {
            if (rel.substringBefore('#').lowercase().endsWith(".org")) {
                // Open the linked org doc by its source-native (type, arg) so
                // the new screen rebuilds the same DataSource class — e.g. a
                // couch-synced FileDataSource opens as "couch"/<relPath>, not
                // a bogus "web" fetch of a relative path.
                val nav = resolved.toNavArg()
                if (nav != null) { onOpenDocument(nav.first, nav.second); return }
            }
            if (com.connor.notes.org.OrgInline.isImageLink(rel)) {
                val bytes = withContext(Dispatchers.IO) { runCatching { resolved.bytes() }.getOrNull() }
                if (bytes != null) {
                    val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    onImageView("data:image/png;base64,$b64"); return
                }
            }
        }
    }
    // Abbreviated link (# +LINK:).
    val doc = vm.state.value.doc
    val expanded = doc?.expandAbbreviatedUrl(target) ?: target
    // http(s)/mailto → external browser, unless it looks like an org doc.
    if (expanded.startsWith("http://", true) || expanded.startsWith("https://", true)) {
        if (withContext(Dispatchers.IO) { looksLikeOrgLink(expanded) }) {
            onOpenDocument("web", expanded); return
        }
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(expanded))) }
        return
    }
    if (expanded.startsWith("mailto:", true)) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(expanded))) }
        return
    }
    // Image link (remote data/file) → viewer.
    if (com.connor.notes.org.OrgInline.isImageLink(expanded)) { onImageView(expanded); return }
    // Fallback: hand to the system.
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(expanded))) }
}
