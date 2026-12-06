package com.connor.notes.ui.narrow

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import com.connor.notes.ui.NoteSearchOverlay
import com.connor.notes.ui.PullSearchPill
import com.connor.notes.ui.PullToSearchState
import com.connor.notes.ui.pullToSearch
import com.connor.notes.ui.rememberPullToSearchState
import com.connor.notes.ui.titlePullToSearch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.connor.notes.data.Policy
import com.connor.notes.data.PreferencesData
import com.connor.notes.org.OrgSection
import com.connor.notes.org.rawTitle
import com.connor.notes.org.allSections
import com.connor.notes.org.toPlainText
import com.connor.notes.org.targetString
import com.connor.notes.ui.document.ImageViewerOverlay
import com.connor.notes.ui.document.HeadingActionMenu
import com.connor.notes.ui.document.RefilePicker
import com.connor.notes.ui.document.ScheduleOverlay
import com.connor.notes.ui.document.alignToSource
import com.connor.notes.ui.document.flattenSubtreeLive
import com.connor.notes.ui.document.headlineRowIndex
import com.connor.notes.ui.document.subtreeScrollTarget
import com.connor.notes.ui.document.subtreeSourceLineAt
import androidx.lifecycle.viewModelScope
import com.connor.notes.ui.document.OrgRenderSettings
import com.connor.notes.ui.document.OrgSubtreeView
import com.connor.notes.org.OrgSerializer
import com.connor.notes.sendtoagent.NoteSendContext
import com.connor.notes.sendtoagent.SendToAgentOverlay
import com.connor.notes.ui.NoteSearchOverlay
import com.connor.notes.ui.editor.OrgEditor
import kotlinx.coroutines.launch

/** Narrow view: render a single section (and its subtree) as the document
 *  root, mirroring the original's `narrow.dart`.
 *
 *  - Back (toolbar or system) pops **all the way** to the document view, not
 *    just one narrow step.
 *  - Long-pressing a sub-headline narrows further (recursive).
 *  - Edit opens the **full editor** (not a popup) seeded with just this
 *    section's markup; edits autosave (debounced splice-back into the parent
 *    doc) and closing the editor flushes — no Save button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NarrowScreen(
    vm: NarrowViewModel,
    prefs: PreferencesData,
    onNarrow: (String) -> Unit,
    onOpenNote: (path: String) -> Unit,
    onCreateNote: (path: String) -> Unit,
    onBack: () -> Unit,
    /** Refile of the NARROWED heading itself: the narrowed view hands the
     *  rewritten file to the document view (savedStateHandle, like the
     *  editor) and widens back to it. The host wires this so the nav
     *  controller stays out of the screen. */
    onRefileSelf: (markup: String, scrollLine: Int) -> Unit,
) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    // Fold state for the section editor: captured from the narrowed
    // subtree when editing starts, updated by the editor's toggles, and
    // applied back to the subtree on close.
    var editFoldState by remember {
        mutableStateOf(com.connor.notes.org.EditorFoldState.NONE)
    }
    var latestEditFoldState by remember {
        mutableStateOf(com.connor.notes.org.EditorFoldState.NONE)
    }
    var draftDirty by remember { mutableStateOf(false) }
    // Scroll survives the edit/view swap (the subtree leaves composition
    // while the editor is up). editScrollLine is relative to the section
    // headline; sectionBase is that headline's file line so we can map back.
    var editScrollLine by remember { mutableIntStateOf(-1) }
    var sectionBase by remember { mutableIntStateOf(0) }
    var returnLine by remember { mutableStateOf<Int?>(null) }
    val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    var imageViewer by remember { mutableStateOf<String?>(null) }
    // Pull down at the top of the narrowed subtree → note-switcher overlay
    // (same gesture as the files screen and the full note view).
    var noteSearchOpen by remember { mutableStateOf(false) }
    val pullSearch = rememberPullToSearchState { noteSearchOpen = true }
    // Refile: the heading whose swipe-left menu (or the top bar, for the
    // narrowed heading itself) opened the picker; whether that heading is the
    // narrowed root (→ widen back after the move); and the moved subtree's
    // new instance for scroll-to (identity, not source lines — those are
    // stale after a structural move).
    var refileMoving by remember { mutableStateOf<OrgSection?>(null) }
    var refileMovingIsRoot by remember { mutableStateOf(false) }
    var scheduleFor by remember { mutableStateOf<OrgSection?>(null) }
    var refileScrollTo by remember { mutableStateOf<OrgSection?>(null) }
    var rootMenuOpen by remember { mutableStateOf(false) }
    val clockApp = remember { com.connor.notes.NotesApp.get(context) }
    val clockActive by clockApp.clockActive.collectAsState()
    LaunchedEffect(state.section) { clockApp.refreshClock() }

    // While the full editor is open it owns back; otherwise back exits the
    // whole narrow stack to the document.
    BackHandler(enabled = !editing) { onBack() }

    if (editing) {
        OrgEditor(
            initialText = draft,
            title = state.title.ifBlank { "Edit section" },
            initialFoldState = editFoldState,
            onFoldStateChange = { latestEditFoldState = it },
            foldRootHeading = false,
            textScale = prefs.textScale.toFloat(),
            toolbar = prefs.toolbar,
            initialScrollLine = editScrollLine,
            banner = state.error,
            attachScope = vm.viewModelScope,
            onChange = { text ->
                draft = text
                draftDirty = true
                vm.autosaveSectionEdit(text)
            },
            onClose = { line ->
                returnLine = line
                editing = false
                vm.applyEditorFoldState(latestEditFoldState)
                if (draftDirty) vm.autosaveSectionEdit(draft, immediate = true) // flush so nothing is lost
            },
        )
        return
    }

    // Map the editor's viewport line back onto the subtree. A freshly spliced
    // section is re-parsed from the section buffer, so its source lines start
    // at 0; the pre-splice tree uses file lines and needs sectionBase added.
    LaunchedEffect(returnLine, state.section, state.revision) {
        val rel = returnLine ?: return@LaunchedEffect
        val section = state.section ?: return@LaunchedEffect
        val line = if (section.sourceLine <= 0 && sectionBase > 0) rel else sectionBase + rel
        listState.alignToSource(subtreeScrollTarget(section, line))
        returnLine = null
    }

    // Scroll to a heading just refiled from inside the narrow view. Waits
    // for the subtree re-resolved by commitEdit (new section instance → new
    // rows).
    LaunchedEffect(refileScrollTo, state.section, state.revision) {
        val moved = refileScrollTo ?: return@LaunchedEffect
        val section = state.section ?: return@LaunchedEffect
        val idx = headlineRowIndex(flattenSubtreeLive(section), moved)
        if (idx >= 0) listState.scrollToItem(idx)
        refileScrollTo = null
    }

    val settings = remember(prefs) {
        OrgRenderSettings(
            textScale = prefs.textScale.toFloat(),
            readerMode = prefs.readerMode,
            remoteImages = prefs.remoteImagesPolicy != Policy.Deny,
            fontFamily = prefs.fontFamily,
            lineSpacing = prefs.lineSpacing.toFloat(),
        )
    }

    Box(Modifier.fillMaxSize()) {
    Scaffold(
        topBar = {
            TopAppBar(
                // Pull down on the title bar → same search trigger and pill
                // animation as the at-top overscroll pull, from anywhere in
                // the narrowed subtree.
                modifier = Modifier.titlePullToSearch(pullSearch),
                title = { Text(state.title.ifBlank { "Narrow" }, maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    // The narrowed heading's own swipe-left menu, for when it
                    // has no visible row to swipe (fully folded / scrolled
                    // away). Same menu, same entries.
                    if (state.section != null) {
                        Box {
                            IconButton(onClick = { rootMenuOpen = true }) {
                                Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = "Heading actions")
                            }
                            HeadingActionMenu(
                                expanded = rootMenuOpen,
                                onDismiss = { rootMenuOpen = false },
                                onSchedule = {
                                    rootMenuOpen = false
                                    state.section?.let { scheduleFor = it }
                                },
                                onRefile = {
                                    rootMenuOpen = false
                                    state.section?.let {
                                        refileMovingIsRoot = true
                                        refileMoving = it
                                    }
                                },
                                onClock = { rootMenuOpen = false; vm.clockToggleRoot() },
                                clockLabel = when { com.connor.notes.org.OrgClock.headlineHasOpenClock(state.section?.headline) -> "Clock out"; clockActive != null -> "Clocked in elsewhere"; else -> "Clock in" },
                                clockEnabled = !(clockActive != null && !com.connor.notes.org.OrgClock.headlineHasOpenClock(state.section?.headline)),
                            )
                        }
                    }
                    if (state.section != null) IconButton(onClick = {
                        val section = state.section!!
                        val idx = listState.firstVisibleItemIndex
                        val size = listState.layoutInfo.visibleItemsInfo
                            .firstOrNull { it.index == idx }?.size ?: 0
                        val abs = subtreeSourceLineAt(
                            section, idx, listState.firstVisibleItemScrollOffset, size,
                        )
                        sectionBase = section.sourceLine.coerceAtLeast(0)
                        editScrollLine = (abs - sectionBase).coerceAtLeast(0)
                        draft = vm.sectionMarkup().orEmpty()
                        editFoldState = vm.subtreeEditorFoldState()
                        latestEditFoldState = editFoldState
                        editing = true
                        draftDirty = false
                    }) { Icon(Icons.Filled.Edit, "Edit section") }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val section = state.section
            val doc = state.doc
            when {
                state.loading -> {}
                state.error != null -> Text("Error: ${state.error}", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                section != null && doc != null -> {
                    Box(Modifier.fillMaxSize().pullToSearch(pullSearch)) {
                        OrgSubtreeView(
                    modifier = Modifier.graphicsLayer {
                        translationY = pullSearch.fraction * 64.dp.toPx()
                    },
                    section = section,
                    doc = doc,
                    settings = settings,
                    searchQuery = null,
                    onToggleSection = { vm.toggleSection(it) },
                    onLongPressSection = { sub ->
                        // Narrow further — unless this is the root we're already narrowed to.
                        if (sub !== section) onNarrow(sectionTarget(sub))
                    },
                    onLinkTap = { target -> scope.launch { openNarrowLink(context, target, onNarrow) } },
                    onCheckboxToggle = { vm.toggleCheckbox(it) },
                    onCycleTodo = { vm.cycleTodo(it) },
                    onSchedule = { scheduleFor = it },
                    onRefile = { sub ->
                        refileMovingIsRoot = sub === state.section
                        refileMoving = sub
                    },
                    onImageTap = { imageViewer = it },
                    onClock = { vm.clockToggle(it) },
                    clockStateFor = { sec -> when { com.connor.notes.org.OrgClock.headlineHasOpenClock(sec.headline) -> com.connor.notes.ui.document.ClockMenuState.ClockOut; clockActive != null -> com.connor.notes.ui.document.ClockMenuState.Elsewhere; else -> com.connor.notes.ui.document.ClockMenuState.CanClockIn } },
                    revision = state.revision,
                    listState = listState,
                )
                        val narrowClockSection = doc.allSections().firstOrNull { com.connor.notes.org.OrgClock.headlineHasOpenClock(it.headline) }
                        val narrowClockEntry = narrowClockSection?.let { sec -> com.connor.notes.org.OrgClock.entriesOf(sec).firstOrNull { it.isOpen } }
                        if (narrowClockSection != null && narrowClockEntry != null) {
                            Box(Modifier.align(Alignment.TopCenter)) {
                                com.connor.notes.ui.document.ClockTopBar(
                                    active = com.connor.notes.org.OrgClock.Active(vm.sourceArg, narrowClockSection.headline?.toPlainText() ?: "", narrowClockEntry.start, narrowClockEntry.line, narrowClockSection.sourceLine + 1),
                                    onClockOut = { vm.clockToggle(narrowClockSection) },
                                )
                            }
                        } else {
                            clockActive?.let { act ->
                                Box(Modifier.align(Alignment.BottomCenter)) {
                                    com.connor.notes.ui.document.ClockBottomStrip(act) {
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
                    if (refileMovingIsRoot) {
                        // The narrowed heading itself moved: hand the
                        // rewritten file to the document view and widen back
                        // to it (it commits, saves, scrolls).
                        val handed = vm.refileNarrowedHeading(moving, destination)
                        if (handed != null) onRefileSelf(handed.first, handed.second)
                    } else {
                        // Stay narrowed; scroll the subtree to the moved
                        // heading's new spot.
                        val moved = vm.refileInsideNarrow(moving, destination)
                        if (moved != null) refileScrollTo = moved
                    }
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

    // Send to Agent: floating snowflake, bottom-right, over the
    // narrow view. Focus is the narrowed section; the full note
    // (serialized from the live doc) rides along.
    SendToAgentOverlay(
        captureContext = {
            NoteSendContext.forNarrow(
                notePath = vm.sourceArg,
                noteTitle = "",
                fullText = state.doc?.let { OrgSerializer.serialize(it) } ?: "",
                sectionText = state.section?.let { OrgSerializer.serializeSection(it) } ?: "",
                sectionHeading = state.title,
            )
        },
    )
    }
}

private fun sectionTarget(section: OrgSection): String =
    section.targetString() ?: "*${section.rawTitle ?: ""}"

/** Minimal link handler for the narrow view: internal targets (headline /
 *  custom-id / id:) narrow further; everything else hands off to the system. */
private suspend fun openNarrowLink(
    context: Context,
    target: String,
    onNarrow: (String) -> Unit,
) {
    if (target.startsWith("#") || target.startsWith("*") || target.startsWith("id:", ignoreCase = true)) {
        onNarrow(target)
        return
    }
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
    }
}
