package com.connor.notes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.connor.notes.NotesApp
import com.connor.notes.data.PreferencesData
import com.connor.notes.sync.NoteEntry
import com.connor.notes.sync.listOrgFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Full-screen "switch note" overlay: pull down at the top of a note (or a
 *  narrowed section) and this slides over the current screen so you can type
 *  to search every synced note by path and jump straight to one — the same
 *  matching/sorting as the files screen's search, reachable from wherever you
 *  are reading. Tapping a result records the open (so recency sorts update)
 *  and hands the path to [onOpenNote]; back / the arrow dismisses and returns
 *  to exactly where you were.
 *
 *  One back dismisses this overlay AND the keyboard together: the system
 *  consumes a back press while the IME is up just to hide the keyboard, so
 *  the [BackHandler] below never sees that press. The overlay therefore
 *  also dismisses when the IME it raised disappears (see below). This
 *  overlay only ever opens over a note (viewer, editor, narrow); the home
 *  list's inline search is a separate composable in SyncedNotesScreen and
 *  keeps the two-back behavior (first back hides the keyboard only).
 *
 *  The note list is read straight off disk ([listOrgFiles]) so the overlay is
 *  instant and works offline; the files screen's search stays where it is —
 *  this is its overlay twin for note views. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteSearchOverlay(
    app: NotesApp,
    onOpenNote: (String) -> Unit,
    onCreateNote: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()  // IME-search action + entry animation only
    var query by remember { mutableStateOf("") }
    val notes = remember { mutableStateListOf<NoteEntry>() }
    val df = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    val searchFocus = remember { FocusRequester() }

    // Entry animation only — dismiss is instant so back feels snappy (same
    // convention as ImageViewerOverlay).
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        launch { enter.animateTo(1f, tween(180, easing = FastOutSlowInEasing)) }
        runCatching { searchFocus.requestFocus() }
        val listed = withContext(Dispatchers.IO) { listOrgFiles(app.notesDir) }
        notes.clear(); notes.addAll(listed)
    }

    // Composed after the host screen's own back handling, so this wins while
    // the overlay is up: gesture back closes the search, not the note.
    BackHandler { onDismiss() }

    // One-back dismiss, IME half: while the keyboard is up, a back press is
    // swallowed by the IME to hide it and never reaches the BackHandler.
    // So once the keyboard this overlay raised has been seen, its going
    // away IS the back press: dismiss the overlay with it. (A back press
    // with the keyboard already down reaches the BackHandler above.)
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var imeSeen by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        if (imeVisible) imeSeen = true
        else if (imeSeen) onDismiss()
    }

    // Recency timestamps (path -> epoch millis) drive the default sort, same
    // as the files screen.
    val prefs by app.preferences.flow.collectAsState(initial = PreferencesData())
    val lastOpened = prefs.lastOpened

    val q = query.trim()
    // Computed directly (NOT remember(notes…) — the SnapshotStateList instance
    // never changes identity, so a remember keyed on it would keep the
    // pre-load empty list forever). A plain read invalidates properly when
    // the async disk load fills `notes`.
    val matches: List<NoteEntry> = run {
        val base = if (q.isEmpty()) notes.asSequence()
        else notes.asSequence().filter { it.path.contains(q, ignoreCase = true) }
        base.sortedByDescending { lastOpened[it.path] ?: it.modified }.toList()
    }

    val createFromSearch: () -> Unit = {
        val candidate = candidateFilename(query)
        if (candidate.isNotEmpty()) {
            scope.launch {
                createNoteFromSearch(app, candidate)
                onCreateNote(candidate)
            }
        }
    }

    val open: (String) -> Unit = { path ->
        // Record the open on the app scope, NOT this composable's scope:
        // onOpenNote navigates immediately, which disposes the overlay and
        // cancels rememberCoroutineScope — a DataStore write in flight there
        // gets dropped and the recency sort never sees the open.
        app.appScope.launch { app.preferences.recordNoteOpened(path) }
        onOpenNote(path)
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 8.dp,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = enter.value
                translationY = (1f - enter.value) * 48.dp.toPx()
            },
    ) {
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search")
                    }
                },
                title = {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().focusRequester(searchFocus),
                        placeholder = { Text("Search notes") },
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SearchCreateButton(query, notes.map { it.path }, createFromSearch)
                                if (query.isNotEmpty()) {
                                    IconButton(onClick = { query = "" }) {
                                        Icon(Icons.Filled.Close, contentDescription = "Clear")
                                    }
                                }
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = { matches.firstOrNull()?.let { open(it.path) } },
                        ),
                    )
                },
            )
            when {
                matches.isEmpty() && notes.isEmpty() && !showCreateFromSearch(q, notes.map { it.path }) -> OverlayHint("No synced notes yet.")
                matches.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("No notes match \"${q}\".", color = MaterialTheme.colorScheme.outline)
                        if (showCreateFromSearch(q, notes.map { it.path })) {
                            Spacer(Modifier.height(16.dp))
                            SearchCreateRow(q, createFromSearch)
                        }
                    }
                }
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(matches, key = { it.path }) { entry ->
                        NoteRow(entry, df, open)
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayHint(msg: String) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(msg, color = MaterialTheme.colorScheme.outline)
    }
}

/** One note row in a list: file icon, display name, "path · modified". Shared
 *  by the files screen and the note-search overlay so both stay in lockstep.
 *
 *  When [onRename]/[onMove] are non-null (files screen), a long-press opens a
 *  context menu with Rename and Move; the overlay stays tap-only. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun NoteRow(
    entry: NoteEntry,
    df: SimpleDateFormat,
    onOpenNote: (String) -> Unit,
    onRename: ((String) -> Unit)? = null,
    onMove: ((String) -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        ListItem(
            headlineContent = {
                Text(entry.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            supportingContent = {
                Text(
                    entry.path + " · " + df.format(Date(entry.modified)),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingContent = { Icon(Icons.Filled.Description, null) },
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onRename != null || onMove != null) {
                        Modifier.combinedClickable(
                            onClick = { onOpenNote(entry.path) },
                            onLongClick = { menuOpen = true },
                        )
                    } else {
                        Modifier.clickable { onOpenNote(entry.path) }
                    }
                ),
        )
        if (onRename != null || onMove != null) {
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Rename") },
                    leadingIcon = { Icon(Icons.Filled.DriveFileRenameOutline, null) },
                    onClick = { menuOpen = false; onRename?.invoke(entry.path) },
                )
                DropdownMenuItem(
                    text = { Text("Move") },
                    leadingIcon = { Icon(Icons.Filled.DriveFileMove, null) },
                    onClick = { menuOpen = false; onMove?.invoke(entry.path) },
                )
            }
        }
    }
}
