package com.connor.notes.ui.agenda

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.connor.notes.NotesApp
import com.connor.notes.org.AgendaEntry
import com.connor.notes.org.agendaEntries
import com.connor.notes.org.OrgParser
import com.connor.notes.org.applyDefaultVisibility
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Aggregated agenda across all synced notes — upcoming SCHEDULED/DEADLINE
 *  items, expanded for repeaters. Mirrors the original's agenda (though the original app renders
 *  it per-file; here it's cross-note since notes are the sync unit). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgendaScreen(
    app: NotesApp,
    onOpenNote: (path: String) -> Unit,
    onBack: () -> Unit,
) {
    val entries = remember { mutableStateListOf<AgendaEntry>() }
    val df = remember { SimpleDateFormat("EEE yyyy-MM-dd HH:mm", Locale.getDefault()) }

    LaunchedEffect(Unit) {
        val sync = app.sync ?: return@LaunchedEffect
        val notes = withContext(Dispatchers.IO) { sync.listNotes() }
        val now = Calendar.getInstance()
        val all = mutableListOf<AgendaEntry>()
        for (note in notes) {
            try {
                val text = withContext(Dispatchers.IO) { note.file.readText() }
                val doc = withContext(Dispatchers.Default) { OrgParser.parse(text).also { applyDefaultVisibility(it) } }
                all += doc.agendaEntries(note.path, now)
            } catch (_: Exception) { /* skip unparseable note */ }
        }
        entries.clear()
        entries.addAll(all.sortedBy { it.when_.timeInMillis })
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Agenda") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (entries.isEmpty()) {
                Text(
                    "No upcoming scheduled or deadline items.",
                    Modifier.padding(24.dp),
                    color = MaterialTheme.colorScheme.outline,
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(entries, key = { "${it.sourcePath}-${it.title}-${it.when_.timeInMillis}" }) { e ->
                        ListItem(
                            headlineContent = { Text(e.title) },
                            supportingContent = {
                                Text("${e.sourceName} · ${df.format(Date(e.when_.timeInMillis))}",
                                    style = MaterialTheme.typography.bodySmall)
                            },
                            trailingContent = {
                                Text(
                                    when (e.type) {
                                        AgendaEntry.Type.scheduled -> "SCHED"
                                        AgendaEntry.Type.deadline -> "DUE"
                                        AgendaEntry.Type.timestamp -> "TIME"
                                    },
                                    color = if (e.type == AgendaEntry.Type.deadline)
                                        MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}
