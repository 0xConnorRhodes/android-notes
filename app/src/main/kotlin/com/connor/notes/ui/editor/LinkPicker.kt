package com.connor.notes.ui.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.connor.notes.org.NoteLink
import com.connor.notes.sync.NoteEntry
import com.connor.notes.sync.listOrgFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Option A link picker: one bottom sheet, two stages.
 *
 *  Stage 1 lists every note (fuzzy search on name and path). Tapping a
 *  row inserts a whole-note link. Tapping a row's "#" button drills
 *  into that note's headings inside the same sheet.
 *  Stage 2 shows a breadcrumb header (back returns to stage 1), a
 *  pinned "Link to whole note" first row, and the note's headings in
 *  document order, indented by level, filtered by the same search box.
 *  Tapping a heading inserts a heading link. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkPickerSheet(
    notesDir: File,
    currentPath: String,
    onInsert: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf<List<NoteEntry>>(emptyList()) }
    var drilled by remember { mutableStateOf<NoteEntry?>(null) }
    var headings by remember { mutableStateOf<List<NoteLink.Heading>>(emptyList()) }
    val searchFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        notes = withContext(Dispatchers.IO) { listOrgFiles(notesDir) }
        runCatching { searchFocus.requestFocus() }
    }
    LaunchedEffect(drilled) {
        val entry = drilled
        headings = if (entry == null) emptyList()
        else withContext(Dispatchers.IO) {
            runCatching { NoteLink.headings(entry.file.readText()) }.getOrDefault(emptyList())
        }
    }

    val shownNotes = remember(notes, query) {
        notes.filter { NoteLink.noteMatches(query, it.path) }
            .sortedWith(compareBy({ NoteLink.noteRank(query, it.path) }, { it.path.lowercase() }))
    }
    val shownHeadings = remember(headings, query) {
        headings.filter { NoteLink.fuzzyMatches(query, it.text) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            val entry = drilled
            if (entry != null) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(end = 8.dp)) {
                    IconButton(onClick = { drilled = null; query = "" }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to notes")
                    }
                    Column(Modifier.weight(1f)) {
                        Text(entry.displayName, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(entry.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else {
                Text(
                    "Insert link",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .focusRequester(searchFocus)
                    .semantics { contentDescription = "Link picker search" },
                placeholder = { Text(if (drilled == null) "Search notes" else "Search headings") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, contentDescription = "Clear") }
                    }
                },
                singleLine = true,
            )
            if (entry == null) {
                when {
                    notes.isEmpty() -> PickerHint("No notes yet.")
                    shownNotes.isEmpty() -> PickerHint("No notes match.")
                    else -> LazyColumn(Modifier.fillMaxWidth()) {
                        items(shownNotes, key = { it.path }) { e ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    Modifier.weight(1f).clickable { onInsert(NoteLink.wholeNoteLink(currentPath, e.path)) }
                                        .padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 8.dp),
                                ) {
                                    Text(
                                        highlighted(e.displayName, NoteLink.fuzzyIndices(query, e.displayName) ?: emptyList()),
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(e.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(
                                    onClick = { drilled = e; query = "" },
                                    modifier = Modifier.semantics { contentDescription = "Headings in ${e.displayName}" },
                                ) { Text("#", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium) }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxWidth()) {
                    item(key = "whole-note") {
                        Text(
                            "Link to whole note",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth()
                                .clickable { onInsert(NoteLink.wholeNoteLink(currentPath, entry.path)) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                    if (shownHeadings.isEmpty()) {
                        item { PickerHint(if (headings.isEmpty()) "No headings in this note." else "No headings match.") }
                    } else {
                        items(shownHeadings, key = { it.level.toString() + ":" + it.text }) { h ->
                            Text(
                                highlighted(h.text, NoteLink.fuzzyIndices(query, h.text) ?: emptyList()),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { onInsert(NoteLink.headingLink(currentPath, entry.path, h.text)) }
                                    .padding(start = (16 + (h.level - 1).coerceAtLeast(0) * 20).dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerHint(msg: String) {
    Text(msg, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(16.dp))
}

/** [text] with the [indices] characters bolded in the primary color. */
@Composable
private fun highlighted(text: String, indices: List<Int>): AnnotatedString {
    val color = MaterialTheme.colorScheme.primary
    if (indices.isEmpty()) return AnnotatedString(text)
    val set = indices.toSet()
    return buildAnnotatedString {
        text.forEachIndexed { i, c ->
            if (i in set) withStyle(SpanStyle(color = color, fontWeight = FontWeight.Bold)) { append(c) }
            else append(c)
        }
    }
}
