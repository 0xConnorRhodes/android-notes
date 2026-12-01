package com.connor.notes.ui.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.connor.notes.org.HeadingTags

/** Tag picker (design B1): a stay-open checklist in one bottom sheet.
 *
 *  Lists every tag already used on any heading in the file, fuzzy
 *  filtered by the search field (separator-insensitive: `datatypes`
 *  matches `data_types`). Tapping rows checks and unchecks them; the
 *  checked tags show as chips at the top, in check order. Text that is
 *  not an existing tag offers a create row that adds it to the checked
 *  selection. Tags already on the target heading are shown checked and
 *  disabled, so they can never be added twice. One Insert button
 *  applies every checked tag at once; Cancel and dismiss apply none. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TagPickerSheet(
    content: String,
    cursor: Int,
    onInsert: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val target = remember(content, cursor) { HeadingTags.targetHeading(content, cursor) }
    val allTags = remember(content) { HeadingTags.collectTags(content) }
    val onHeading = remember(target) { target?.tags ?: emptyList() }
    var query by remember { mutableStateOf("") }
    var checked by remember { mutableStateOf<List<String>>(emptyList()) }
    val searchFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { runCatching { searchFocus.requestFocus() } }

    fun toggle(tag: String) {
        checked = if (checked.any { it.equals(tag, ignoreCase = true) }) {
            checked.filterNot { it.equals(tag, ignoreCase = true) }
        } else {
            checked + tag
        }
    }

    val shown = remember(allTags, query) {
        allTags.filter { HeadingTags.tagFuzzyMatches(query, it) }
    }
    val candidate = remember(query, allTags, onHeading, checked) {
        val c = HeadingTags.normalizeTag(query)
        if (c == null) null
        else if (allTags.any { it.equals(c, ignoreCase = true) }) null
        else if (onHeading.any { it.equals(c, ignoreCase = true) }) null
        else if (checked.any { it.equals(c, ignoreCase = true) }) null
        else c
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(
                "Add tags",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            if (target == null) {
                Text(
                    "No heading above the cursor",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                }
                return@Column
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .focusRequester(searchFocus)
                    .semantics { contentDescription = "Tag picker search" },
                placeholder = { Text("Search or new tag") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, contentDescription = "Clear") }
                    }
                },
                singleLine = true,
            )
            if (checked.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    checked.forEach { tag ->
                        FilterChip(
                            selected = true,
                            onClick = { toggle(tag) },
                            label = { Text(tag) },
                            modifier = Modifier.semantics { contentDescription = "Checked tag $tag" },
                        )
                    }
                }
            }
            if (candidate != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .clickable { checked = checked + candidate; query = "" }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .semantics { contentDescription = "Add new tag $candidate" },
                ) {
                    Icon(Icons.Filled.Add, null)
                    Text(
                        "Add new tag \"$candidate\"",
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            when {
                allTags.isEmpty() && candidate == null -> TagPickerHint("No tags in this note yet. Type a name to create one.")
                shown.isEmpty() && candidate == null -> TagPickerHint("No tags match.")
                else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(shown, key = { it.lowercase() }) { tag ->
                        val already = onHeading.any { it.equals(tag, ignoreCase = true) }
                        val isChecked = already || checked.any { it.equals(tag, ignoreCase = true) }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                                .clickable(enabled = !already) { toggle(tag) }
                                .padding(end = 16.dp),
                        ) {
                            Checkbox(checked = isChecked, onCheckedChange = if (already) null else { _ -> toggle(tag) })
                            Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (already) {
                                Text(
                                    "already on heading",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Button(
                    enabled = checked.isNotEmpty(),
                    onClick = { onInsert(checked) },
                    modifier = Modifier.padding(start = 8.dp),
                ) { Text("Insert") }
            }
        }
    }
}

@Composable
private fun TagPickerHint(msg: String) {
    Text(msg, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(16.dp))
}
