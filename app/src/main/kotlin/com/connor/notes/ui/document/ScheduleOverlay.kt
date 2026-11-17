package com.connor.notes.ui.document

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.connor.notes.org.OrgSection
import com.connor.notes.org.OrgTimestamp
import com.connor.notes.org.PlanningEdit
import com.connor.notes.org.rawTitle
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Per-heading Schedule/deadline overlay (swipe-left heading menu →
 *  Schedule). A Scheduled/Deadline toggle switches sides; each side keeps
 *  its own picked date and optional time across the switch, and one Insert
 *  writes both. Opens prefilled from whatever the heading already carries.
 *
 *  [onInsert] applies the picks and returns null on success or the raw
 *  error text to show (Connor's standing preference: system errors are
 *  shown, never paraphrased away). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleOverlay(
    section: OrgSection,
    onInsert: (scheduled: PlanningEdit.Pick?, deadline: PlanningEdit.Pick?) -> String?,
    onDismiss: () -> Unit,
) {
    val planning = section.headline?.planning

    // One side's editor state. Kept per side (not replaced on switch) so the
    // other side's picks survive toggling back and forth.
    data class SideState(
        val date: LocalDate? = null,
        val time: LocalTime? = null,
        val warnDays: String = "",
    )

    fun fromTimestamp(ts: OrgTimestamp?): SideState {
        val hour = ts?.hour
        val minute = ts?.minute
        return SideState(
            date = ts?.let { LocalDate.of(it.year, it.month, it.day) },
            time = if (hour != null && minute != null) LocalTime.of(hour, minute) else null,
            warnDays = PlanningEdit.warningDaysOf(ts)?.toString() ?: "",
        )
    }

    var scheduledSide by remember { mutableStateOf(fromTimestamp(planning?.scheduled)) }
    var deadlineSide by remember { mutableStateOf(fromTimestamp(planning?.deadline)) }
    var side by remember { mutableStateOf(0) } // 0 = Scheduled (overlay always opens there)
    var dateDialog by remember { mutableStateOf(false) }
    var timeDialog by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun pick(sideState: SideState): PlanningEdit.Pick? {
        val d = sideState.date ?: return null
        return PlanningEdit.Pick(
            year = d.year, month = d.monthValue, day = d.dayOfMonth,
            hour = sideState.time?.hour, minute = sideState.time?.minute,
            warningDays = sideState.warnDays.trim().toIntOrNull(),
        )
    }

    val scheduledPick = pick(scheduledSide)
    val deadlinePick = pick(deadlineSide)
    val preview = remember(scheduledSide, deadlineSide) {
        PlanningEdit.previewPlanningLine(section, scheduledPick, deadlinePick)
    }
    val warnDays = deadlineSide.warnDays.trim().toIntOrNull()
    val warningStart = deadlinePick?.let { p -> warnDays?.let { PlanningEdit.warningStart(p, it) } }

    // The active side's state and its setter — outer scope so the platform
    // dialogs (composed outside the sheet) can update the right side. A
    // dialog is modal, so the side cannot change while one is open.
    val showDeadline = side == 1
    val state = if (showDeadline) deadlineSide else scheduledSide
    val setState: (SideState) -> Unit = { if (showDeadline) deadlineSide = it else scheduledSide = it }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                section.rawTitle ?: "Schedule",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
            )

            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = side == 0,
                    onClick = { side = 0 },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    label = { Text("Scheduled") },
                )
                SegmentedButton(
                    selected = side == 1,
                    onClick = { side = 1 },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    label = { Text("Deadline") },
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CalendarMonth, contentDescription = null)
                Spacer(Modifier.width(12.dp))
                TextButton(
                    onClick = { dateDialog = true },
                    modifier = Modifier.semantics { contentDescription = "Pick date" },
                ) {
                    Text(
                        state.date?.format(DateTimeFormatter.ofPattern("eee yyyy-MM-dd")) ?: "Pick date",
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Schedule, contentDescription = null)
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = state.time != null,
                    onCheckedChange = { on -> if (on) timeDialog = true else setState(state.copy(time = null)) },
                )
                Spacer(Modifier.width(12.dp))
                TextButton(
                    onClick = { timeDialog = true },
                    enabled = state.time != null,
                    modifier = Modifier.semantics { contentDescription = "Pick time" },
                ) {
                    Text(state.time?.toString() ?: "no time")
                }
            }

            if (showDeadline) {
                OutlinedTextField(
                    value = deadlineSide.warnDays,
                    onValueChange = { v ->
                        // Days number only; blank means "org's default 14-day warning".
                        deadlineSide = deadlineSide.copy(warnDays = v.filter { it.isDigit() }.take(4))
                    },
                    label = { Text("Warning days (optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                warningStart?.let {
                    Text(
                        "Warning starts $it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }

            if (preview != null) {
                Column {
                    Text("Inserts:", style = MaterialTheme.typography.labelSmall)
                    Text(
                        preview,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            Button(
                onClick = {
                    error = onInsert(scheduledPick, deadlinePick)
                    if (error == null) onDismiss()
                },
                enabled = scheduledPick != null || deadlinePick != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Insert")
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (dateDialog) {
        DateDialog(
            initial = state.date ?: LocalDate.now(),
            onPick = { d ->
                dateDialog = false
                setState(state.copy(date = d))
            },
            onDismiss = { dateDialog = false },
        )
    }
    if (timeDialog) {
        TimeDialog(
            initial = state.time ?: LocalTime.of(9, 0),
            onPick = { t ->
                timeDialog = false
                setState(state.copy(time = t))
            },
            onDismiss = { timeDialog = false },
        )
    }
}

/** Platform calendar picker. Shows once per composition; [onDismiss] (cancel
 *  button or back) clears the caller's flag so "Pick date" can open it again
 *  — a flag left true would swallow the next tap. */
@Composable
private fun DateDialog(
    initial: LocalDate,
    onPick: (LocalDate) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        val dlg = DatePickerDialog(
            context,
            { _, y, m, d -> onPick(LocalDate.of(y, m + 1, d)) },
            initial.year,
            initial.monthValue - 1,
            initial.dayOfMonth,
        )
        dlg.setOnDismissListener { onDismiss() }
        dlg.show()
    }
}

/** Platform clock picker, 24h (org timestamps are 24h). */
@Composable
private fun TimeDialog(
    initial: LocalTime,
    onPick: (LocalTime) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        val dlg = TimePickerDialog(
            context,
            { _, h, m -> onPick(LocalTime.of(h, m)) },
            initial.hour,
            initial.minute,
            true,
        )
        dlg.setOnDismissListener { onDismiss() }
        dlg.show()
    }
}
