package com.connor.notes.ui.document

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgSection
import com.connor.notes.org.refileTargets
import com.connor.notes.org.parentOf
import com.connor.notes.org.pathTo
import com.connor.notes.org.subtreeContains
import com.connor.notes.org.toPlainText

/** Searchable, indented outline of EVERY heading in the file for picking a
 *  refile destination. Document order, ignoring folding and narrowing — from
 *  the narrow view it still lists the entire file. Each row shows the
 *  heading's title plus its ancestor path in smaller text ("channels >
 *  archived") so duplicate titles can be told apart.
 *
 *  Validity (the refile spec):
 *  - the heading being moved and its descendants are HIDDEN entirely;
 *  - the heading's current parent is shown grayed-out and not pickable (the
 *    outline still reads complete; refile-to-reorder is not supported);
 *  - the "Top level" entry is grayed-out when the heading is already at top
 *    level.
 *
 *  Tapping a valid target moves immediately — no confirmation dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefilePicker(
    doc: OrgDocument,
    moving: OrgSection,
    onPick: (destination: OrgSection?) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val currentParent = remember(doc, moving) { doc.parentOf(moving) }
    val movingIsTopLevel = remember(doc, moving) { (doc.pathTo(moving)?.size ?: 2) == 1 }
    val eligible = remember(doc, moving) {
        doc.refileTargets().filter { t ->
            t.section !== moving && !subtreeContains(moving, t.section)
        }
    }
    val shown = remember(doc, moving, eligible, query) {
        if (query.isBlank()) eligible
        else eligible.filter { t ->
            t.section.headline?.toPlainText()?.contains(query, ignoreCase = true) == true ||
                t.pathLabel.contains(query, ignoreCase = true)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = {
                        Column {
                            Text("Refile", style = MaterialTheme.typography.titleMedium)
                            Text(
                                moving.headline?.toPlainText().orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Filled.Close, contentDescription = "Close")
                        }
                    },
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    placeholder = { Text("Search headings") },
                    singleLine = true,
                )
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state = rememberLazyListState()) {
                    item {
                        RefileRow(
                            title = "Top level",
                            path = "the end of the note",
                            iconDesc = "Top level",
                            enabled = !movingIsTopLevel,
                            indent = 0,
                            onClick = { onPick(null) },
                        )
                    }
                    items(shown.size, key = { i -> shown[i].section.hashCode().toString() + i }) { i ->
                        val t = shown[i]
                        RefileRow(
                            title = t.section.headline?.toPlainText().orEmpty(),
                            path = t.pathLabel,
                            iconDesc = null,
                            enabled = t.section !== currentParent,
                            indent = (t.section.headline?.level ?: 1) - 1,
                            onClick = { onPick(t.section) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RefileRow(
    title: String,
    path: String,
    iconDesc: String?,
    enabled: Boolean,
    indent: Int,
    onClick: () -> Unit,
) {
    val titleColor = if (enabled) MaterialTheme.colorScheme.onSurface
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    val pathColor = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = (16 + indent * 20).dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (iconDesc != null) {
                Icon(
                    Icons.Filled.VerticalAlignTop,
                    contentDescription = null, // decorative; the title text labels the row
                    tint = titleColor,
                    modifier = Modifier.padding(end = 6.dp).alpha(0.8f),
                )
                Spacer(Modifier.width(2.dp))
            }
            Text(
                title,
                color = titleColor,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (path.isNotBlank()) {
            Text(
                path,
                color = pathColor,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }
}
