package com.connor.notes.ui.capture

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.connor.notes.NotesApp
import com.connor.notes.capture.appendCaptureSection
import com.connor.notes.ui.editor.OrgEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Step 2 of the capture flow: an empty org buffer seeded with a single
 *  level-1 headline (`* `). Whatever is typed is appended — as a new top-level
 *  section at the end of [path] — when the buffer is exited (back / close).
 *
 *  There is no Save button and no discard guard: exiting IS the save (the
 *  requested capture UX). An empty / star-only buffer is a no-op (nothing
 *  appended, no push). The append + debounced CouchDB push run on the
 *  app-lifetime scope so they survive the screen dismissing. */
@Composable
fun CaptureEditScreen(
    app: NotesApp,
    path: String,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val displayName = remember(path) { path.substringAfterLast('/').removeSuffix(".org") }
    var latestText by remember { mutableStateOf("* ") }
    // Guards against a rapid double-back (or double-tap of the close arrow)
    // firing [commit] twice and appending the capture twice.
    var committed by remember { mutableStateOf(false) }

    val syncReady by app.syncReady.collectAsState()
    val sync = if (syncReady) app.sync else null

    if (sync == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Loading…", color = MaterialTheme.colorScheme.outline)
        }
        return
    }
    val s = sync

    fun commit() {
        if (committed) return
        committed = true
        val text = latestText
        // Persist + push on the app-lifetime scope, then pop. The write is to
        // a local file (fast); the debounced push to CouchDB follows. If the
        // buffer was empty/star-only, appendCaptureSection is a no-op and we
        // skip the push entirely.
        app.appScope.launch {
            val appended = withContext(Dispatchers.IO) {
                val file = s.localFile(path)
                if (!file.exists()) return@withContext false
                val existing = runCatching { file.readText() }.getOrDefault("")
                val merged = appendCaptureSection(existing, text)
                if (merged == existing) return@withContext false
                file.parentFile?.mkdirs()
                file.writeText(merged)
                s.pushLocal(path, merged)
                com.connor.notes.notifications.AgendaAlarms.refreshSoon()
                true
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    if (appended) "Captured to $displayName" else "Nothing to capture",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            onClose()
        }
    }

    // OrgEditor in autosave mode (onChange != null): no Save button, no discard
    // guard — back/close routes straight to [commit], which is the "exit to
    // save" capture semantics. The buffer itself is ephemeral (in memory); we
    // only persist on exit.
    val prefs by app.preferences.flow.collectAsState(initial = com.connor.notes.data.PreferencesData())
    OrgEditor(
        initialText = "* ",
        title = "Capture → $displayName",
        textScale = prefs.textScale.toFloat(),
        toolbar = prefs.toolbar,
        onChange = { latestText = it },
        onClose = { commit() },
    )
}
