package com.connor.notes.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.connor.notes.NotesApp
import com.connor.notes.ui.agenda.AgendaSplitScreen
import com.connor.notes.ui.synced.SyncedNotesScreen

/** The two bottom tabs on the app's home. Mirrors the garden app's tab bar:
 *  tap to switch (and swipe, once gesture-wired). */
private enum class HomeTab(val label: String, val icon: ImageVector) {
    Notes("Notes", Icons.AutoMirrored.Filled.Notes),
    Agenda("Agenda", Icons.Filled.Checklist),
}

/** The app home: a Notes tab (the synced-notes list — the existing home
 *  screen) and an Agenda tab (the split TODO-agenda view). The bottom tab bar
 *  lives here and ONLY here — it disappears the moment a note is opened
 *  (opening a note pushes the full-screen document route, which is outside
 *  this composable). */
@Composable
fun HomeScreen(
    app: NotesApp,
    autoCreate: Boolean = false,
    onOpenNote: (path: String) -> Unit,
    onCreateAndEdit: (path: String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(HomeTab.Notes) }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                HomeTab.Notes -> SyncedNotesScreen(
                    app = app,
                    autoCreate = autoCreate,
                    onOpenNote = onOpenNote,
                    onCreateAndEdit = onCreateAndEdit,
                    onOpenAgenda = { tab = HomeTab.Agenda },
                    onOpenSettings = onOpenSettings,
                )
                HomeTab.Agenda -> AgendaSplitScreen(app = app, onOpenNote = onOpenNote)
            }
        }
        NavigationBar {
            HomeTab.entries.forEach { t ->
                NavigationBarItem(
                    selected = tab == t,
                    onClick = { tab = t },
                    icon = { Icon(t.icon, contentDescription = t.label) },
                    label = { Text(t.label) },
                )
            }
        }
    }
}
