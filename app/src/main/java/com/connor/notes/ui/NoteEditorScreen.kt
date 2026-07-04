package com.connor.notes.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.connor.notes.App
import com.connor.notes.data.NoteEntity
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteEditorScreen(
    noteId: String?,
    onBack: () -> Unit,
) {
    val repo = remember { App.get().repository }
    val scope = rememberCoroutineScope()

    // Loaded once; we don't reactively re-read on every keystroke.
    var note by remember { mutableStateOf<NoteEntity?>(null) }
    var content by remember { mutableStateOf<String?>(null) }
    var pathDraft by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(noteId) {
        if (noteId != null) {
            val n = repo.getById(noteId)
            note = n
            content = n?.content ?: ""
            pathDraft = n?.path ?: ""
        } else {
            // New note. Don't persist until first edit; lets the user back
            // out of a stray tap on +.
            note = null
            content = ""
            pathDraft = ""
        }
    }

    val loaded = content != null
    val title = (note?.path ?: pathDraft ?: "").ifBlank { "New note" }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    titleContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    ) { padding ->
        if (!loaded) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            val body = content!!
            BasicTextField(
                value = body,
                onValueChange = { new ->
                    content = new
                    val current = note
                    if (current == null) {
                        // First edit on a brand-new note: create it with a
                        // default path derived from the first line (same
                        // convention as Press / the python script). User can
                        // rename later by editing the path.
                        scope.launch {
                            // Guard against rapid re-entry while the create
                            // coroutine is in flight: mark note non-null with
                            // a sentinel and replace it once the row exists.
                            if (note != null) return@launch
                            note = SENTINEL_CREATING
                            val path = derivePath(new)
                            val created = repo.create(path, new)
                            note = created
                            pathDraft = path
                            triggerNudge()
                        }
                    } else if (current !== SENTINEL_CREATING) {
                        scope.launch {
                            repo.updateContent(current.id, new)
                            // Per-keystroke nudge would spam WorkManager; rely
                            // on the 15-min periodic worker to pick up edits.
                        }
                    }
                },
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = MaterialTheme.typography.bodyLarge.fontSize,
                    lineHeight = MaterialTheme.typography.bodyLarge.lineHeight,
                ),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
            )
        }
    }
}

private fun derivePath(content: String): String {
    val firstLine = content.lineSequence().firstOrNull { it.isNotBlank() }?.let {
        it.trim().removePrefix("#").trim()
    } ?: "untitled"
    val base = firstLine.lowercase()
        .replace(Regex("[^a-z0-9]+"), "_")
        .trim('_')
        .ifBlank { "untitled" }
    return "$base.md"
}

/** Sentinel placed in `note` while the create coroutine is mid-flight. */
private val SENTINEL_CREATING = NoteEntity(
    id = "__creating__",
    path = "",
    content = "",
    contentHash = "",
)

private fun triggerNudge() {
    com.connor.notes.sync.SyncScheduler.nudge(App.get())
}
