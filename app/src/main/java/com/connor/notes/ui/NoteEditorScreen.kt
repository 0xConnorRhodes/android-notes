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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
    // True when the in-memory draft has unsaved changes. Persist fires both on
    // back-press AND on lifecycle ON_PAUSE, so an edit is never lost just
    // because the user closed the app without backing out of the editor.
    var dirty by remember { mutableStateOf(false) }

    LaunchedEffect(noteId) {
        if (noteId != null) {
            val n = repo.getById(noteId)
            note = n
            draft = n?.content ?: ""
        } else {
            note = null
            draft = ""
        }
        dirty = false
        loaded = true
    }

    val title = remember(note, draft) {
        val firstLine = draft
            ?.lineSequence()
            ?.firstOrNull { it.isNotBlank() }
            ?.trimStart('*')
            ?.trim()
            .orEmpty()
        if (firstLine.isNotEmpty()) firstLine else (note?.path ?: "New note")
    }

    /**
     * Flush the current draft to Room and nudge sync. Idempotent via the
     * [dirty] flag, which is cleared synchronously (Compose state mutations
     * are main-thread, so a back-press followed immediately by ON_PAUSE can't
     * race into a double-write). [then] runs after the write completes — used
     * to navigate back from the toolbar arrow, and it MUST run inside the
     * coroutine so the scope isn't cancelled before Room is written.
     */
    fun persist(then: () -> Unit = {}) {
        if (!dirty) { then(); return }
        val currentDraft = draft ?: run { then(); return }
        dirty = false
        val current = note
        scope.launch {
            if (current == null) {
                if (currentDraft.isBlank()) { then(); return@launch }
                val created = repo.create(derivePath(currentDraft), currentDraft)
                note = created
            } else if (current.content != currentDraft) {
                repo.updateContent(current.id, currentDraft)
            }
            SyncScheduler.nudge(App.get())
            then()
        }
    }

    fun persistAndBack() = persist { onBack() }

    // Flush on background/close so edits survive even when the user never taps
    // the back arrow. ON_PAUSE fires before the activity stops or is destroyed,
    // while this composable's coroutine scope is still alive to finish the
    // Room write + enqueue the sync.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) persist()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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
                onValueChange = { new -> draft = new; dirty = true },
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
        it.trim().trimStart('*').trim()
    } ?: "untitled"
    val base = firstLine.lowercase()
        .replace(Regex("[^a-z0-9]+"), "_")
        .trim('_')
        .ifBlank { "untitled" }
    return "$base.org"
}
