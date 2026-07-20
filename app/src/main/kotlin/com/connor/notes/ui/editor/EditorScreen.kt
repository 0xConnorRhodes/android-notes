package com.connor.notes.ui.editor

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.connor.notes.NotesApp
import com.connor.notes.ui.resolveSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Document editor route: loads the full note text from the data source, then
 *  hands it to the shared [OrgEditor]. On save it returns the new text via
 *  [onSave] (the document route splices it back into the open doc) — it does
 *  not write directly, so the rendered doc stays in sync. */
@Composable
fun EditorScreen(
    app: NotesApp,
    sourceType: String,
    sourceArg: String,
    onSave: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var loaded by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(sourceType, sourceArg) {
        val src = resolveSource(context, app, sourceType, sourceArg)
        val name = src?.name ?: "Edit"
        val text = if (src != null) withContext(Dispatchers.IO) { runCatching { src.content() }.getOrDefault("") } else ""
        loaded = name to text
    }
    val data = loaded
    if (data != null) {
        OrgEditor(
            initialText = data.second,
            title = data.first,
            onSave = onSave,
            onClose = onClose,
        )
    } else {
        Text("Loading…")
    }
}
