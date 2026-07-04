package com.connor.notes

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.activity.compose.BackHandler
import com.connor.notes.ui.NoteEditorScreen
import com.connor.notes.ui.NoteListScreen
import com.connor.notes.ui.Screen
import com.connor.notes.ui.theme.NotesTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            NotesTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AppRoot()
                }
            }
        }
    }
}

@Composable
private fun AppRoot() {
    val backStack = remember { mutableStateListOf<Screen>(Screen.List) }
    val current = backStack.last()

    BackHandler(enabled = backStack.size > 1) {
        backStack.removeAt(backStack.lastIndex)
    }

    when (val screen = current) {
        is Screen.List -> NoteListScreen(
            onOpenNote = { id -> backStack.add(Screen.Editor(id)) },
            onCreateNote = {
                // Editor handles "new note" with an empty path; the entity is
                // only persisted on first save.
                backStack.add(Screen.Editor(null))
            },
        )

        is Screen.Editor -> NoteEditorScreen(
            noteId = screen.id,
            onBack = { backStack.removeAt(backStack.lastIndex) },
        )
    }
}
