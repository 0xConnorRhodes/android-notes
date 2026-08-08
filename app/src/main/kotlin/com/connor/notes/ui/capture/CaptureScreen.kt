package com.connor.notes.ui.capture

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.connor.notes.NotesApp
import com.connor.notes.capture.MOBILE_CAPTURE_TAG
import com.connor.notes.capture.listNotesWithTag
import com.connor.notes.sync.NoteEntry
import com.connor.notes.sync.SyncSnapshot
import kotlinx.coroutines.flow.MutableStateFlow

/** Step 1 of the capture flow: a searchable list of every synced note that
 *  carries the `mobile-capture` tag (headline tag or `#+FILETAGS:`). Picking
 *  one opens [CaptureEditScreen] seeded with an empty `* ` headline; the
 *  typed text is appended to the chosen note on exit.
 *
 *  Reached from the launcher "Capture" long-press shortcut. The list is read
 *  off disk and re-scanned whenever a sync cycle lands new notes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureScreen(
    app: NotesApp,
    onPick: (String) -> Unit,
    onBack: () -> Unit,
) {
    val notes = remember { mutableStateListOf<NoteEntry>() }
    var query by remember { mutableStateOf("") }
    val searchFocus = remember { FocusRequester() }

    // Observe sync attachment + each completed cycle so newly-tagged notes show up.
    val syncReady by app.syncReady.collectAsState()
    val sync = if (syncReady) app.sync else null
    val snapshotFlow = remember(sync) { sync?.snapshot ?: MutableStateFlow(SyncSnapshot()) }
    val snapshot by snapshotFlow.collectAsState()

    suspend fun reload() {
        val s = app.sync ?: return
        val listed = listNotesWithTag(s)
        notes.clear(); notes.addAll(listed)
    }
    // Initial load + reload whenever sync becomes ready (cold launch via the
    // shortcut may beat CouchSync bootstrap) or a sync cycle lands new notes.
    // Keying on syncReady (not just snapshot) avoids getting stuck on the
    // empty state when the snapshot value happens to equal the default across
    // the null→ready transition.
    LaunchedEffect(syncReady, snapshot) { reload() }

    // Focus the search field on entry so typing filters immediately.
    LaunchedEffect(Unit) { runCatching { searchFocus.requestFocus() } }

    BackHandler { onBack() }

    val q = query.trim()
    val shown: List<NoteEntry> = if (q.isEmpty()) notes
    else notes.filter {
        it.path.contains(q, ignoreCase = true) ||
            it.displayName.contains(q, ignoreCase = true)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Cancel")
                    }
                },
                title = {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().focusRequester(searchFocus),
                        placeholder = { Text("Search capture targets") },
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Clear")
                                }
                            }
                        },
                        singleLine = true,
                    )
                },
            )
        },
    ) { padding ->
        if (shown.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val msg = when {
                    !syncReady -> "Loading notes…"
                    notes.isEmpty() ->
                        "No notes tagged :$MOBILE_CAPTURE_TAG:.\n" +
                            "Add it to a headline or #+FILETAGS: to make a capture target."
                    else -> "No matches."
                }
                Text(msg, color = MaterialTheme.colorScheme.outline)
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize().padding(padding)) {
                items(shown, key = { it.path }) { entry ->
                    ListItem(
                        headlineContent = {
                            Text(entry.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = {
                            Text(
                                entry.path,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingContent = { Icon(Icons.Filled.Description, null) },
                        modifier = Modifier.fillMaxWidth().clickable { onPick(entry.path) },
                    )
                }
            }
        }
    }
}
