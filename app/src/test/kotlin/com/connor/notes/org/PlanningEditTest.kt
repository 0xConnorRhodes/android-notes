package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/** Planning-line read/write rules behind the Schedule/deadline overlay. */
class PlanningEditTest {

    private fun pick(y: Int = 2026, m: Int = 11, d: Int = 16, hour: Int? = null, minute: Int? = null, warn: Int? = null) =
        PlanningEdit.Pick(y, m, d, hour, minute, warn)

    private fun applySection(
        markup: String,
        scheduled: PlanningEdit.Pick? = null,
        deadline: PlanningEdit.Pick? = null,
    ): OrgSection {
        val doc = OrgParser.parse(markup)
        val section = doc.sections.first()
        return PlanningEdit.applyToSection(section, scheduled, deadline)
            ?: throw AssertionError("applyToSection returned null")
    }

    /** serialize the applied section and return (headlineLine, planningLine). */
    private fun linesOf(section: OrgSection): Pair<String, String?> {
        val markup = OrgSerializer.serializeSection(section).trimEnd('\n')
        val ls = markup.split('\n')
        return ls[0] to ls.getOrNull(1)
    }

    // --- creating ----------------------------------------------------------

    @Test
    fun `creating a scheduled line on date only`() {
        val line = PlanningEdit.rewritePlanningLine("", "<2026-11-16 Mon>", null)
        assertEquals("SCHEDULED: <2026-11-16 Mon>", line)
    }

    @Test
    fun `creating with time writes HH MM`() {
        val ts = PlanningEdit.formatTimestamp(pick(hour = 9, minute = 0), null)
        assertEquals("<2026-11-16 Mon 09:00>", ts)
    }

    @Test
    fun `creating deadline with warning days writes suffix`() {
        val ts = PlanningEdit.formatTimestamp(pick(y = 2026, m = 11, d = 26, warn = 5), null)
        assertEquals("<2026-11-26 Thu -5d>", ts)
    }

    @Test
    fun `bare heading with no planning line gets one directly under the heading`() {
        val section = applySection("* bare heading\nsome body\n", scheduled = pick())
        val markup = OrgSerializer.serializeSection(section)
        val ls = markup.split('\n')
        assertEquals("* TODO bare heading", ls[0])
        assertEquals("SCHEDULED: <2026-11-16 Mon>", ls[1])
        // No blank line between the planning line and the body it precedes.
        assertEquals("some body", ls[2])
    }

    @Test
    fun `one insert writes both kinds`() {
        val section = applySection(
            "* task\n",
            scheduled = pick(d = 16),
            deadline = pick(d = 26, warn = 5),
        )
        val markup = OrgSerializer.serializeSection(section)
        val ls = markup.split('\n')
        assertEquals("* TODO task", ls[0])
        assertEquals("SCHEDULED: <2026-11-16 Mon>  DEADLINE: <2026-11-26 Thu -5d>", ls[1])
    }

    // --- replacing ---------------------------------------------------------

    @Test
    fun `replacing one kind leaves the other kind untouched`() {
        val line = PlanningEdit.rewritePlanningLine(
            "SCHEDULED: <2025-01-01 Wed>  DEADLINE: <2025-02-02 Mon>",
            "<2026-11-16 Mon>", null,
        )
        assertEquals("SCHEDULED: <2026-11-16 Mon>  DEADLINE: <2025-02-02 Mon>", line)
    }

    @Test
    fun `replacing both kinds`() {
        val line = PlanningEdit.rewritePlanningLine(
            "SCHEDULED: <2025-01-01 Wed>  DEADLINE: <2025-02-02 Mon>",
            "<2026-11-16 Mon>", "<2026-11-26 Thu>",
        )
        assertEquals("SCHEDULED: <2026-11-16 Mon>  DEADLINE: <2026-11-26 Thu>", line)
    }

    // --- preserving --------------------------------------------------------

    @Test
    fun `closed timestamp on the planning line is preserved`() {
        val section = applySection(
            "* task\nSCHEDULED: <2025-01-01 Wed>  CLOSED: [2025-01-02 Thu 08:00]\n",
            scheduled = pick(),
        )
        val (_, planning) = linesOf(section)
        assertEquals("SCHEDULED: <2026-11-16 Mon>  CLOSED: [2025-01-02 Thu 08:00]", planning)
    }

    @Test
    fun `deadline added before closed on a shared line`() {
        val line = PlanningEdit.rewritePlanningLine(
            "CLOSED: [2025-01-02 Thu 08:00]", null, "<2026-11-26 Thu>",
        )
        assertEquals("DEADLINE: <2026-11-26 Thu>  CLOSED: [2025-01-02 Thu 08:00]", line)
    }

    @Test
    fun `repeater is preserved on a date change`() {
        val ts = PlanningEdit.formatTimestamp(pick(), PlanningEdit.parsePlanningLine("SCHEDULED: <2025-01-01 Wed +1w>").scheduled)
        assertEquals("<2026-11-16 Mon +1w>", ts)
    }

    @Test
    fun `emacs-set warning is preserved when the field is left blank`() {
        val ts = PlanningEdit.formatTimestamp(pick(), PlanningEdit.parsePlanningLine("DEADLINE: <2025-01-01 Wed -3d>").deadline)
        assertEquals("<2026-11-16 Mon -3d>", ts)
    }

    @Test
    fun `repeater and warning both preserved on a deadline date change`() {
        // The overlay prefills time and warning from the existing timestamp,
        // so the pick carries them even though only the date was changed.
        val section = applySection(
            "* task\nDEADLINE: <2025-01-01 Wed 09:30 +1w -3d>\n",
            deadline = pick(d = 26, hour = 9, minute = 30, warn = 3),
        )
        val (_, planning) = linesOf(section)
        assertEquals("DEADLINE: <2026-11-26 Thu 09:30 +1w -3d>", planning)
    }

    @Test
    fun `time toggled off writes date even when the old date had a time`() {
        // Time does NOT carry implicitly: the overlay's prefill carries it;
        // switching the time off is a deliberate choice to write date-only.
        val ts = PlanningEdit.formatTimestamp(
            pick(),
            PlanningEdit.parsePlanningLine("SCHEDULED: <2025-01-01 Wed 09:30 +1w>").scheduled,
        )
        assertEquals("<2026-11-16 Mon +1w>", ts)
    }

    @Test
    fun `picked warning replaces a carried one`() {
        val ts = PlanningEdit.formatTimestamp(pick(warn = 5), PlanningEdit.parsePlanningLine("DEADLINE: <2025-01-01 Wed -3d>").deadline)
        assertEquals("<2026-11-16 Mon -5d>", ts)
    }

    // --- TODO keyword ------------------------------------------------------

    @Test
    fun `bare heading gains TODO when a date is set`() {
        val section = applySection("* bare heading\n", scheduled = pick())
        assertEquals("TODO", section.headline?.keyword)
    }

    @Test
    fun `existing todo state keyword is left alone`() {
        val section = applySection("* TODO already has a state\n", scheduled = pick())
        assertEquals("TODO", section.headline?.keyword)
        val done = applySection("* DONE finished thing\n", deadline = pick())
        assertEquals("DONE", done.headline?.keyword)
    }

    // --- paragraph body integrity ------------------------------------------

    @Test
    fun `body after the planning line is not swallowed when the line is rewritten`() {
        // planning-line-swallows-following-body: planning + following prose
        // parse as ONE paragraph; the rewrite must keep the prose.
        val section = applySection(
            "* TODO task\nSCHEDULED: <2025-01-01 Wed>\nI'll probably need to rebook the flight\n",
            scheduled = pick(),
        )
        val markup = OrgSerializer.serializeSection(section).trimEnd('\n')
        val ls = markup.split('\n')
        assertEquals("SCHEDULED: <2026-11-16 Mon>", ls[1])
        assertEquals("I'll probably need to rebook the flight", ls[2])
    }

    @Test
    fun `inserted planning line merges into a leading body paragraph`() {
        val section = applySection("* task\nfirst body line\n", deadline = pick(d = 26))
        val markup = OrgSerializer.serializeSection(section)
        val ls = markup.split('\n')
        assertEquals("* TODO task", ls[0])
        assertEquals("DEADLINE: <2026-11-26 Thu>", ls[1])
        assertEquals("first body line", ls[2])
    }

    @Test
    fun `no picks is a no-op`() {
        val doc = OrgParser.parse("* task\n")
        assertNull(PlanningEdit.applyToSection(doc.sections.first(), null, null))
    }

    // --- calendar day states ----------------------------------------------

    @Test
    fun `a day before today is past`() {
        assertEquals(
            PlanningEdit.DayState.past,
            PlanningEdit.dayState(LocalDate.of(2026, 11, 15), LocalDate.of(2026, 11, 18)),
        )
    }

    @Test
    fun `today is today`() {
        assertEquals(
            PlanningEdit.DayState.today,
            PlanningEdit.dayState(LocalDate.of(2026, 11, 18), LocalDate.of(2026, 11, 18)),
        )
    }

    @Test
    fun `a day after today is future`() {
        assertEquals(
            PlanningEdit.DayState.future,
            PlanningEdit.dayState(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 18)),
        )
    }

    @Test
    fun `day state is relative to today not the displayed month`() {
        val today = LocalDate.of(2026, 11, 18)
        // A past month is all-past, a future month all-future, regardless of
        // which month the calendar is showing.
        assertEquals(PlanningEdit.DayState.past, PlanningEdit.dayState(LocalDate.of(2026, 10, 31), today))
        assertEquals(PlanningEdit.DayState.past, PlanningEdit.dayState(LocalDate.of(2025, 1, 1), today))
        assertEquals(PlanningEdit.DayState.future, PlanningEdit.dayState(LocalDate.of(2026, 12, 1), today))
        assertEquals(PlanningEdit.DayState.future, PlanningEdit.dayState(LocalDate.of(2027, 6, 15), today))
    }

    // --- preview ------------------------------------------------------------

    @Test
    fun `preview shows the exact line insert will write`() {
        val doc = OrgParser.parse("* task\nSCHEDULED: <2025-01-01 Wed>  CLOSED: [2025-01-02 Thu]\n")
        val preview = PlanningEdit.previewPlanningLine(
            doc.sections.first(),
            pick(d = 16),
            PlanningEdit.Pick(2026, 11, 26, 9, 0, 5),
        )
        assertEquals(
            "SCHEDULED: <2026-11-16 Mon>  DEADLINE: <2026-11-26 Thu 09:00 -5d>  CLOSED: [2025-01-02 Thu]",
            preview,
        )
    }

    // --- read helpers -------------------------------------------------------

    @Test
    fun `parse planning line extracts timestamps and warning days`() {
        val p = PlanningEdit.parsePlanningLine("SCHEDULED: <2026-01-05 Mon 09:30 +1w>  DEADLINE: <2026-01-10 Fri -3d>")
        assertEquals(2026, p.scheduled?.year)
        assertEquals(9, p.scheduled?.hour)
        assertEquals("+1w", p.scheduled?.repeater)
        assertEquals("-3d", p.deadline?.warning)
        assertEquals(3, PlanningEdit.warningDaysOf(p.deadline))
        assertNull(PlanningEdit.warningDaysOf(p.scheduled))
        assertNull(p.closed)
    }

    @Test
    fun `warning start is deadline minus days`() {
        val start = PlanningEdit.warningStart(pick(y = 2026, m = 11, d = 26), 5)
        assertEquals("2026-11-21", start.toString())
    }

    // --- time field -------------------------------------------------------

    @Test
    fun `bare 4 digit entry parses as 24 hour time`() {
        assertEquals(LocalTime.of(9, 30), PlanningEdit.parseTimeField("0930"))
        assertEquals(LocalTime.of(16, 45), PlanningEdit.parseTimeField("1645"))
        assertEquals(LocalTime.of(0, 5), PlanningEdit.parseTimeField("0005"))
        assertEquals(LocalTime.of(23, 59), PlanningEdit.parseTimeField("2359"))
    }

    @Test
    fun `colon form still parses`() {
        assertEquals(LocalTime.of(9, 30), PlanningEdit.parseTimeField("09:30"))
        assertEquals(LocalTime.of(16, 45), PlanningEdit.parseTimeField("16:45"))
        assertEquals(LocalTime.of(0, 5), PlanningEdit.parseTimeField("00:05"))
    }

    @Test
    fun `partial and invalid entries parse to null`() {
        assertNull(PlanningEdit.parseTimeField(""))
        assertNull(PlanningEdit.parseTimeField("09"))
        assertNull(PlanningEdit.parseTimeField("093"))
        assertNull(PlanningEdit.parseTimeField("ab:cd"))
        // Out of range: not a time (the field keeps showing the digits).
        assertNull(PlanningEdit.parseTimeField("9999"))
        assertNull(PlanningEdit.parseTimeField("0999"))
        assertNull(PlanningEdit.parseTimeField("2360"))
    }

    @Test
    fun `time field renders the auto colon`() {
        assertEquals("", PlanningEdit.formatTimeField(""))
        assertEquals("0", PlanningEdit.formatTimeField("0"))
        assertEquals("09", PlanningEdit.formatTimeField("09"))
        assertEquals("09:3", PlanningEdit.formatTimeField("093"))
        assertEquals("09:30", PlanningEdit.formatTimeField("0930"))
        assertEquals("16:45", PlanningEdit.formatTimeField("1645"))
    }

    @Test
    fun `typed colon collapses to the bare digit form`() {
        // The field's digit filter drops typed colons, so "09:30" typed
        // char-by-char reduces to "0930" — same parse either way.
        val typed = "09:30".filter { it.isDigit() }
        assertEquals("0930", typed)
        assertEquals(LocalTime.of(9, 30), PlanningEdit.parseTimeField(typed))
    }

    @Test
    fun `timestamp with parsed time writes HH MM`() {
        val time = PlanningEdit.parseTimeField("1645")!!
        val ts = PlanningEdit.formatTimestamp(
            pick(d = 16, hour = time.hour, minute = time.minute), null,
        )
        assertEquals("<2026-11-16 Mon 16:45>", ts)
    }

    @Test
    fun `day names are org weekday abbreviations`() {
        assertEquals("<2026-11-16 Mon>", PlanningEdit.formatTimestamp(pick(d = 16), null))
        assertEquals("<2026-11-17 Tue>", PlanningEdit.formatTimestamp(pick(d = 17), null))
        assertEquals("<2026-11-22 Sun>", PlanningEdit.formatTimestamp(pick(d = 22), null))
    }

    @Test
    fun `headline planning is refreshed after apply`() {
        val section = applySection("* task\nSCHEDULED: <2025-01-01 Wed>\n", scheduled = pick(hour = 8, minute = 15))
        assertEquals(2026, section.headline?.planning?.scheduled?.year)
        assertEquals(8, section.headline?.planning?.scheduled?.hour)
        assertFalse(section.headline?.planning.toString().contains("2025-01-01"))
        assertTrue(section.headline?.planning.toString().contains("2026-11-16"))
    }
}
