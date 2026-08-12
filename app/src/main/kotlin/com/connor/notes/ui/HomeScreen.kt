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
 *  in a [HorizontalPager] so you can **swipe** between them as well as tap the
 *  bottom bar; the pager and the [NavigationBar] are bound both ways (tapping
 *  a tab animates the pager, swiping updates the selected tab).
 *
 *  `beyondViewportPageCount = 1` keeps both pages composed so each tab's state
 *  (folder/search/scroll on Notes, the open note + selection on Agenda) is
 *  preserved when you swipe away and back.
 *
 *  The bottom tab bar lives ONLY here — it disappears the moment a note is
 *  opened (opening a note pushes the full-screen document route, which is
 *  outside this composable). */
@Composable
fun HomeScreen(
    app: NotesApp,
    autoCreate: Boolean = false,
    onOpenNote: (path: String) -> Unit,
    onCreateAndEdit: (path: String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = 0) { HomeTab.entries.size }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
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
