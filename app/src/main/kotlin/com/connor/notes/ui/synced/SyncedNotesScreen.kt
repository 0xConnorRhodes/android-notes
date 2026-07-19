package com.connor.notes.ui.synced

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.connor.notes.NotesApp
import com.connor.notes.sync.CouchSync
import com.connor.notes.sync.NoteEntry
import com.connor.notes.sync.SyncStatus
import com.connor.notes.ui.QuickActions
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The app home: the list of CouchDB-synced notes (the same `notes` database
 *  the Flutter the original app, the `notes` app, and the daemon replicate). Shows live
 *  sync status, lets the user refresh, open a note, or create a new one. This
 *  is the launch screen — the whole app is oriented around synced notes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncedNotesScreen(
    app: NotesApp,
    autoCreate: Boolean = false,
    onOpenNote: (path: String) -> Unit,
    onOpenAgenda: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sync = app.sync
    var menuOpen by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var createTriggered by remember { mutableStateOf(false) }

    // Launcher quick-action "New note" → pop the create dialog once.
    LaunchedEffect(autoCreate) {
        if (autoCreate && !createTriggered) { createTriggered = true; showCreate = true }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Notes") },
                actions = {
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
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showCreate = true }) {
                Icon(Icons.Filled.Add, contentDescription = "New note")
            }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (sync == null) {
                Text(
                    "Sync engine starting…",
                    modifier = Modifier.padding(24.dp),
                    color = MaterialTheme.colorScheme.outline,
                )
            } else {
                SyncedContent(sync = sync, onOpenNote = onOpenNote)
            }
        }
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
                        onOpenNote(rel)
                    } else {
                        Toast.makeText(context, "Sync not ready, try again", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }
}

@Composable
private fun SyncedContent(sync: CouchSync, onOpenNote: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot by sync.snapshot.collectAsState()
    val notes = remember { mutableStateListOf<NoteEntry>() }
    var lastTopPath by remember { mutableStateOf<String?>(null) }
    val df = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }

    LaunchedEffect(snapshot) {
        // Re-list whenever a sync cycle completes (the snapshot bumps on every
        // pull/push), so the list reflects the latest on-disk state.
        notes.clear()
        notes.addAll(sync.listNotes())
        // Refresh the launcher "top note" quick-action only when the top note
        // actually changes (not on every snapshot bump).
        val top = notes.firstOrNull()?.path
        if (top != lastTopPath) {
            lastTopPath = top
            runCatching { QuickActions.publish(context) }
        }
    }

    SyncStatusRow(snapshot.status, snapshot.noteCount, snapshot.pendingPushes, snapshot.lastError)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        IconButton(onClick = { scope.launch { sync.pullOnce() } }) {
            Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
        }
    }
    HorizontalDivider()
    if (notes.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "No synced notes yet.",
                color = MaterialTheme.colorScheme.outline,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Tap + to create one.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    } else {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(notes, key = { it.path }) { entry ->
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
                        .clickable { onOpenNote(entry.path) },
                )
            }
        }
    }
}

@Composable
private fun SyncStatusRow(status: SyncStatus, noteCount: Int, pending: Int, error: String?) {
    val color = when (status) {
        SyncStatus.idle -> MaterialTheme.colorScheme.outline
        SyncStatus.syncing -> MaterialTheme.colorScheme.primary
        SyncStatus.error, SyncStatus.offline -> MaterialTheme.colorScheme.error
    }
    val label = when (status) {
        SyncStatus.idle -> "Up to date"
        SyncStatus.syncing -> "Syncing…"
        SyncStatus.error -> "Sync error"
        SyncStatus.offline -> "Offline"
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = color)
        Column(horizontalAlignment = Alignment.End) {
            Text("$noteCount notes", style = MaterialTheme.typography.bodySmall)
            if (pending > 0) Text("$pending pending", style = MaterialTheme.typography.bodySmall, color = color)
            // Only surface the detail for genuine server errors — "Offline" is
            // already conveyed by the label, and idle/syncing never carry one
            // (the engine clears stale errors on recovery).
            if (status == SyncStatus.error && !error.isNullOrEmpty()) {
                Text(error, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1)
            }
        }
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
