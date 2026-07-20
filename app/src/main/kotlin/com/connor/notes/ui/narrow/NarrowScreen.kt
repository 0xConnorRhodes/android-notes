package com.connor.notes.ui.narrow

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.connor.notes.data.Policy
import com.connor.notes.data.PreferencesData
import com.connor.notes.org.OrgSection
import com.connor.notes.org.rawTitle
import com.connor.notes.org.targetString
import com.connor.notes.ui.document.OrgRenderSettings
import com.connor.notes.ui.document.OrgSubtreeView
import kotlinx.coroutines.launch

/** Narrow view: render a single section (and its subtree) as the document
 *  root. Edit-back splices the edited section into the parent doc. Mirrors
 *  the original's `narrow.dart`.
 *
 *  Like the original app, narrowing is recursive: long-pressing a sub-headline inside a
 *  narrow pushes another narrow route over this one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NarrowScreen(
    vm: NarrowViewModel,
    prefs: PreferencesData,
    onNarrow: (String) -> Unit,
    onBack: () -> Unit,
) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }

    val settings = remember(prefs) {
        OrgRenderSettings(
            textScale = prefs.textScale.toFloat(),
            readerMode = prefs.readerMode,
            remoteImages = prefs.remoteImagesPolicy != Policy.Deny,
            fontFamily = prefs.fontFamily,
            lineSpacing = prefs.lineSpacing.toFloat(),
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.title.ifBlank { "Narrow" }, maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (state.section != null) IconButton(onClick = {
                        draft = vm.sectionMarkup().orEmpty(); editing = true
                    }) { Icon(Icons.Filled.Edit, "Edit section") }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val section = state.section
            val doc = state.doc
            when {
                state.loading -> {}
                state.error != null -> Text("Error: ${state.error}", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                section != null && doc != null -> OrgSubtreeView(
                    section = section,
                    doc = doc,
                    settings = settings,
                    searchQuery = null,
                    onToggleSection = { vm.toggleSection(it) },
                    onLongPressSection = { sub ->
                        // Narrow further — unless this is the root we're already narrowed to.
                        if (sub !== section) onNarrow(sectionTarget(sub))
                    },
                    onLinkTap = { target -> scope.launch { openNarrowLink(context, target, onNarrow) } },
                    onCheckboxToggle = { vm.toggleCheckbox(it) },
                    onCycleTodo = { vm.cycleTodo(it) },
                )
            }
        }
    }

    if (editing) {
        SectionEditorDialog(
            text = draft,
            onTextChange = { draft = it },
            onDismiss = { editing = false },
            onSave = {
                editing = false
                vm.applySectionEdit(draft) { ok, msg ->
                    Toast.makeText(context, msg ?: if (ok) "Saved" else "Failed", Toast.LENGTH_SHORT).show()
                    if (ok) onBack()
                }
            },
        )
    }
}

private fun sectionTarget(section: OrgSection): String =
    section.targetString() ?: "*${section.rawTitle ?: ""}"

/** Minimal link handler for the narrow view: internal targets (headline /
 *  custom-id / id:) narrow further; everything else hands off to the system. */
private suspend fun openNarrowLink(
    context: Context,
    target: String,
    onNarrow: (String) -> Unit,
) {
    if (target.startsWith("#") || target.startsWith("*") || target.startsWith("id:", ignoreCase = true)) {
        onNarrow(target)
        return
    }
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
    }
}

@Composable
private fun SectionEditorDialog(
    text: String,
    onTextChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit section") },
        text = {
            BasicTextField(
                value = text,
                onValueChange = onTextChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        confirmButton = { TextButton(onClick = onSave) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
