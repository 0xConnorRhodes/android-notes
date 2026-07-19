package com.connor.notes.ui.start

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.connor.notes.NotesApp
import com.connor.notes.data.PreferencesData
import com.connor.notes.data.RememberedFile
import com.connor.notes.ui.QuickActions
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun StartScreen(
    app: NotesApp,
    autoCreate: Boolean = false,
    onOpenDocument: (type: String, arg: String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSyncedNotes: () -> Unit,
    onOpenAgenda: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by app.preferences.flow.collectAsState(initial = PreferencesData())
    var menuOpen by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var showUrl by remember { mutableStateOf(false) }
    var manageFile by remember { mutableStateOf<RememberedFile?>(null) }
    var renameFile by remember { mutableStateOf<RememberedFile?>(null) }
    var createTriggered by remember { mutableStateOf(false) }

    // Quick-action "New note" → pop the create dialog once.
    LaunchedEffect(autoCreate) { if (autoCreate && !createTriggered) { createTriggered = true; showCreate = true } }

    val openDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: uri.toString()
            scope.launch {
                app.preferences.addRecentFile(
                    RememberedFile(name, uri.toString(), uri.toString(), "native")
                )
            }
            onOpenDocument("native", uri.toString())
        }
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
                            text = { Text("Synced notes") },
                            onClick = { menuOpen = false; onOpenSyncedNotes() },
                        )
                        DropdownMenuItem(
                            text = { Text("Agenda") },
                            onClick = { menuOpen = false; onOpenAgenda() },
                        )
                        DropdownMenuItem(
                            text = { Text("Open URL") },
                            onClick = { menuOpen = false; showUrl = true },
                        )
                        DropdownMenuItem(
                            text = { Text("Notes manual") },
                            onClick = { menuOpen = false; onOpenDocument("asset", "manual.org") },
                        )
                        DropdownMenuItem(
                            text = { Text("Settings") },
                            onClick = { menuOpen = false; onOpenSettings() },
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("About") },
                            onClick = {
                                menuOpen = false
                                showAbout(context)
                            },
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { openDocLauncher.launch(arrayOf("text/*", "*/*")) },
            ) { Icon(Icons.Filled.Folder, contentDescription = "Open file") }
        },
    ) { padding ->
        val recents = prefs.recentFiles
        if (recents.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Button(onClick = { openDocLauncher.launch(arrayOf("text/*", "*/*")) }) {
                    Icon(Icons.Filled.Folder, null); Spacer(Modifier.width(8.dp))
                    Text("Open file")
                }
                Spacer(Modifier.height(12.dp))
                Button(onClick = { showCreate = true }) { Text("Create new note") }
                Spacer(Modifier.height(12.dp))
                Button(onClick = { onOpenDocument("asset", "manual.org") }) {
                    Icon(Icons.Filled.Article, null); Spacer(Modifier.width(8.dp))
                    Text("Notes manual")
                }
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = onOpenSyncedNotes) { Text("Synced notes") }
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = onOpenAgenda) { Text("Agenda") }
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize().padding(padding)) {
                items(recents, key = { it.uri }) { file ->
                    val isPinned = file.isPinned
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    val (type, arg) = QuickActions.openArgsFor(file)
                                    onOpenDocument(type, arg)
                                },
                                onLongClick = { manageFile = file },
                            )
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        if (isPinned) {
                            Icon(Icons.Filled.PushPin, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(end = 8.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(file.name, style = MaterialTheme.typography.bodyLarge)
                            Text(file.uri, maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        }
                    }
                }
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
                    val sync = app.sync
                    if (sync != null) {
                        sync.createNote(rel)
                        app.preferences.addRecentFile(
                            RememberedFile(rel, "couch-synced:$rel", "couch-synced:$rel", "couch-synced")
                        )
                        onOpenDocument("couch", rel)
                    } else {
                        Toast.makeText(context, "Sync not ready, try again", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }
    if (showUrl) {
        UrlDialog(
            onDismiss = { showUrl = false },
            onOpen = { url ->
                showUrl = false
                scope.launch {
                    app.preferences.addRecentFile(RememberedFile(url, url, url, "web"))
                }
                onOpenDocument("web", url)
            },
        )
    }

    manageFile?.let { file ->
        DropdownMenu(expanded = manageFile != null, onDismissRequest = { manageFile = null }) {
            DropdownMenuItem(
                text = { Text(if (file.isPinned) "Unpin" else "Pin") },
                leadingIcon = { Icon(if (file.isPinned) Icons.Outlined.PushPin else Icons.Filled.PushPin, null) },
                onClick = {
                    val f = file; manageFile = null
                    scope.launch { app.preferences.setPinned(f, !f.isPinned) }
                },
            )
            DropdownMenuItem(
                text = { Text("Rename") },
                leadingIcon = { Icon(Icons.Filled.Edit, null) },
                onClick = {
                    val f = file; manageFile = null; renameFile = f
                },
            )
            DropdownMenuItem(
                text = { Text("Remove") },
                leadingIcon = { Icon(Icons.Filled.Delete, null) },
                onClick = {
                    val f = file; manageFile = null
                    scope.launch { app.preferences.removeRecentFile(f) }
                },
            )
        }
    }
    renameFile?.let { file ->
        RenameDialog(
            initial = file.name,
            onDismiss = { renameFile = null },
            onConfirm = { newName ->
                val f = file; renameFile = null
                scope.launch { app.preferences.renameRecentFile(f, newName) }
            },
        )
    }
}

private fun showAbout(context: android.content.Context) {
    com.connor.notes.ui.AboutDialog.show(context)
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
            )
        },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank()) onCreate(name) }) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun UrlDialog(onDismiss: () -> Unit, onOpen: (String) -> Unit) {
    var url by remember { mutableStateOf("https://") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open URL") },
        text = {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("URL") },
                singleLine = true,
            )
        },
        confirmButton = { TextButton(onClick = { if (url.isNotBlank()) onOpen(url) }) { Text("Open") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RenameDialog(initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename") },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true)
        },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank()) onConfirm(name) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
