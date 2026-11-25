package com.connor.notes.ui.synced

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.connor.notes.NotesApp
import com.connor.notes.data.PreferencesData
import com.connor.notes.sync.NoteEntry
import com.connor.notes.sync.SyncSnapshot
import com.connor.notes.sync.listOrgFiles
import com.connor.notes.ui.NoteRow
import com.connor.notes.ui.MovePickerDialog
import com.connor.notes.ui.PullSearchPill
import com.connor.notes.ui.QuickActions
import com.connor.notes.ui.RenameDialog
import com.connor.notes.ui.RenameMoveResult
import com.connor.notes.ui.performRenameMove
import com.connor.notes.ui.pullToSearch
import com.connor.notes.ui.renameMoveConfirmation
import com.connor.notes.ui.rememberPullToSearchState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/** The app home: the list of CouchDB-synced notes (the same `notes` database
 *  the Flutter the original app, the `notes` app, and the daemon replicate). Lets the user
 *  open a note, create a new one, or search/filter the list by filename. This
 *  is the launch screen — the whole app is oriented around synced notes.
 *
 *  The list is read straight off disk ([NotesApp.notesDir]) so it appears
 *  instantly on launch and survives offline restarts — it does NOT wait for
 *  the (async) sync engine to finish bootstrapping. Sync status / manual
 *  refresh are intentionally absent here (sync runs automatically in the
 *  background); the toolbar instead exposes a filename search, which is also
 *  triggered by pulling down at the top of the list.
 *
 *  The list is organised into folders derived from the note paths (e.g. a
 *  note at `s/mynote.org` lives in folder `s`). Folders are shown first,
 *  sorted alphabetically; tapping one navigates into it. Notes default to
 *  "most recently opened" order (falling back to file mtime for notes never
 *  opened from here). Searching matches the full relative path (so
 *  `s/mynote` finds `mynote.org` in the `s` folder) and is scoped to the
 *  currently selected folder's subtree. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncedNotesScreen(
    app: NotesApp,
    autoCreate: Boolean = false,
    onOpenNote: (path: String) -> Unit,
    /** Called after the in-app create dialog writes a brand-new empty note —
     *  opens the editor with autofocus (unlike [onOpenNote], which opens the
     *  document viewer). */
    onCreateAndEdit: (path: String) -> Unit,
    onOpenAgenda: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var createTriggered by remember { mutableStateOf(false) }
    // Which list is on screen: the folder path ("" = root, trailing '/') and,
    // when search is open, the query. These are the note-list stack. Opening
    // a note pushes another destination and disposes this one; `remember`
    // would rebuild the root list on the way back. `rememberSaveable` is
    // kept on this destination's back-stack entry, so Back returns to the
    // same folder or search results, and a further Back walks up that stack.
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var currentFolder by rememberSaveable { mutableStateOf("") }
    val searchFocus = remember { FocusRequester() }
    // Owned here (not inside NotesList) so the create-from-search FAB can
    // check the candidate filename against every existing note path.
    val notes = remember { mutableStateListOf<NoteEntry>() }

    // Launcher quick-action "New note" → pop the create dialog once.
    LaunchedEffect(autoCreate) {
        if (autoCreate && !createTriggered) { createTriggered = true; showCreate = true }
    }

    // Focus + raise the keyboard the moment search opens (button tap or pull).
    LaunchedEffect(searchOpen) {
        if (searchOpen) runCatching { searchFocus.requestFocus() }
    }

    // System back: pop out of search, then up one folder, before the app exits.
    BackHandler(enabled = searchOpen || currentFolder.isNotEmpty()) {
        when {
            searchOpen -> { searchOpen = false; query = "" }
            currentFolder.isNotEmpty() -> currentFolder = parentFolder(currentFolder)
        }
    }

    // Record every open so the list can re-sort by most-recently-opened; the
    // prefs flow is observed in [NotesList], so the row bubbles up on return.
    val openNote: (String) -> Unit = { path ->
        scope.launch { app.preferences.recordNoteOpened(path) }
        onOpenNote(path)
    }

    // Create-from-search: create a note named exactly after the query
    // (query + ".org", notes root) through the same create path and
    // initial content as the existing new-note flow, then open it in
    // the editor. Shared by the in-field "+" button and the
    // no-results create row.
    val createFromSearch: () -> Unit = {
        val candidate = candidateFilename(query)
        if (candidate.isNotEmpty()) {
            scope.launch {
                withContext(Dispatchers.IO) {
                    val s = app.sync
                    if (s != null) {
                        s.createNote(candidate)
                    } else {
                        // Sync engine not ready (or e2e opt-out): same
                        // local fallback the old create FAB used.
                        val f = File(app.notesDir, candidate)
                        f.parentFile?.mkdirs()
                        if (!f.exists()) f.writeText("")
                        com.connor.notes.notifications.AgendaAlarms.refreshSoon()
                    }
                }
                onCreateAndEdit(candidate)
            }
        }
    }

    // Rename / move (long-press context menu on a note row): which note is
    // being operated on, the folder list for the move picker, and a counter
    // bumped after a successful op so the list re-reads from disk even without
    // a sync cycle to piggyback on (e2e opt-out runs have no engine).
    var renameTarget by remember { mutableStateOf<String?>(null) }
    var moveTarget by remember { mutableStateOf<String?>(null) }
    var moveFolders by remember { mutableStateOf<List<String>>(emptyList()) }
    var dataVersion by remember { mutableIntStateOf(0) }

    val executeRenameMove: suspend (oldPath: String, newPath: String) -> RenameMoveResult =
        { oldPath, newPath -> performRenameMove(app, oldPath, newPath) }

    fun openMovePicker(path: String) {
        scope.launch {
            val paths = withContext(Dispatchers.IO) { listOrgFiles(app.notesDir).map { it.path } }
            moveFolders = com.connor.notes.sync.NoteRenameMove.folders(paths)
            moveTarget = path
        }
    }

    fun confirmRenameMove(outcome: com.connor.notes.sync.NoteRenameMove.Outcome?) {
        if (outcome != null) {
            dataVersion++
            Toast.makeText(
                context,
                renameMoveConfirmation(outcome),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.statusBars,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (searchOpen) {
                        IconButton(onClick = { searchOpen = false; query = "" }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search")
                        }
                    } else if (currentFolder.isNotEmpty()) {
                        IconButton(onClick = { currentFolder = parentFolder(currentFolder) }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Up one folder")
                        }
                    }
                },
                title = {
                    if (searchOpen) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            modifier = Modifier.fillMaxWidth().focusRequester(searchFocus),
                            placeholder = { Text("Search notes") },
                            leadingIcon = { Icon(Icons.Filled.Search, null) },
                            trailingIcon = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (showCreateFromSearch(query, notes.map { it.path })) {
                                        IconButton(
                                            onClick = { createFromSearch() },
                                            modifier = Modifier.size(30.dp).clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary),
                                        ) {
                                            Icon(
                                                Icons.Filled.Add,
                                                contentDescription = "Create note",
                                                tint = Color.White,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                    if (query.isNotEmpty()) {
                                        IconButton(onClick = { query = "" }) {
                                            Icon(Icons.Filled.Close, contentDescription = "Clear")
                                        }
                                    }
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        )
                    } else {
                        val title = if (currentFolder.isEmpty()) "Notes"
                                    else currentFolder.removeSuffix("/").substringAfterLast('/')
                        Text(title)
                    }
                },
                actions = {
                    if (!searchOpen) {
                        IconButton(onClick = { searchOpen = true }) {
                            Icon(Icons.Filled.Search, contentDescription = "Search")
                        }
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "Menu")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("New note") },
                                leadingIcon = { Icon(Icons.Filled.Add, null) },
                                onClick = { menuOpen = false; showCreate = true },
                            )
                            DropdownMenuItem(
                                text = { Text("Agenda") },
                                leadingIcon = { Icon(Icons.Filled.DateRange, null) },
                                onClick = { menuOpen = false; onOpenAgenda() },
                            )
                            DropdownMenuItem(
                                text = { Text("Settings") },
                                leadingIcon = { Icon(Icons.Filled.Settings, null) },
                                onClick = { menuOpen = false; onOpenSettings() },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("About") },
                                leadingIcon = { Icon(Icons.Filled.Info, null) },
                                onClick = {
                                    menuOpen = false
                                    com.connor.notes.ui.AboutDialog.show(context)
                                },
                            )
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            // Keep the New-note FAB out of the way of the search field + IME.
            // While searching there is no FAB: create-from-search lives in
            // the search field itself (the "+" button) and, on the
            // no-results screen, in the create row under the empty text.
            if (!searchOpen) {
                FloatingActionButton(onClick = { showCreate = true }) {
                    Icon(Icons.Filled.Add, contentDescription = "New note")
                }
            }
        },
    ) { padding ->
        NotesList(
            app = app,
            notes = notes,
            query = if (searchOpen) query else "",
            currentFolder = currentFolder,
            onFolderChange = { currentFolder = it },
            onPullToSearch = { if (!searchOpen) searchOpen = true },
            onOpenNote = openNote,
            onRenameNote = { path -> renameTarget = path },
            onMoveNote = { path -> openMovePicker(path) },
            onCreateFromSearch = createFromSearch,
            dataVersion = dataVersion,
            modifier = Modifier.fillMaxSize().padding(padding),
        )
    }

    renameTarget?.let { path ->
        RenameDialog(
            initialPath = path,
            onExecute = { newPath -> executeRenameMove(path, newPath) },
            onDone = { outcome ->
                renameTarget = null
                confirmRenameMove(outcome)
            },
        )
    }
    if (moveTarget != null) {
        val target = moveTarget!!
        MovePickerDialog(
            notePath = target,
            folders = moveFolders,
            onExecute = { targetPath -> executeRenameMove(target, targetPath) },
            onDone = { outcome ->
                moveTarget = null
                confirmRenameMove(outcome)
            },
        )
    }

    if (showCreate) {
        CreateNoteDialog(
            onDismiss = { showCreate = false },
            onCreate = { name ->
                showCreate = false
                val rel = if (name.endsWith(".org")) name else "$name.org"
                scope.launch {
                    val s = app.sync
                    if (s != null) {
                        s.createNote(rel)
                        onCreateAndEdit(rel)
                    } else {
                        Toast.makeText(context, "Sync not ready, try again", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NotesList(
    app: NotesApp,
    notes: SnapshotStateList<NoteEntry>,
    query: String,
    currentFolder: String,
    onFolderChange: (String) -> Unit,
    onPullToSearch: () -> Unit,
    onOpenNote: (String) -> Unit,
    onRenameNote: (String) -> Unit,
    onMoveNote: (String) -> Unit,
    onCreateFromSearch: () -> Unit,
    dataVersion: Int,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var lastTopPath by remember { mutableStateOf<String?>(null) }
    val df = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }

    // Last-opened timestamps (path -> epoch millis) drive the default sort.
    val prefs by app.preferences.flow.collectAsState(initial = PreferencesData())
    val lastOpened = prefs.lastOpened

    // Observe sync attachment so the list recomposes once the engine is ready
    // (app.sync is a plain var — reading it alone wouldn't trigger it).
    val syncReady by app.syncReady.collectAsState()
    val sync = if (syncReady) app.sync else null
    val snapshotFlow = remember(sync) {
        sync?.snapshot ?: kotlinx.coroutines.flow.MutableStateFlow(SyncSnapshot())
    }
    val snapshot by snapshotFlow.collectAsState()

    suspend fun reload() {
        val listed = withContext(Dispatchers.IO) { listOrgFiles(app.notesDir) }
        notes.clear(); notes.addAll(listed)
        val top = listed.firstOrNull()?.path
        if (top != lastTopPath) {
            lastTopPath = top
            runCatching { QuickActions.publish(app) }
        }
    }

    // Initial disk read + refresh whenever a sync cycle completes, on resume,
    // and after a local rename/move ([dataVersion] bumps even when no sync
    // engine is attached, e.g. under the e2e opt-out).
    LaunchedEffect(Unit) { reload() }
    LaunchedEffect(snapshot) { reload() }
    LaunchedEffect(dataVersion) { if (dataVersion > 0) reload() }
    LifecycleResumeEffect(Unit) {
        scope.launch { reload() }
        onPauseOrDispose {}
    }

    val q = query.trim()
    val searching = q.isNotEmpty()

    // Searching: match the full relative path (so "s/mynote" finds
    // "s/mynote.org"), scoped to the current folder's subtree. Notes only —
    // folders are hidden while searching.
    val searchMatches: List<NoteEntry> = if (searching) {
        subtreeNotes(notes, currentFolder)
            .filter { it.path.contains(q, ignoreCase = true) }
            .sortedByDescending { lastOpened[it.path] ?: it.modified }
    } else emptyList()

    // Browsing: folders first (alphabetical), then the notes that live directly
    // in this folder (most-recently-opened, falling back to mtime).
    val folders: List<String> = if (!searching) childFolders(notes, currentFolder) else emptyList()
    val hereNotes: List<NoteEntry> = if (!searching) {
        directNotes(notes, currentFolder)
            .sortedByDescending { lastOpened[it.path] ?: it.modified }
    } else emptyList()

    // Pulling down at the top of the list opens the search field — same
    // gesture + search-pill affordance as the note views (ui/PullToSearch).
    val pullSearch = rememberPullToSearchState { onPullToSearch() }
    Box(modifier.pullToSearch(pullSearch)) {
        // Content follows the pull (with resistance) so the pill sits in the
        // opened gap instead of over rows.
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                translationY = pullSearch.fraction * 64.dp.toPx()
            },
        ) {
            if ((searching && searchMatches.isEmpty()) ||
                (!searching && folders.isEmpty() && hereNotes.isEmpty())
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val msg = when {
                        notes.isEmpty() -> "No synced notes yet."
                        searching -> "No notes match \"${q}\"."
                        else -> "This folder is empty."
                    }
                    Text(msg, color = MaterialTheme.colorScheme.outline)
                    if (searching && showCreateFromSearch(q, notes.map { it.path })) {
                        Spacer(Modifier.height(16.dp))
                        Row(
                            modifier = Modifier.clickable { onCreateFromSearch() }.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Filled.Add, null, tint = MaterialTheme.colorScheme.primary)
                            Text(
                                "Create note \"${q}\"",
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                    if (notes.isEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Tap + to create one.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    if (searching) {
                        items(searchMatches, key = { it.path }) { entry ->
                            NoteRow(entry, df, onOpenNote)
                        }
                    } else {
                        items(folders, key = { "dir:$it" }) { folder ->
                            val count = notes.count { it.path.startsWith("$folder/") }
                            ListItem(
                                headlineContent = {
                                    Text(
                                        folder.substringAfterLast('/'),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        "$count note" + if (count == 1) "" else "s",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                },
                                leadingContent = { Icon(Icons.Filled.Folder, null) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onFolderChange("$folder/") },
                            )
                        }
                        items(hereNotes, key = { it.path }) { entry ->
                            NoteRow(entry, df, onOpenNote, onRename = onRenameNote, onMove = onMoveNote)
                        }
                    }
                }
            }
        }
        PullSearchPill(pullSearch, Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun CreateNoteDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create note") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("File name") },
                singleLine = true,
            )
        },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank()) onCreate(name) }) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---- folder/path helpers (pure) ------------------------------------------------

/** Folder paths ([currentFolder] up one level), with a trailing '/'. "" = root. */
private fun parentFolder(folder: String): String {
    val trimmed = folder.removeSuffix("/")
    if (trimmed.isEmpty()) return ""
    val up = trimmed.substringBeforeLast('/', "")
    return if (up.isEmpty()) "" else "$up/"
}

/** Direct subfolder names (no trailing slash) immediately under [currentFolder]. */
private fun childFolders(entries: List<NoteEntry>, currentFolder: String): List<String> {
    val prefix = currentFolder
    val seen = LinkedHashSet<String>()
    for (e in entries) {
        if (!e.path.startsWith(prefix)) continue
        val rest = e.path.removePrefix(prefix)
        val slash = rest.indexOf('/')
        if (slash >= 0) seen += prefix + rest.substring(0, slash)
    }
    return seen.sortedBy { it.substringAfterLast('/').lowercase(Locale.getDefault()) }
}

/** Notes that live directly inside [currentFolder] (no deeper '/' after it). */
private fun directNotes(entries: List<NoteEntry>, currentFolder: String): List<NoteEntry> {
    return entries.filter { e ->
        e.path.startsWith(currentFolder) && !e.path.removePrefix(currentFolder).contains('/')
    }
}

/** Every note anywhere under [currentFolder]'s subtree (root → all notes). */
private fun subtreeNotes(entries: List<NoteEntry>, currentFolder: String): List<NoteEntry> {
    if (currentFolder.isEmpty()) return entries
    return entries.filter { it.path.startsWith(currentFolder) }
}
