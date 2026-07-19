package com.connor.notes.ui.synced

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.connor.notes.NotesApp
import com.connor.notes.sync.CouchSync
import com.connor.notes.sync.NoteEntry
import com.connor.notes.sync.SyncSnapshot
import com.connor.notes.sync.SyncStatus
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Lists CouchDB-synced notes (the same `notes` database the Flutter the original app,
 *  the `notes` app, and the daemon replicate). Shows live sync status and
 *  lets the user refresh. Mirrors the original's `synced_notes_page.dart`. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncedNotesScreen(
    app: NotesApp,
    onOpenNote: (path: String) -> Unit,
    onBack: () -> Unit,
) {
    val sync = app.sync
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Synced notes") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back") } },
            )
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
}

@Composable
private fun SyncedContent(sync: CouchSync, onOpenNote: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val snapshot by sync.snapshot.collectAsState()
    val notes = remember { mutableStateListOf<NoteEntry>() }
    val df = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }

    LaunchedEffect(snapshot) {
        // Re-list whenever a sync cycle completes (the snapshot bumps on every
        // pull/push), so the list reflects the latest on-disk state.
        notes.clear()
        notes.addAll(sync.listNotes())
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
        Text(
            "No synced notes.",
            modifier = Modifier.padding(24.dp),
            color = MaterialTheme.colorScheme.outline,
        )
    } else {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(notes, key = { it.path }) { entry ->
                ListItem(
                    headlineContent = { Text(entry.displayName) },
                    supportingContent = {
                        Text(
                            entry.path + " · " + df.format(Date(entry.modified)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    },
                    leadingContent = { Icon(Icons.Filled.Description, null) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(0.dp)
                        .let { it },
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
    ) {
        Text(label, color = color)
        Column(horizontalAlignment = Alignment.End) {
            Text("$noteCount notes", style = MaterialTheme.typography.bodySmall)
            if (pending > 0) Text("$pending pending", style = MaterialTheme.typography.bodySmall, color = color)
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1) }
        }
    }
}
