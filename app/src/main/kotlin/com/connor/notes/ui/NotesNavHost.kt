package com.connor.notes.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.connor.notes.NotesApp
import com.connor.notes.daily.DailyNote
import com.connor.notes.note.QuickNote
import com.connor.notes.note.TaskNote
import com.connor.notes.telemetry.Telemetry
import com.connor.notes.ui.capture.CaptureEditScreen
import com.connor.notes.ui.capture.CaptureScreen
import com.connor.notes.org.encodeFoldState
import com.connor.notes.ui.editor.EditorScreen
import com.connor.notes.ui.document.DocumentScreen
import com.connor.notes.ui.narrow.NarrowScreen
import com.connor.notes.ui.narrow.NarrowViewModel
import com.connor.notes.ui.settings.SettingsScreen
import com.connor.notes.ui.settings.ToolbarSettingsScreen

/** Navigation routes — mirrors the original's `routes.dart`. */
object Routes {
    const val syncedNotes = "syncedNotes"
    const val document = "document/{sourceType}/{sourceArg}"
    const val editor = "editor/{sourceType}/{sourceArg}?autoFocus={autoFocus}&caret={caret}&scrollLine={scrollLine}&anchorY={anchorY}"
    const val narrow = "narrow/{sourceType}/{sourceArg}/{target}"
    const val settings = "settings?importUri={importUri}"
    const val toolbarSettings = "toolbarSettings"
    const val capture = "capture"
    const val captureEdit = "captureEdit/{path}"

    fun document(type: String, arg: String) = "document/$type/${enc(arg)}"
    fun editor(
        type: String,
        arg: String,
        autoFocus: Boolean = false,
        caret: Int = -1,
        scrollLine: Int = -1,
        anchorY: Int = -1,
    ): String {
        val base = "editor/$type/${enc(arg)}"
        val q = buildList {
            if (autoFocus) add("autoFocus=true")
            if (caret >= 0) add("caret=$caret")
            if (scrollLine >= 0) add("scrollLine=$scrollLine")
            if (anchorY >= 0) add("anchorY=$anchorY")
        }
        return if (q.isEmpty()) base else "$base?${q.joinToString("&")}"
    }
    fun narrow(type: String, arg: String, target: String) = "narrow/$type/${enc(arg)}/${enc(target)}"
    fun captureEdit(path: String) = "captureEdit/${enc(path)}"
}

private fun enc(s: String): String = android.net.Uri.encode(s)

/** A pending navigation request derived from a launch/`onNewIntent` intent
 *  (VIEW for a `.org` file, or a quick-action extra). Consumed once. */
sealed class NavRequest {
    object None : NavRequest()
    data class OpenDocument(val type: String, val arg: String) : NavRequest()
    object NewNote : NavRequest()
    object OpenDaily : NavRequest()
    /** Open the org-capture flow (launcher long-press shortcut). */
    object Capture : NavRequest()
    /** Create empty `q/<stamp>.org` and open the editor with autofocus. */
    object QuickNote : NavRequest()
    /** Create seeded `t/<stamp>.org` and open the editor with autofocus. */
    object NewTask : NavRequest()
    /** A settings bundle (application/json) opened from outside: open
     *  Settings with the file preloaded for the one approval tap. */
    data class ImportSettings(val uri: String) : NavRequest()
}

@Composable
fun NotesNavHost(app: NotesApp, pendingNav: NavRequest, onNavConsumed: () -> Unit) {
    val nav = rememberNavController()
    val prefs by app.preferences.flow.collectAsState(initial = com.connor.notes.data.PreferencesData())

    // Honour an intent-driven nav request exactly once. popUpTo home so a
    // restored last-document back stack (process death) or the note the user
    // was looking at (warm resume) is replaced, not stacked under the
    // shortcut target. Back from the shortcut then returns to the list.
    fun navigateFromShortcut(route: String) {
        nav.navigate(route) {
            launchSingleTop = true
            restoreState = false
            popUpTo(Routes.syncedNotes) {
                inclusive = false
                saveState = false
            }
        }
    }

    LaunchedEffect(pendingNav) {
        when (val r = pendingNav) {
            is NavRequest.OpenDocument -> {
                Telemetry.event("nav_request", mapOf("kind" to "document", "arg" to r.arg))
                navigateFromShortcut(Routes.document(r.type, r.arg))
                onNavConsumed()
            }
            // A settings bundle opened from outside pushes Settings to the
            // top so the import section is front and center with its one
            // approval tap.
            is NavRequest.ImportSettings -> {
                Telemetry.event("nav_request", mapOf("kind" to "settings-import"))
                navigateFromShortcut("settings?importUri=" + android.net.Uri.encode(r.uri))
                onNavConsumed()
            }
            // Open today's daily note, seeding a templated placeholder if it
            // has not synced yet (see DailyNote). The file must exist before
            // the DocumentViewModel reads it, so resolve+create here on the
            // coroutine before navigating.
            NavRequest.OpenDaily -> {
                val path = DailyNote.ensureToday(app)
                Telemetry.event("nav_request", mapOf("kind" to "daily", "path" to path))
                navigateFromShortcut(Routes.document("couch", path))
                onNavConsumed()
            }
            // SyncedNotesScreen consumes this via its `autoCreate` flag
            // (createTriggered guard prevents re-triggering). Pop any open
            // document so the home screen is actually visible to show the
            // create dialog.
            NavRequest.NewNote -> {
                Telemetry.event("nav_request", mapOf("kind" to "new"))
                nav.popBackStack(Routes.syncedNotes, inclusive = false)
            }
            // Launcher long-press → org capture: pick a mobile-capture note,
            // then type a headline to append.
            NavRequest.Capture -> {
                Telemetry.event("nav_request", mapOf("kind" to "capture"))
                navigateFromShortcut(Routes.capture)
                onNavConsumed()
            }
            // Quick note / new task: create on disk, then open the editor with
            // keyboard up (document under the editor so Back returns to view).
            NavRequest.QuickNote -> {
                runCatching {
                    val path = QuickNote.create(app)
                    Telemetry.event("nav_request", mapOf("kind" to "quick", "path" to path))
                    navigateFromShortcut(Routes.document("couch", path))
                    nav.navigate(Routes.editor("couch", path, autoFocus = true))
                }
                onNavConsumed()
            }
            NavRequest.NewTask -> {
                runCatching {
                    val path = TaskNote.create(app)
                    Telemetry.event("nav_request", mapOf("kind" to "task", "path" to path))
                    navigateFromShortcut(Routes.document("couch", path))
                    nav.navigate(
                        Routes.editor("couch", path, autoFocus = true, caret = TaskNote.CARET),
                    )
                }
                onNavConsumed()
            }
            NavRequest.None -> {}
        }
    }

    NavHost(navController = nav, startDestination = Routes.syncedNotes) {
        composable(Routes.syncedNotes) {
            HomeScreen(
                app = app,
                autoCreate = pendingNav is NavRequest.NewNote,
                onOpenNote = { path -> nav.navigate(Routes.document("couch", path)) },
                // Agenda reader-pane double tap: document under the editor
                // (so the editor's edited text splices back into it on
                // close, as in view mode), then the editor at the caret.
                onDoubleTapEditNote = { path, caret, line, anchorY ->
                    nav.navigate(Routes.document("couch", path))
                    nav.navigate(
                        Routes.editor(
                            "couch", path,
                            autoFocus = true, caret = caret, scrollLine = line, anchorY = anchorY,
                        )
                    )
                },
                onCreateAndEdit = { path ->
                    // Fresh empty note from the in-app create dialog: open the
                    // editor with keyboard up so typing works immediately.
                    nav.navigate(Routes.document("couch", path))
                    nav.navigate(Routes.editor("couch", path, autoFocus = true))
                },
                onOpenSettings = { nav.navigate(Routes.settings) },
            )
        }
        composable(
            route = Routes.document,
            arguments = listOf(
                navArgument("sourceType") { type = NavType.StringType },
                navArgument("sourceArg") { type = NavType.StringType },
            ),
        ) { entry ->
            val vm: DocumentViewModel = viewModel(
                factory = DocumentViewModel.factory(
                    app = app,
                    sourceType = entry.arguments?.getString("sourceType") ?: "asset",
                    sourceArg = entry.arguments?.getString("sourceArg") ?: "manual.org",
                )
            )
            // Receive the editor's edited text and splice it into the open doc.
            val handle = entry.savedStateHandle
            LaunchedEffect(handle) {
                handle.getStateFlow<String?>("editedText", null).collect { t ->
                    if (t != null) {
                        val line = handle.get<Int>("scrollLine") ?: -1
                        val fold = com.connor.notes.org.decodeFoldState(
                            handle.get<String>("editedFoldState"),
                        )
                        vm.applyEditText(t, line, fold)
                        handle.remove<String>("editedText")
                        handle.remove<Int>("scrollLine")
                        handle.remove<String>("editedFoldState")
                    }
                }
            }
            DocumentScreen(
                vm = vm,
                prefs = prefs,
                onEdit = { line ->
                    handle.set("editorFoldState", vm.editorFoldState().encodeFoldState())
                    nav.navigate(Routes.editor(vm.sourceType, vm.sourceArg, scrollLine = line))
                },
                onDoubleTapEdit = { caret, line, anchorY ->
                    handle.set("editorFoldState", vm.editorFoldState().encodeFoldState())
                    nav.navigate(
                        Routes.editor(
                            vm.sourceType, vm.sourceArg,
                            autoFocus = true, caret = caret, scrollLine = line, anchorY = anchorY,
                        )
                    )
                },
                onNarrow = { target -> nav.navigate(Routes.narrow(vm.sourceType, vm.sourceArg, target)) },
                onOpenDocument = { type, arg -> nav.navigate(Routes.document(type, arg)) },
                // Opened from the pull-down search overlay: replace the current
                // document entry so Back doesn't stack note-hops — back from
                // the new note returns to whatever preceded the one the search
                // was opened from.
                onOpenNote = { path ->
                    nav.navigate(Routes.document("couch", path)) {
                        popUpTo(entry.destination.id) { inclusive = true }
                    }
                },
                // Create from the pull-down search overlay: same open as
                // the home create flow (document, then editor autofocus),
                // replacing the current document entry like onOpenNote.
                onCreateNote = { path ->
                    nav.navigate(Routes.document("couch", path)) {
                        popUpTo(entry.destination.id) { inclusive = true }
                    }
                    nav.navigate(Routes.editor("couch", path, autoFocus = true))
                },
                onBack = { nav.popBackStack() },
            )
        }
        composable(
            route = Routes.editor,
            arguments = listOf(
                navArgument("sourceType") { type = NavType.StringType },
                navArgument("sourceArg") { type = NavType.StringType },
                navArgument("autoFocus") { type = NavType.BoolType; defaultValue = false },
                navArgument("caret") { type = NavType.IntType; defaultValue = -1 },
                navArgument("scrollLine") { type = NavType.IntType; defaultValue = -1 },
                navArgument("anchorY") { type = NavType.IntType; defaultValue = -1 },
            ),
        ) { entry ->
            // Fold state stashed by the document entry we were opened from
            // (absent for shortcut/quick-note entries: the editor then
            // falls back to the text's own VISIBILITY defaults).
            val foldIn = remember {
                nav.previousBackStackEntry?.savedStateHandle?.get<String>("editorFoldState")
            }
            LaunchedEffect(Unit) {
                nav.previousBackStackEntry?.savedStateHandle?.remove<String>("editorFoldState")
            }
            EditorScreen(
                app = app,
                sourceType = entry.arguments?.getString("sourceType") ?: "asset",
                sourceArg = entry.arguments?.getString("sourceArg") ?: "manual.org",
                autoFocus = entry.arguments?.getBoolean("autoFocus") ?: false,
                caret = entry.arguments?.getInt("caret") ?: -1,
                scrollLine = entry.arguments?.getInt("scrollLine") ?: -1,
                anchorY = entry.arguments?.getInt("anchorY") ?: -1,
                initialFoldState = com.connor.notes.org.decodeFoldState(foldIn),
                onClose = { text, line, fold ->
                    nav.previousBackStackEntry?.savedStateHandle?.set("editedText", text)
                    nav.previousBackStackEntry?.savedStateHandle?.set("scrollLine", line)
                    nav.previousBackStackEntry?.savedStateHandle
                        ?.set("editedFoldState", fold.encodeFoldState())
                    nav.popBackStack()
                },
                // Pull-down search from the editor: the picked note opens in
                // VIEW mode, replacing the editor entry (Back from it goes to
                // the document the editor was opened from — with the edited
                // text spliced back, same as closing the editor).
                onOpenNote = { path, text, fold ->
                    nav.previousBackStackEntry?.savedStateHandle?.set("editedText", text)
                    nav.previousBackStackEntry?.savedStateHandle
                        ?.set("editedFoldState", fold.encodeFoldState())
                    nav.navigate(Routes.document("couch", path)) {
                        popUpTo(entry.destination.id) { inclusive = true }
                    }
                },
                // Create from the editor's search overlay: flush/splice
                // like onOpenNote, then document + editor autofocus for
                // the new note, replacing the editor entry.
                onCreateNote = { path, text, fold ->
                    nav.previousBackStackEntry?.savedStateHandle?.set("editedText", text)
                    nav.previousBackStackEntry?.savedStateHandle
                        ?.set("editedFoldState", fold.encodeFoldState())
                    nav.navigate(Routes.document("couch", path)) {
                        popUpTo(entry.destination.id) { inclusive = true }
                    }
                    nav.navigate(Routes.editor("couch", path, autoFocus = true))
                },
            )
        }
        composable(
            route = Routes.narrow,
            arguments = listOf(
                navArgument("sourceType") { type = NavType.StringType },
                navArgument("sourceArg") { type = NavType.StringType },
                navArgument("target") { type = NavType.StringType },
            ),
        ) { entry ->
            val vm: NarrowViewModel = viewModel(
                factory = NarrowViewModel.factory(
                    app = app,
                    type = entry.arguments?.getString("sourceType") ?: "asset",
                    arg = entry.arguments?.getString("sourceArg") ?: "manual.org",
                    target = entry.arguments?.getString("target") ?: "",
                )
            )
            NarrowScreen(
                vm = vm,
                prefs = prefs,
                onNarrow = { target -> nav.navigate(Routes.narrow(vm.sourceType, vm.sourceArg, target)) },
                // Pull-down search from the narrow view: pop the narrow entry
                // and open the note above the underlying document.
                onOpenNote = { path ->
                    nav.navigate(Routes.document("couch", path)) {
                        popUpTo(entry.destination.id) { inclusive = true }
                    }
                },
                onCreateNote = { path ->
                    nav.navigate(Routes.document("couch", path)) {
                        popUpTo(entry.destination.id) { inclusive = true }
                    }
                    nav.navigate(Routes.editor("couch", path, autoFocus = true))
                },
                // Pop the entire narrow stack back to the document view.
                onBack = {
                    val documentRoute = Routes.document(vm.sourceType, vm.sourceArg)
                    if (!nav.popBackStack(documentRoute, inclusive = false)) nav.popBackStack()
                },
                // Refile of the narrowed heading itself: hand the rewritten
                // file to the document entry on the same savedStateHandle
                // channel the editor uses, then pop back to it. The doc
                // composable's collector (recomposed after the pop) applies
                // it via DocumentViewModel.applyEditText → commitEdit, which
                // owns undo, the save/push, and the scroll to the moved
                // heading's new location.
                onRefileSelf = { markup, line ->
                    nav.previousBackStackEntry?.savedStateHandle?.set("editedText", markup)
                    nav.previousBackStackEntry?.savedStateHandle?.set("scrollLine", line)
                    val documentRoute = Routes.document(vm.sourceType, vm.sourceArg)
                    if (!nav.popBackStack(documentRoute, inclusive = false)) nav.popBackStack()
                },
            )
        }
        composable(
            route = Routes.settings,
            arguments = listOf(navArgument("importUri") { defaultValue = "" }),
        ) { entry ->
            SettingsScreen(
                app = app,
                pendingImportUri = entry.arguments?.getString("importUri"),
                onBack = { nav.popBackStack() },
                onOpenToolbarSettings = { nav.navigate(Routes.toolbarSettings) },
            )
        }
        composable(Routes.toolbarSettings) { ToolbarSettingsScreen(app = app, onBack = { nav.popBackStack() }) }
        composable(Routes.capture) {
            CaptureScreen(
                app = app,
                onPick = { path -> nav.navigate(Routes.captureEdit(path)) },
                onBack = { nav.popBackStack() },
            )
        }
        composable(
            route = Routes.captureEdit,
            arguments = listOf(navArgument("path") { type = NavType.StringType }),
        ) { entry ->
            CaptureEditScreen(
                app = app,
                path = entry.arguments?.getString("path") ?: "",
                onClose = { nav.popBackStack() },
            )
        }
    }
}
