package com.connor.notes.ui.agenda

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.connor.notes.NotesApp
import com.connor.notes.data.Policy
import com.connor.notes.data.PreferencesData
import com.connor.notes.org.OrgDocument
import com.connor.notes.org.allSections
import com.connor.notes.org.toPlainText
import com.connor.notes.org.HeadlineId
import com.connor.notes.org.OrgSection
import com.connor.notes.org.TodoEntry
import com.connor.notes.sync.SyncSnapshot
import com.connor.notes.ui.FilterData
import com.connor.notes.ui.document.ImageViewerOverlay
import com.connor.notes.ui.document.OrgDocumentView
import com.connor.notes.ui.document.HeadingSwipeRow
import com.connor.notes.ui.document.OrgRenderSettings
import com.connor.notes.ui.document.RefilePicker
import com.connor.notes.ui.document.ScheduleOverlay
import com.connor.notes.ui.document.headlineItemIndex
import com.connor.notes.ui.document.orgColors
import kotlinx.coroutines.flow.MutableStateFlow

/** The Agenda tab. Two modes:
 *  - **List mode** (no selection): the whole screen is the task list, with a
 *    search bar to filter as you type. Tapping a task opens split mode.
 *  - **Split mode** (a task selected): the screen halves — the note reader on
 *    top (with maximize + close buttons in its header) and the task list on
 *    the bottom. Close returns to list mode.
 *
 *  Mirrors Emacs `org-todo-list` (every active TODO headline across the vault,
 *  except the `s/` saved-article dumps — see [AgendaViewModel]). */
@Composable
fun AgendaSplitScreen(
    app: NotesApp,
    /** Opens a note full-screen (pushes the document route, hiding the tab
     *  bar) — the maximize button in the reader-pane header. */
    onOpenNote: (path: String) -> Unit,
    /** Double tap on the reader pane's note body: open that note in edit
     *  mode with the caret at this source offset on this source line,
     *  keeping the tapped line at this screen Y (px; -1 unknown). Same
     *  contract as view mode's double-tap-to-edit. */
    onDoubleTapEditNote: (path: String, caret: Int, scrollLine: Int, anchorY: Int) -> Unit = { _, _, _, _ -> },
    /** Whether this tab is the currently-visible pager page. Drives the
     *  auto-refresh-on-open. */
    isActive: Boolean = true,
) {
    val vm: AgendaViewModel = viewModel(factory = AgendaViewModel.factory(app))
    val listState by vm.list.collectAsState()
    val docState by vm.doc.collectAsState()
    val prefs by app.preferences.flow.collectAsState(initial = PreferencesData())
    var query by remember { mutableStateOf("") }
    // A list-row swipe-left menu action (Schedule / Refile) whose source
    // document + section were loaded on demand by the view model.
    var entryAction by remember { mutableStateOf<EntryAction?>(null) }

    // Auto-refresh whenever the tab becomes active (and on sync/resume), so the
    // list is always fresh without a manual pull.
    LaunchedEffect(isActive) { if (isActive) vm.reload() }
    val syncReady by app.syncReady.collectAsState()
    val clockActive by app.clockActive.collectAsState()
    LaunchedEffect(isActive) { if (isActive) app.refreshClock() }
    val sync = if (syncReady) app.sync else null
    val snapshotFlow = remember(sync) { sync?.snapshot ?: MutableStateFlow(SyncSnapshot()) }
    val snapshot by snapshotFlow.collectAsState()
    LaunchedEffect(isActive, snapshot) { if (isActive) vm.reload() }
    LifecycleResumeEffect(Unit) { vm.reload(); onPauseOrDispose {} }

    val hasSelection = docState.path != null
    val filtered = remember(listState.entries, query) {
        val q = query.trim()
        if (q.isEmpty()) listState.entries
        else listState.entries.filter {
            it.title.contains(q, true) || it.sourceName.contains(q, true) ||
                it.keyword.contains(q, true) || it.sourcePath.contains(q, true)
        }
    }

    // Paint the surface explicitly: the activity's window background is white
    // (see values/themes.xml), so any unpainted region would flash white in
    // dark mode — this guarantees the pane matches the note viewer.
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        AgendaHeader(
            count = listState.entries.size,
            loading = listState.loading,
            onRefresh = { vm.reload() },
        )
        if (!hasSelection) {
            // ---- List mode: full-screen task list + search ----
            AgendaSearchField(query = query, onQueryChange = { query = it })
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AgendaListPane(
                    entries = filtered,
                    selectedPath = null,
                    selectedId = null,
                    loading = listState.loading,
                    emptyMessage = if (query.isNotBlank())
                        "No tasks match \"${query.trim()}\"." else "No TODO items.\nAdd a TODO headline to any note.",
                    onSelect = { vm.select(it) },
                    onCycle = { vm.cycleEntry(it) },
                    onSchedule = { e -> vm.loadEntrySection(e) { doc, sec -> entryAction = EntryAction(e.sourcePath, doc, sec, schedule = true) } },
                    onRefile = { e -> vm.loadEntrySection(e) { doc, sec -> entryAction = EntryAction(e.sourcePath, doc, sec, schedule = false) } },
                    onClock = { e -> vm.clockEntry(e) },
                    clockActive = clockActive,
                )
            }
        } else {
            // ---- Split mode: reader on top, list on bottom ----
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AgendaReaderPane(
                    docState = docState,
                    prefs = prefs,
                    vm = vm,
                    onOpenNote = onOpenNote,
                    onDoubleTapEditNote = onDoubleTapEditNote,
                    onClose = { vm.clearSelection() },
                    readerClockActive = clockActive,
                    app = app,
                )
            }
            HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AgendaListPane(
                    entries = listState.entries,
                    selectedPath = docState.path,
                    selectedId = docState.selectedId,
                    loading = false,
                    emptyMessage = "No TODO items.",
                    onSelect = { vm.select(it) },
                    onCycle = { vm.cycleEntry(it) },
                    onSchedule = { e -> vm.loadEntrySection(e) { doc, sec -> entryAction = EntryAction(e.sourcePath, doc, sec, schedule = true) } },
                    onRefile = { e -> vm.loadEntrySection(e) { doc, sec -> entryAction = EntryAction(e.sourcePath, doc, sec, schedule = false) } },
                    onClock = { e -> vm.clockEntry(e) },
                    clockActive = clockActive,
                )
            }
        }
        clockActive?.let { act ->
            com.connor.notes.ui.document.ClockBottomStrip(act) {
                app.pendingClockFocus = act
                onOpenNote(act.path)
            }
        }
        entryAction?.let { action ->
            if (action.schedule) {
                ScheduleOverlay(
                    section = action.section,
                    onInsert = { scheduled, deadline ->
                        entryAction = null
                        // Applied asynchronously ([AgendaViewModel.applySchedule]);
                        // a refusal is toasted, so the overlay never stays up.
                        vm.applySchedule(action.path, action.doc, action.section, scheduled, deadline)
                        null
                    },
                    onDismiss = { entryAction = null },
                )
            } else {
                RefilePicker(
                    doc = action.doc,
                    moving = action.section,
                    onPick = { destination ->
                        entryAction = null
                        vm.refileHeading(action.path, action.doc, action.section, destination)
                    },
                    onDismiss = { entryAction = null },
                )
            }
        }
    }
}

/** A loaded list-row menu target: [doc]/[section] of the task at [path]. */
private data class EntryAction(
    val path: String,
    val doc: OrgDocument,
    val section: OrgSection,
    val schedule: Boolean,
)

@Composable
private fun AgendaHeader(count: Int, loading: Boolean, onRefresh: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        ) {
            Text("Agenda", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Text(
                if (loading) "…" else "$count",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(end = 4.dp),
            )
            IconButton(onClick = onRefresh) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh agenda")
            }
        }
    }
}

@Composable
private fun AgendaSearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        placeholder = { Text("Filter tasks") },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Filled.Close, contentDescription = "Clear")
                }
            }
        },
        singleLine = true,
    )
}

@Composable
private fun AgendaReaderPane(
    docState: AgendaDocState,
    prefs: PreferencesData,
    vm: AgendaViewModel,
    onOpenNote: (path: String) -> Unit,
    onDoubleTapEditNote: (path: String, caret: Int, scrollLine: Int, anchorY: Int) -> Unit = { _, _, _, _ -> },
    onClose: () -> Unit,
    readerClockActive: com.connor.notes.org.OrgClock.Active? = null,
    app: com.connor.notes.NotesApp? = null,
) {
    // One scroll position per open note; resets when the note changes.
    val listState: LazyListState = rememberSaveable(docState.path, saver = LazyListState.Saver) {
        LazyListState()
    }
    var imageViewer by remember(docState.path) { mutableStateOf<String?>(null) }
    var scheduleFor by remember(docState.path) { mutableStateOf<OrgSection?>(null) }
    var refileMoving by remember(docState.path) { mutableStateOf<OrgSection?>(null) }
    val settings = remember(prefs) {
        OrgRenderSettings(
            textScale = prefs.textScale.toFloat(),
            readerMode = prefs.readerMode,
            remoteImages = prefs.remoteImagesPolicy != Policy.Deny,
            fontFamily = prefs.fontFamily,
            lineSpacing = prefs.lineSpacing.toFloat(),
        )
    }
    // Scroll the reader to the tapped headline once its doc is loaded.
    LaunchedEffect(docState.scrollToLine, docState.doc) {
        val line = docState.scrollToLine ?: return@LaunchedEffect
        val doc = docState.doc ?: return@LaunchedEffect
        val idx = headlineItemIndex(doc, docState.lineFor, line)
        if (idx >= 0) listState.scrollToItem(idx)
        vm.consumeScrollTarget()
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        ReaderHeader(docState = docState, onOpenNote = onOpenNote, onClose = onClose)
        val readerLocalClock = docState.doc?.let { d -> d.allSections().firstOrNull { com.connor.notes.org.OrgClock.headlineHasOpenClock(it.headline) } }
        val readerLocalEntry = readerLocalClock?.let { sec -> com.connor.notes.org.OrgClock.entriesOf(sec).firstOrNull { it.isOpen } }
        if (readerLocalClock != null && readerLocalEntry != null && docState.path != null) {
            com.connor.notes.ui.document.ClockTopBar(
                active = com.connor.notes.org.OrgClock.Active(docState.path!!, readerLocalClock.headline?.toPlainText() ?: "", readerLocalEntry.start, readerLocalEntry.line, readerLocalClock.sourceLine + 1),
                onClockOut = { vm.clockToggle(docState.path!!, docState.doc!!, readerLocalClock) },
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                docState.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                docState.error != null -> Text(
                    "Error: ${docState.error}",
                    Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.error,
                )
                docState.doc != null -> OrgDocumentView(
                    doc = docState.doc!!,
                    settings = settings,
                    searchQuery = null,
                    filter = FilterData(),
                    onToggleSection = { vm.toggleSection(it) },
                    onLongPressSection = {},
                    onLinkTap = {},
                    onCheckboxToggle = {},
                    onImageTap = { imageViewer = it },
                    // Same heading swipes as view mode (right cycles TODO,
                    // left opens the heading menu). The home tabs no longer
                    // take horizontal swipes, so nothing competes for them.
                    onCycleTodo = { vm.cycleTodo(it) },
                    onSchedule = { scheduleFor = it },
                    onRefile = { refileMoving = it },
                    onClock = { sec -> docState.path?.let { pth -> vm.clockToggle(pth, docState.doc!!, sec) } },
                    clockStateFor = { sec -> when { com.connor.notes.org.OrgClock.headlineHasOpenClock(sec.headline) -> com.connor.notes.ui.document.ClockMenuState.ClockOut; readerClockActive != null -> com.connor.notes.ui.document.ClockMenuState.Elsewhere; else -> com.connor.notes.ui.document.ClockMenuState.CanClockIn } },
                    revision = docState.revision,
                    listState = listState,
                    // Double-tap-to-edit, reusing OrgDocumentView's own
                    // tap->source-offset mapping against the pane's raw
                    // source text, exactly as view mode does. A double tap
                    // is consumed by that mapping, so it never also fires
                    // the single-tap or heading-swipe behaviors.
                    sourceText = docState.sourceText,
                    onDoubleTapEdit = { caret, anchorY ->
                        val path = docState.path
                        if (path != null && docState.sourceText.isNotEmpty()) {
                            val line = com.connor.notes.org.sourceLineAtChar(docState.sourceText, caret)
                            onDoubleTapEditNote(path, caret, line, anchorY)
                        }
                    },
                )
            }
        }
    }
    scheduleFor?.let { section ->
        val path = docState.path
        val doc = docState.doc
        if (path != null && doc != null) {
            ScheduleOverlay(
                section = section,
                onInsert = { scheduled, deadline ->
                    scheduleFor = null
                    vm.applySchedule(path, doc, section, scheduled, deadline)
                    null
                },
                onDismiss = { scheduleFor = null },
            )
        }
    }
    refileMoving?.let { moving ->
        val path = docState.path
        val doc = docState.doc
        if (path != null && doc != null) {
            RefilePicker(
                doc = doc,
                moving = moving,
                onPick = { destination ->
                    refileMoving = null
                    vm.refileHeading(path, doc, moving, destination)
                },
                onDismiss = { refileMoving = null },
            )
        }
    }
    // After the pane's own back handling so the overlay's BackHandler wins.
    imageViewer?.let { ImageViewerOverlay(it) { imageViewer = null } }
    }
}

@Composable
private fun ReaderHeader(
    docState: AgendaDocState,
    onOpenNote: (path: String) -> Unit,
    onClose: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
                .padding(horizontal = 4.dp),
        ) {
            // Close: drop the split, return to the full-screen task list.
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Filled.Close, contentDescription = "Close split", modifier = Modifier.size(18.dp))
            }
            Text(
                docState.path ?: "—",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (docState.path != null) {
                IconButton(onClick = { onOpenNote(docState.path) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.OpenInFull, contentDescription = "Open full screen", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun AgendaListPane(
    entries: List<TodoEntry>,
    selectedPath: String?,
    selectedId: HeadlineId?,
    loading: Boolean,
    emptyMessage: String,
    onSelect: (TodoEntry) -> Unit,
    onCycle: (TodoEntry) -> Unit,
    onSchedule: (TodoEntry) -> Unit,
    onRefile: (TodoEntry) -> Unit,
    onClock: (TodoEntry) -> Unit = {},
    clockActive: com.connor.notes.org.OrgClock.Active? = null,
) {
    when {
        entries.isEmpty() && loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
        entries.isEmpty() -> EmptyHint(emptyMessage)
        else -> {
            val colors = orgColors()
            // Rows are keyed by (note, headline id), never by line: an edit
            // shifts the other tasks' lines until the re-scan, and a line key
            // would rebuild every row under the finger mid-gesture.
            LazyColumn(Modifier.fillMaxSize()) {
                items(entries, key = { it.sourcePath to it.id }) { entry ->
                    val selected = entry.sourcePath == selectedPath && entry.id == selectedId
                    TodoRow(
                        entry = entry,
                        selected = selected,
                        todoColor = colors.todoColor,
                        dateColor = colors.dateColor,
                        onClick = { onSelect(entry) },
                        onCycle = { onCycle(entry) },
                        onSchedule = { onSchedule(entry) },
                        onRefile = { onRefile(entry) },
                        onClock = { onClock(entry) },
                        clockLabel = when { clockActive == null -> "Clock in"; clockActive.path == entry.sourcePath && clockActive.title == entry.title -> "Clock out"; else -> "Clocked in elsewhere" },
                        clockEnabled = clockActive == null || (clockActive.path == entry.sourcePath && clockActive.title == entry.title),
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                item { Spacer(Modifier.size(72.dp)) }
            }
        }
    }
}

@Composable
private fun TodoRow(
    entry: TodoEntry,
    selected: Boolean,
    todoColor: Color,
    dateColor: Color,
    onClick: () -> Unit,
    onCycle: () -> Unit,
    onSchedule: () -> Unit,
    onRefile: () -> Unit,
    onClock: () -> Unit = {},
    clockLabel: String = "Clock in",
    clockEnabled: Boolean = true,
) {
    // The selected row's highlight: ListItem paints its own container over
    // anything in its modifier, so it goes in its colors, not a background
    // (it had been invisible since v113). surfaceVariant, the reader
    // header's tone: this theme's secondaryContainer is #1B5E20, and the
    // title is onSurface.
    val container = if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent
  HeadingSwipeRow(
    isDone = false,
    onCycleTodo = onCycle,
    onSchedule = onSchedule,
    onRefile = onRefile,
    onClock = onClock,
    clockLabel = clockLabel,
    clockEnabled = clockEnabled,
    resetKey = Triple(entry.sourcePath, entry.id, entry.keyword),
  ) { swipeModifier ->
    ListItem(
        headlineContent = {
            Text(
                buildString {
                    entry.priority?.let { append("[#$it] ") }
                    append(entry.title)
                },
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Column {
                Text(
                    entry.sourceName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sched = entry.scheduled?.raw
                val dead = entry.deadline?.raw
                if (sched != null || dead != null) {
                    val parts = buildList {
                        if (dead != null) add("Due $dead")
                        if (sched != null) add("Sched $sched")
                    }
                    Text(
                        parts.joinToString("  ·  "),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (dead != null) MaterialTheme.colorScheme.error else dateColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        leadingContent = { KeywordChip(entry.keyword, todoColor) },
        colors = ListItemDefaults.colors(containerColor = container),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .then(swipeModifier),
    )
  }
}

@Composable
private fun KeywordChip(keyword: String, color: Color) {
    Surface(
        color = color,
        contentColor = Color.White,
        shape = RoundedCornerShape(4.dp),
        modifier = Modifier.widthIn(min = 44.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(keyword, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun EmptyHint(message: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.Center)
    }
}
