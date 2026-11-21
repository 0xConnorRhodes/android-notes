package com.connor.notes.ui.document

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.connor.notes.org.OrgSection
import com.connor.notes.org.OrgTimestamp
import com.connor.notes.org.PlanningEdit
import com.connor.notes.org.rawTitle
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as JavaTextStyle
import java.util.Locale

/** Reserved height of the "Warning starts …" line: one bodySmall line. The
 *  reservation keeps the sheet's height identical before and after a pick. */
private val WARNING_LINE_HEIGHT = 22.dp

/** Reserved height of the Inserts preview block: label + up to three
 *  monospace lines of preview (the realistic worst case on a phone-width
 *  sheet). Content beyond three lines still grows the block, but the
 *  common 0 → 1–2 line transition — the one that made the overlay jump —
 *  no longer changes the layout. */
private val PREVIEW_BLOCK_HEIGHT = 64.dp

/** One side's editor state in the overlay. Held per side (not replaced on
 *  switch) so the other side's picks survive toggling back and forth. */
private data class SideState(
    val date: LocalDate? = null,
    /** Raw digits typed into the time field, "HHmm" ("" = no time). */
    val timeDigits: String = "",
    val warnDays: String = "",
) {
    val time: LocalTime?
        get() = PlanningEdit.parseTimeField(timeDigits)

    fun displayTime(): String = PlanningEdit.formatTimeField(timeDigits)
}

private fun fromTimestamp(ts: OrgTimestamp?): SideState {
    val hour = ts?.hour
    val minute = ts?.minute
    return SideState(
        date = ts?.let { LocalDate.of(it.year, it.month, it.day) },
        timeDigits = if (hour != null && minute != null) "%02d%02d".format(hour, minute) else "",
        warnDays = PlanningEdit.warningDaysOf(ts)?.toString() ?: "",
    )
}

/** Per-heading Schedule/deadline overlay (swipe-left heading menu →
 *  Schedule). A Scheduled/Deadline toggle switches sides; each side keeps
 *  its own picked date and optional time across the switch, and one Insert
 *  writes both. Opens prefilled from whatever the heading already carries.
 *
 *  The date picker is an inline month calendar and the time is a plain
 *  HH:MM field — both Compose, so e2e taps and dumps behave like every
 *  other surface (the platform pickers' calendar cells ignore injected
 *  taps on this emulator, found the hard way 2026-11-17).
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

    var scheduledSide by remember { mutableStateOf(fromTimestamp(planning?.scheduled)) }
    var deadlineSide by remember { mutableStateOf(fromTimestamp(planning?.deadline)) }
    var side by remember { mutableStateOf(0) } // 0 = Scheduled (overlay always opens there)
    // The calendar is a permanent part of the overlay: expanded on open, on
    // every pick, and on side switches — never folded away.
    var error by remember { mutableStateOf<String?>(null) }

    // The active side's state and its setter (a plain `val` so the calendar
    // and time field below write the right side).
    val showDeadline = side == 1
    val state = if (showDeadline) deadlineSide else scheduledSide
    val setState: (SideState) -> Unit = { if (showDeadline) deadlineSide = it else scheduledSide = it }

    val today = remember { LocalDate.now() }
    // The calendar opens on the month of the prefilled side's date (the
    // scheduled one when both exist), else the current month — so the day
    // cell the user is most likely to tap is on screen immediately.
    var calendarMonth by remember {
        mutableStateOf(YearMonth.from((planning?.scheduled ?: planning?.deadline)?.let {
            LocalDate.of(it.year, it.month, it.day)
        } ?: LocalDate.now()))
    }

    fun showSide(which: Int) {
        side = which
        // The newly shown side's calendar aims at its date's month (or the
        // current month when that side is unset) so its day cell is reachable.
        val activeDate = if (which == 1) deadlineSide.date else scheduledSide.date
        calendarMonth = YearMonth.from(activeDate ?: LocalDate.now())
    }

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

    // Full-height sheet: at the default partial detent the folded-posture
    // sheet cap cut the calendar cells below the fold (untappable).
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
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
                    onClick = { showSide(0) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    label = { Text("Scheduled") },
                )
                SegmentedButton(
                    selected = side == 1,
                    onClick = { showSide(1) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    label = { Text("Deadline") },
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CalendarMonth, contentDescription = null)
                Spacer(Modifier.width(12.dp))
                Text(
                    state.date?.format(DateTimeFormatter.ofPattern("eee yyyy-MM-dd"))
                        ?: "No date picked",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            // Always on screen: tapping a day re-picks in place, with the
            // calendar visible throughout.
            MonthCalendar(
                month = calendarMonth,
                selected = state.date,
                today = today,
                onPrevMonth = { calendarMonth = calendarMonth.minusMonths(1) },
                onNextMonth = { calendarMonth = calendarMonth.plusMonths(1) },
                onPick = { d ->
                    setState(state.copy(date = d))
                    calendarMonth = YearMonth.from(d)
                },
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Schedule, contentDescription = null)
                Spacer(Modifier.width(12.dp))
                OutlinedTextField(
                    value = state.displayTime(),
                    onValueChange = { raw ->
                        setState(state.copy(timeDigits = raw.filter { it.isDigit() }.take(4)))
                    },
                    label = { Text("Time (HH:MM, 24h; blank = none)") },
                    placeholder = { Text("e.g. 09:30") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = "Time field" },
                )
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Warning field" },
                )
                // Reserve the line's height: the text appears on the first
                // valid pick, and an appearing line grows the sheet, pushing
                // everything above it up.
                Box(Modifier.heightIn(min = WARNING_LINE_HEIGHT)) {
                    warningStart?.let {
                        Text(
                            "Warning starts $it",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                }
            }

            // Always composed with reserved height: the preview populates on
            // the first pick; without the reservation the sheet grows upward
            // and the calendar and everything above it visibly jump.
            Column(Modifier.heightIn(min = PREVIEW_BLOCK_HEIGHT)) {
                Text("Inserts:", style = MaterialTheme.typography.labelSmall)
                Text(
                    preview ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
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
}

/** One month, org-style Monday-first grid. Day cells are Compose-clickable
 *  and carry the ISO date as their contentDescription (stable e2e target). */
@Composable
private fun MonthCalendar(
    month: YearMonth,
    selected: LocalDate?,
    today: LocalDate,
    onPrevMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onPick: (LocalDate) -> Unit,
) {
    val selColor = MaterialTheme.colorScheme.primaryContainer
    val onSelColor = MaterialTheme.colorScheme.onPrimaryContainer
    val primaryColor = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val dimmed = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onPrevMonth, modifier = Modifier.semantics { contentDescription = "Previous month" }) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null)
            }
            Text(
                month.format(DateTimeFormatter.ofPattern("MMMM yyyy")),
                Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleSmall,
            )
            IconButton(onClick = onNextMonth, modifier = Modifier.semantics { contentDescription = "Next month" }) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            }
        }
        Row(Modifier.fillMaxWidth()) {
            for (dow in 1..7) {
                Text(
                    java.time.DayOfWeek.of(dow).getDisplayName(JavaTextStyle.SHORT, Locale.ENGLISH),
                    Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val firstDow = month.atDay(1).dayOfWeek.value // Mon = 1 … Sun = 7
        val leading = firstDow - 1
        val cells: List<LocalDate?> = List(leading) { null } +
            (1..month.lengthOfMonth()).map { month.atDay(it) }
        for (week in cells.chunked(7)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                for (i in 0 until 7) {
                    val date = week.getOrNull(i)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if (date != null) {
                            val isSelected = date == selected
                            // Relative to today, not the displayed month: a
                            // future month is all-future, a past month all-past.
                            val state = PlanningEdit.dayState(date, today)
                            val isToday = state == PlanningEdit.DayState.today
                            val isPast = state == PlanningEdit.DayState.past
                            val textStyle = when {
                                isSelected -> FontWeight.Bold
                                isToday -> FontWeight.SemiBold
                                else -> FontWeight.Normal
                            }
                            Text(
                                date.dayOfMonth.toString(),
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = textStyle,
                                color = when {
                                    isSelected -> onSelColor
                                    isToday -> primaryColor
                                    isPast -> dimmed
                                    else -> onSurface
                                },
                                modifier = Modifier
                                    .clickable { onPick(date) }
                                    .semantics {
                                        contentDescription = date.toString()
                                        stateDescription = when (state) {
                                            PlanningEdit.DayState.past -> "past"
                                            PlanningEdit.DayState.today -> "today"
                                            PlanningEdit.DayState.future -> "future"
                                        }
                                    }
                                    .then(
                                        if (isSelected) {
                                            Modifier.background(selColor, CircleShape)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .then(
                                        // Today keeps a ring in the shown state:
                                        // alone it marks today; around the filled
                                        // selected cell both states stay readable.
                                        if (isToday) {
                                            Modifier.border(
                                                1.5.dp,
                                                primaryColor,
                                                CircleShape,
                                            )
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .padding(10.dp),
                            )
                        } else {
                            Spacer(Modifier.height(40.dp))
                        }
                    }
                }
            }
        }
    }
}
