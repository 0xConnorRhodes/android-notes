package com.connor.notes.ui.document

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.connor.notes.org.OrgClock
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Current time, refreshed every 20s so elapsed clock displays tick per minute. */
@Composable
fun rememberClockNow(): LocalDateTime {
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { delay(20_000); now = LocalDateTime.now() } }
    return now
}

private fun startLabel(start: LocalDateTime): String =
    start.format(DateTimeFormatter.ofPattern("HH:mm", Locale.US))

/** Persistent bar at the top of the note the user is clocked into. */
@Composable
fun ClockTopBar(active: OrgClock.Active, onClockOut: () -> Unit) {
    val now = rememberClockNow()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                OrgClock.formatElapsed(active.elapsedMinutes(now)) + "  " + active.title,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                "Clocked in at " + startLabel(active.start),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        // White label (same as the rest of the bar text) inside a pill
        // outline, so the button reads as a button on the green bar. A
        // plain TextButton here rendered its label in the theme primary
        // (dark teal), unreadable on the bar (Connor, 2026-11-29).
        Text(
            "Clock out",
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .border(1.5.dp, MaterialTheme.colorScheme.onSecondaryContainer, RoundedCornerShape(percent = 50))
                .clickable { onClockOut() }
                .padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

/** Bottom strip pinned at the bottom of any other note, Agenda, and the
 *  Notes list, when a clock is running elsewhere. Tap = org-clock-goto.
 *  Height is 51dp: 1.5x the original 34dp strip (Connor, 2026-11-29). */
@Composable
fun ClockBottomStrip(active: OrgClock.Active, onClick: () -> Unit) {
    val now = rememberClockNow()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().height(51.dp)
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .clickable { onClick() }
            .padding(horizontal = 12.dp),
    ) {
        Text(OrgClock.formatElapsed(active.elapsedMinutes(now)), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer)
        Text(active.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSecondaryContainer)
        Text(active.path.substringAfterLast('/'), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Go to clocked task", tint = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}
