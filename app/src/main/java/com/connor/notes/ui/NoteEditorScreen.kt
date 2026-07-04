package com.connor.notes.ui

import androidx.compose.foundation.layout.Box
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
import com.connor.notes.sync.SyncScheduler
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteEditorScreen(
    noteId: String?,
    onBack: () -> Unit,
) {
    val repo = remember { App.get().repository }
    val scope = rememberCoroutineScope()

    // Single source of truth for the editor's text. We do NOT write to Room
    // on every keystroke — that caused a race where the first character
    // locked in the path and subsequent characters got lost in the gap
    // between the create coroutine's launch and completion. Instead, the
    // editor works against this in-memory draft and persists exactly once
    // on back-press (see persistAndBack below).
    var note by remember { mutableStateOf<NoteEntity?>(null) }
    var draft by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(noteId) {
        if (noteId != null) {
            val n = repo.getById(noteId)
            note = n
            draft = n?.content ?: ""
        } else {
            note = null
            draft = ""
        }
        loaded = true
    }

    val title = remember(note, draft) {
        val firstLine = draft
            ?.lineSequence()
            ?.firstOrNull { it.isNotBlank() }
            ?.removePrefix("#")
            ?.trim()
            .orEmpty()
        if (firstLine.isNotEmpty()) firstLine else (note?.path ?: "New note")
    }

    fun persistAndBack() {
        val currentDraft = draft ?: return
        val current = note
        scope.launch {
            if (current == null) {
                // New note. Skip persisting if there's nothing meaningful.
                if (currentDraft.isBlank()) return@launch
                val path = derivePath(currentDraft)
                repo.create(path, currentDraft)
            } else {
                // Existing note. Skip if nothing changed.
                if (current.content != currentDraft) {
                    repo.updateContent(current.id, currentDraft)
                }
            }
            SyncScheduler.nudge(App.get())
            onBack()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = { persistAndBack() }) {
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
            BasicTextField(
                value = draft!!,
                onValueChange = { new -> draft = new },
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
