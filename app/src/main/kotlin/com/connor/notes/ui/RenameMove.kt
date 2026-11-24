package com.connor.notes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.connor.notes.NotesApp
import com.connor.notes.sync.NoteRenameMove
import com.connor.notes.sync.notesWriter
import kotlinx.coroutines.launch

/** Shared rename/move surfaces — one implementation so the two entry points
 *  (long-press in the files list; the open note's overflow menu) stay in
 *  lockstep. Rename touches the file name only (the `.org` suffix is fixed,
 *  rendered outside the editable field); the move picker is one flat list of
 *  every folder by full path. Conflicts block with an error and change
 *  nothing. */

/** Result of a rename/move op: [Ok] carries the outcome for the confirmation;
 *  [Blocked] is the raw conflict/validation message (nothing was written). */
sealed interface RenameMoveResult {
    data class Ok(val outcome: NoteRenameMove.Outcome) : RenameMoveResult
    data class Blocked(val message: String) : RenameMoveResult
}

/** Run the op against the app's notes store. Safe without a sync engine (e2e
 *  opt-out / cold start): degrades to plain local writes. */
suspend fun performRenameMove(
    app: NotesApp,
    oldPath: String,
    newPath: String,
): RenameMoveResult {
    val sync = app.sync
    return try {
        val outcome = if (sync != null) {
            sync.renameMoveNote(oldPath, newPath)
        } else {
            NoteRenameMove.execute(
                notesDir = app.notesDir,
                oldPath = oldPath,
                newPathRaw = newPath,
                writeNote = notesWriter(app.notesDir, null),
            )
        }
        app.appScope.launch { app.preferences.recordNoteOpened(outcome.newPath) }
        // A rename/move retargets existing alarms (old path must not fire;
        // the note content didn't change but the path in every alarm did).
        com.connor.notes.notifications.AgendaAlarms.refreshSoon()
        RenameMoveResult.Ok(outcome)
    } catch (e: NoteRenameMove.Blocked) {
        RenameMoveResult.Blocked(e.message ?: "Rename/move blocked")
    }
}

/** Post-op confirmation text: names what changed and reflects that references
 *  (org file links + plain-text mentions) in other notes were updated. */
fun renameMoveConfirmation(outcome: NoteRenameMove.Outcome): String {
    val action = if (outcome.sameFolder) "Renamed" else "Moved"
    val target = if (outcome.sameFolder) {
        NoteRenameMove.baseOf(outcome.newPath)
    } else {
        val folder = NoteRenameMove.dirOf(outcome.newPath)
        if (folder.isEmpty()) "the root folder" else folder
    }
    val n = outcome.updatedNotes.size
    val refs = when {
        n == 0 -> "no other note referenced it"
        n == 1 -> "updated references in 1 other note"
        else -> "updated references in $n other notes"
    }
    return "$action to $target — $refs"
}

/** Rename dialog: the current file name prefilled WITHOUT the extension; the
 *  `.org` suffix is fixed and rendered outside the editable field. Executes on
 *  confirm; a conflict keeps the dialog open with the raw error. Calls
 *  [onDone] with the outcome on success, null on dismiss. */
@Composable
fun RenameDialog(
    initialPath: String,
    onExecute: suspend (newPath: String) -> RenameMoveResult,
    onDone: (NoteRenameMove.Outcome?) -> Unit,
) {
    val dir = NoteRenameMove.dirOf(initialPath)
    var name by remember { mutableStateOf(NoteRenameMove.baseOf(initialPath).removeSuffix(".org")) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun buildPath(): String {
        val base = name.trim()
        val withExt = if (base.endsWith(".org")) base else "$base.org"
        return if (dir.isEmpty()) withExt else "$dir/$withExt"
    }
    val liveError = if (name.isNotBlank() && name.trim().contains('/')) {
        "A file name cannot contain '/'"
    } else null
    val shownError = error ?: liveError
    val valid = name.isNotBlank() && !name.trim().contains('/') && !busy

    AlertDialog(
        onDismissRequest = { if (!busy) onDone(null) },
        title = { Text("Rename note") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("File name") },
                    suffix = { Text(".org") },
                    isError = shownError != null,
                    supportingText = shownError?.let { { Text(it) } },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
                Text(
                    "Only the file name changes — the note's contents stay untouched. " +
                        "Links and mentions in other notes are updated.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        when (val r = onExecute(buildPath())) {
                            is RenameMoveResult.Ok -> onDone(r.outcome)
                            is RenameMoveResult.Blocked -> {
                                error = r.message
                                busy = false
                            }
                        }
                    }
                },
            ) { Text("Rename") }
        },
        dismissButton = {
            TextButton(onClick = { if (!busy) onDone(null) }) { Text("Cancel") }
        },
    )
}

/** Move picker: one flat, searchable list of every folder in the notes tree by
 *  full path (root first). Tapping a folder moves immediately; the note's
 *  current folder is listed but not pickable. Calls [onDone] with the outcome
 *  on success, null on dismiss. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MovePickerDialog(
    notePath: String,
    folders: List<String>,
    onExecute: suspend (newPath: String) -> RenameMoveResult,
    onDone: (NoteRenameMove.Outcome?) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val currentFolder = NoteRenameMove.dirOf(notePath)
    // Autofocus: the search field takes focus and the IME rises as soon as
    // the picker opens, so typing filters immediately — same pattern as
    // OrgEditor's autoFocus (requestFocus + SoftwareKeyboardController.show).
    // The picker is one shared composable, so both entry points (files-list
    // long-press and the open note's overflow menu) get identical behavior.
    val searchFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        runCatching { searchFocus.requestFocus() }
        keyboard?.show()
    }

    val shown = remember(folders, query) {
        if (query.isBlank()) folders
        else folders.filter { it.contains(query.trim(), ignoreCase = true) }
    }

    fun moveTo(folder: String) {
        val base = NoteRenameMove.baseOf(notePath)
        val newPath = if (folder.isEmpty()) base else "$folder/$base"
        busy = true
        error = null
        scope.launch {
            when (val r = onExecute(newPath)) {
                is RenameMoveResult.Ok -> onDone(r.outcome)
                is RenameMoveResult.Blocked -> {
                    error = r.message
                    busy = false
                }
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!busy) onDone(null) },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = {
                        Column {
                            Text("Move note", style = MaterialTheme.typography.titleMedium)
                            Text(
                                NoteRenameMove.baseOf(notePath),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { if (!busy) onDone(null) }) {
                            Icon(Icons.Filled.Close, contentDescription = "Close move picker")
                        }
                    },
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .focusRequester(searchFocus),
                    placeholder = { Text("Search folders") },
                    singleLine = true,
                )
                error?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(shown, key = { it }) { folder ->
                        val isCurrent = folder == currentFolder
                        val enabled = !isCurrent && !busy
                        val support: (@Composable () -> Unit)? = when {
                            folder.isEmpty() -> { { Text("(top level)") } }
                            isCurrent -> { { Text("(current folder)") } }
                            else -> null
                        }
                        ListItem(
                            headlineContent = {
                                Text(
                                    if (folder.isEmpty()) "Root" else folder,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = support,
                            leadingContent = { Icon(Icons.Filled.Folder, null) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (enabled) Modifier else Modifier.alpha(0.38f))
                                .then(if (enabled) Modifier.clickable { moveTo(folder) } else Modifier),
                        )
                    }
                }
            }
        }
    }
}
