package com.connor.notes.ui.document

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions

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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import android.view.Gravity
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import kotlinx.coroutines.launch

/** Reserved height of the "Warning starts …" line: one bodySmall line. The
 *  reservation keeps the sheet's height identical before and after a pick. */
private val WARNING_LINE_HEIGHT = 16.dp

/** Reserved height of the Inserts preview block: label + up to three
 *  monospace lines of preview (the realistic worst case on a phone-width
 *  sheet). Content beyond three lines still grows the block, but the
 *  common 0 → 1–2 line transition — the one that made the overlay jump —
 *  no longer changes the layout. */
private val PREVIEW_BLOCK_HEIGHT = 36.dp

/** Height of one day-cell row. The grid always lays out [GRID_WEEKS] rows
 *  at this height, so the calendar (and everything below it in the sheet)
 *  never changes height between a 5-row and a 6-row month. */
private val DAY_CELL_HEIGHT = 28.dp
private const val GRID_WEEKS = 6
private val CALENDAR_GRID_HEIGHT = DAY_CELL_HEIGHT * GRID_WEEKS

/** Pager range for the month calendar: Jan 1900 .. Dec 2099. */
private val PAGER_BASE_MONTH: YearMonth = YearMonth.of(1900, 1)
private const val PAGER_PAGE_COUNT = 2400

internal fun pagerPageForMonth(month: YearMonth, base: YearMonth = PAGER_BASE_MONTH): Int =
    ((month.year - base.year) * 12 + (month.monthValue - base.monthValue)).coerceIn(0, PAGER_PAGE_COUNT - 1)

internal fun monthForPagerPage(page: Int, base: YearMonth = PAGER_BASE_MONTH): YearMonth =
    base.plusMonths(page.toLong())

/** The Monday-first cells of [month], always exactly 6 weeks (42 cells):
 *  leading and trailing blanks pad short months so every month renders
 *  the same number of rows at the same height. */
internal fun monthGridCells(month: YearMonth): List<LocalDate?> {
    val leading = month.atDay(1).dayOfWeek.value - 1 // Mon = 1 .. Sun = 7
    return List(GRID_WEEKS * 7) { i ->
        val day = i - leading + 1
        if (day in 1..month.lengthOfMonth()) month.atDay(day) else null
    }
}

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
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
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
    val initialMonth = remember {
        YearMonth.from((planning?.scheduled ?: planning?.deadline)?.let {
            LocalDate.of(it.year, it.month, it.day)
        } ?: LocalDate.now())
    }
    // The month is the pager's current page: swiping, the header arrows,
    // and programmatic jumps all move the same state, so they stay in sync.
    val pagerState = rememberPagerState(initialPage = pagerPageForMonth(initialMonth)) { PAGER_PAGE_COUNT }
    val pagerScope = rememberCoroutineScope()
    val calendarMonth = monthForPagerPage(pagerState.currentPage)

    fun goToMonth(month: YearMonth) {
        pagerScope.launch { pagerState.scrollToPage(pagerPageForMonth(month)) }
    }

    fun showSide(which: Int) {
        side = which
        // The newly shown side's calendar aims at its date's month (or the
        // current month when that side is unset) so its day cell is reachable.
        val activeDate = if (which == 1) deadlineSide.date else scheduledSide.date
        goToMonth(YearMonth.from(activeDate ?: LocalDate.now()))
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

    // No downward drag at all (Connor, 2026-11-25, superseding the
    // 2026-11-24 veto). This is deliberately NOT a ModalBottomSheet:
    // material3 1.3.1 (compose BOM 2024.12.01) has no sheetGesturesEnabled
    // switch (verified in the shipped AAR: the ModalBottomSheet signature
    // has no gestures parameter; one appears only in material3 1.4.0),
    // and its sheet is an AnchoredDraggable, so any confirmValueChange
    // veto still lets the sheet follow the finger and bounce back. The
    // v103 resting-offset veto did exactly that on the real phone, and a
    // fast fling from rest was proposed while the sheet still sat at its
    // resting offset, so the veto mistook it for a scrim tap and let a
    // dismissal through. A diagonal month swipe could also be captured
    // as a downward sheet drag.
    //
    // So the sheet is a plain Dialog with a bottom-anchored Surface and
    // NO drag handling anywhere: there is no code path by which a drag
    // or fling, fast or slow, from anywhere on the sheet can move it.
    // Dismissal is the Dialog's own: tapping the scrim (the dimmed area
    // above the sheet, wired to onDismiss below) and the system back
    // gesture (dismissOnBackPress, which calls onDismissRequest).
    // Overscroll is disabled inside so a downward pull cannot stretch
    // the content either.
    //
    // No scrolling either (Connor, 2026-11-25, v105): v104 capped the
    // surface at viewport minus 56dp and scrolled the content inside,
    // and the Insert button stayed clipped at the screen edge on the
    // real phone, in both postures. Two stacked causes: the scroll
    // viewport started below the drag handle, so its bottom sat
    // handle-height below the surface's bottom edge; and the Dialog
    // window never grows past its first composition, so the height
    // the sheet is measured against was roughly half the screen all
    // along (the window is forced to full size below). Scroll-then-tap is also two inputs
    // where one tap should do. So the surface takes the height the
    // content needs, capped only by a minimal 8dp scrim strip at the
    // top, and the content column does not scroll: title, toggle, date
    // line, calendar, time, preview, and the Insert button are all
    // fully visible at once, in the tallest (both dates picked) state
    // too.
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        // The Dialog window's frame is the screen minus the system
        // bars, while its content is measured at the full window
        // height. A sheet sized from the bare constraints therefore
        // overflows the frame's bottom by the status bar's height
        // (the v104 clipping Connor saw on his phone, in both
        // postures). So the sheet sizes itself inside the window's
        // safe-drawing region (padded below, plus the IME bottom while
        // the keyboard is up), which keeps it inside the visible frame
        // — and, while a text field is focused, above the keyboard.
        // The window also has
        // to be forced to fill its frame: left alone it keeps the
        // size of its first composition.
        val dialogView = LocalView.current
        // The Dialog window's visible frame (the screen minus the system
        // bars) is the region the sheet may occupy, but the window's
        // content view is measured TALLER than that frame and placed at
        // the frame's top — the content view hangs past the frame's
        // bottom (fold AVD: content 2423px vs frame 2213px; phone AVD:
        // 2340px vs 2208px). A sheet sized from the bare constraints
        // therefore overflows the frame's bottom by that overhang and
        // its last element lands off the screen (the v104 clipping
        // Connor saw on his phone, in both postures). So the sheet is
        // capped by the visible frame height, read off the decor view
        // below, and the difference (content height - frame height) is
        // padded back out at the bottom. The window also has to be
        // forced to fill its frame: left alone it keeps the size of its
        // first composition.
        var visibleFrameHeightPx by remember { mutableStateOf(0) }
        DisposableEffect(dialogView) {
            var node: android.view.View? = dialogView
            var decor: android.view.View? = null
            while (node != null && decor == null) {
                if (node is DialogWindowProvider) decor = node.window.decorView
                node = node.parent as? android.view.View
            }
            fun readFrame() {
                val rect = android.graphics.Rect()
                decor?.getWindowVisibleDisplayFrame(rect)
                if (rect.height() > 0 && rect.height() != visibleFrameHeightPx) {
                    visibleFrameHeightPx = rect.height()
                }
            }
            readFrame()
            val listener = android.view.View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> readFrame() }
            decor?.addOnLayoutChangeListener(listener)
            onDispose { decor?.removeOnLayoutChangeListener(listener) }
        }
        SideEffect {
            // Walk up: the ComposeView's direct parent is not always
            // the DialogWindowProvider; the first version of this fix
            // cast the parent and silently did nothing.
            var node: android.view.View? = dialogView
            var window: android.view.Window? = null
            while (node != null && window == null) {
                if (node is DialogWindowProvider) window = node.window
                node = node.parent as? android.view.View
            }
            window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            window?.setGravity(Gravity.BOTTOM)
            // Never pan or resize for the IME: with the default pan,
            // closing the keyboard after typing in the Time or Warning
            // field left the window translated, so the sheet (and the
            // Insert button) ended up hundreds of pixels above its
            // resting place. The keyboard is handled by insets
            // instead (below): the sheet pads itself by the IME inset
            // while a field is focused and returns unmoved when the
            // keyboard closes.
            window?.setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
            )
        }
        // Keyboard handling: the window itself never pans or resizes
        // (ADJUST_NOTHING above — the default pan left it translated
        // after the keyboard closed, hundreds of pixels off its
        // resting place). Instead the sheet occupies the visible
        // frame minus the keyboard: with a field focused, the IME
        // inset (frame-relative: the keyboard top is the frame's
        // bottom minus this inset) plus the content-overhang (the
        // content view hangs past the frame's bottom — the same
        // overflow the frame cap above corrects) shrinks the region
        // below, and the bottom-anchored surface rides up with it, so
        // tabs, date line, calendar, fields and Insert all stay on
        // screen while typing. The inset tracks the keyboard's
        // animation, so the sheet moves with it and, with the keyboard
        // down, lands exactly where the v105 frame cap put it.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Content height minus visible-frame height: the pixels the
            // content view hangs past the frame's bottom (0 until the
            // first frame read lands; 0 where the decor matches the
            // frame and no correction is needed).
            val frameOverhang = with(LocalDensity.current) {
                if (visibleFrameHeightPx > 0) {
                    (constraints.maxHeight - visibleFrameHeightPx).toDp()
                } else {
                    0.dp
                }
            }
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.ime)
                    .padding(bottom = frameOverhang),
            ) {
                val sheetMaxHeight = maxHeight - 8.dp
                Box(Modifier.fillMaxSize()) {
                    // Scrim: at least the top 8dp stays scrim (the surface
                    // is height-capped below); tapping it dismisses.
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.32f))
                            .clickable { onDismiss() },
                    )
                    Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .heightIn(max = sheetMaxHeight),
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    tonalElevation = 1.dp,
                ) {
                    Column {
                        // No drag handle (v105): the sheet does not drag,
                        // and the tallest state needs the vertical room
                        // more than it needs the affordance.
                        Spacer(Modifier.height(4.dp))
                        CompositionLocalProvider(LocalOverscrollConfiguration provides null) {
        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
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
                pagerState = pagerState,
                selected = state.date,
                today = today,
                onPrevMonth = {
                    pagerScope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                },
                onNextMonth = {
                    pagerScope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                },
                onPick = { d -> setState(state.copy(date = d)) },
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
            Spacer(Modifier.height(2.dp))
        }
                    }
                }
            }
            }
        }
        }
    }
}

/** One month, org-style Monday-first grid, in a [HorizontalPager]: a
 *  horizontal swipe moves to the previous or next month with the page
 *  following the finger and settling into place; the header arrows move
 *  the same pager, so they stay in sync with swiping. The header and the
 *  weekday row sit outside the pager and the grid area is a fixed
 *  [CALENDAR_GRID_HEIGHT] (always 6 week rows), so the sheet height and
 *  everything below the grid never move when the month changes.
 *  Day cells are Compose-clickable and carry the ISO date as their
 *  contentDescription (stable e2e target). */
@Composable
private fun MonthCalendar(
    month: YearMonth,
    pagerState: PagerState,
    selected: LocalDate?,
    today: LocalDate,
    onPrevMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onPick: (LocalDate) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onPrevMonth, modifier = Modifier.size(40.dp).semantics { contentDescription = "Previous month" }) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null)
            }
            Text(
                month.format(DateTimeFormatter.ofPattern("MMMM yyyy")),
                Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleSmall,
            )
            IconButton(onClick = onNextMonth, modifier = Modifier.size(40.dp).semantics { contentDescription = "Next month" }) {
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
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxWidth().height(CALENDAR_GRID_HEIGHT),
        ) { page ->
            MonthGrid(
                month = monthForPagerPage(page),
                selected = selected,
                today = today,
                onPick = onPick,
            )
        }
    }
}

@Composable
private fun MonthGrid(
    month: YearMonth,
    selected: LocalDate?,
    today: LocalDate,
    onPick: (LocalDate) -> Unit,
) {
    val selColor = MaterialTheme.colorScheme.primaryContainer
    val onSelColor = MaterialTheme.colorScheme.onPrimaryContainer
    val primaryColor = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val dimmed = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    Column(Modifier.fillMaxWidth().height(CALENDAR_GRID_HEIGHT)) {
        for (week in monthGridCells(month).chunked(7)) {
            Row(
                Modifier.fillMaxWidth().height(DAY_CELL_HEIGHT),
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(DAY_CELL_HEIGHT)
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
                                            Modifier.border(1.5.dp, primaryColor, CircleShape)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .clickable { onPick(date) }
                                    .semantics {
                                        contentDescription = date.toString()
                                        stateDescription = when (state) {
                                            PlanningEdit.DayState.past -> "past"
                                            PlanningEdit.DayState.today -> "today"
                                            PlanningEdit.DayState.future -> "future"
                                        }
                                    },
                            ) {
                                Text(
                                    date.dayOfMonth.toString(),
                                    textAlign = TextAlign.Center,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = when {
                                        isSelected -> FontWeight.Bold
                                        isToday -> FontWeight.SemiBold
                                        else -> FontWeight.Normal
                                    },
                                    color = when {
                                        isSelected -> onSelColor
                                        isToday -> primaryColor
                                        isPast -> dimmed
                                        else -> onSurface
                                    },
                                )
                            }
                        } else {
                            Spacer(Modifier.size(DAY_CELL_HEIGHT))
                        }
                    }
                }
            }
        }
    }
}
