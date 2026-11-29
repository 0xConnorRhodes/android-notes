package com.connor.notes.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.connor.notes.NotesApp
import com.connor.notes.ui.agenda.AgendaSplitScreen
import com.connor.notes.ui.synced.SyncedNotesScreen
import kotlinx.coroutines.launch

/** The two bottom tabs on the app's home. Mirrors the garden app's tab bar. */
private enum class HomeTab(val label: String, val icon: ImageVector) {
    Notes("Notes", Icons.AutoMirrored.Filled.Notes),
    Agenda("Agenda", Icons.Filled.Checklist),
}

/** The app home: a Notes tab (the synced-notes list — the existing home
 *  screen) and an Agenda tab (the split TODO-agenda view). The two tabs live
 *  in a [HorizontalPager] with `userScrollEnabled = false`: switching tabs
 *  happens ONLY by tapping the bottom bar (which animates the pager). A
 *  horizontal swipe over tab content never switches tabs, which frees that
 *  gesture inside the tabs (Agenda task headers use it, like note headings).
 *
 *  `beyondViewportPageCount = 1` keeps both pages composed so each tab's state
 *  (folder/search/scroll on Notes, the open note + selection on Agenda) is
 *  preserved when you switch away and back.
 *
 *  The bottom tab bar lives ONLY here — it disappears the moment a note is
 *  opened (opening a note pushes the full-screen document route, which is
 *  outside this composable). */
@Composable
fun HomeScreen(
    app: NotesApp,
    autoCreate: Boolean = false,
    onOpenNote: (path: String) -> Unit,
    onDoubleTapEditNote: (path: String, caret: Int, scrollLine: Int, anchorY: Int) -> Unit = { _, _, _, _ -> },
    onCreateAndEdit: (path: String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = 0) { HomeTab.entries.size }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = false,
            beyondViewportPageCount = 1,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { page ->
            when (HomeTab.entries[page]) {
                HomeTab.Notes -> SyncedNotesScreen(
                    app = app,
                    autoCreate = autoCreate,
                    onOpenNote = onOpenNote,
                    onCreateAndEdit = onCreateAndEdit,
                    onOpenAgenda = { scope.launch { pagerState.animateScrollToPage(HomeTab.Agenda.ordinal) } },
                    onOpenSettings = onOpenSettings,
                )
                HomeTab.Agenda -> AgendaSplitScreen(
                    app = app,
                    onOpenNote = onOpenNote,
                    onDoubleTapEditNote = onDoubleTapEditNote,
                    isActive = pagerState.currentPage == HomeTab.Agenda.ordinal,
                )
            }
        }
        NavigationBar {
            HomeTab.entries.forEachIndexed { index, t ->
                NavigationBarItem(
                    selected = pagerState.currentPage == index,
                    onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                    icon = { Icon(t.icon, contentDescription = t.label) },
                    label = { Text(t.label) },
                )
            }
        }
    }
}
