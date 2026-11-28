package com.connor.notes.notifications

import com.connor.notes.org.AgendaEntry
import com.connor.notes.org.OrgParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** JVM unit tests for the exact-alarm agenda planner: timed tasks fire at
 *  their time, date-only tasks at the 08:00 default (configurable), repeaters
 *  produce the next occurrence only, DONE/CLOSED/rescheduled entries drop
 *  out, and catch-up stays bounded to the same local day.
 *  Run on the build machine with `./gradlew :app:test`. */
class AgendaAlarmPlannerTest {

    private lateinit var now: Calendar

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        now = cal(2026, 11, 24, 8, 0) // Tue 2026-11-24 08:00 EST
    }

    private fun cal(y: Int, mo: Int, d: Int, h: Int, mi: Int): Calendar =
        Calendar.getInstance().apply {
            clear(); set(y, mo - 1, d, h, mi, 0); set(Calendar.MILLISECOND, 0)
        }

    private fun note(vararg sections: String): List<Pair<String, String>> =
        listOf("agenda.org" to sections.joinToString("\n"))

    // --- whole-vault scan gate ---------------------------------------------

    @Test
    fun notesWithoutAPlanningKeywordAreSkippedAndChangeNothing() {
        // A note can only plan a reminder if it carries the literal keyword
        // the parser lifts timestamps from; anything else is skipped whole.
        assertFalse(AgendaAlarmPlanner.hasPlanningLine("* TODO nothing dated\njust body text\n"))
        assertFalse(AgendaAlarmPlanner.hasPlanningLine("CLOSED: [2026-11-24 Tue]\n"))
        // Case-sensitive, exactly like the parser: a lowercase line lifts nothing.
        assertFalse(AgendaAlarmPlanner.hasPlanningLine("* TODO a\nscheduled: <2026-11-24 Tue 09:00>\n"))
        assertTrue(AgendaAlarmPlanner.hasPlanningLine("* TODO a\nSCHEDULED: <2026-11-24 Tue 09:00>\n"))
        assertTrue(AgendaAlarmPlanner.hasPlanningLine("* TODO a\nDEADLINE: <2026-11-24 Tue>\n"))

        // The plan over a mixed vault equals the plan over its dated notes.
        val dated = "a.org" to "* TODO Review PR\nSCHEDULED: <2026-11-24 Tue 09:00>"
        val undated = listOf(
            "b.org" to "* TODO nothing scheduled",
            "c.org" to "CLOSED: [2026-11-24 Tue]",
            "d.org" to "* TODO a\nscheduled: <2026-11-24 Tue 09:00>",
        )
        assertEquals(AgendaAlarmPlanner.plan(listOf(dated), now), AgendaAlarmPlanner.plan(listOf(dated) + undated, now))
    }

    // --- timed tasks -------------------------------------------------------

    @Test
    fun timedTaskFiresAtScheduledTime() {
        val plan = AgendaAlarmPlanner.plan(
            note("* TODO Review PR\nSCHEDULED: <2026-11-24 Tue 09:00>"), now,
        )
        assertEquals(1, plan.size)
        assertEquals(cal(2026, 11, 24, 9, 0).timeInMillis, plan[0].notifyAtMillis)
        assertEquals("Review PR", plan[0].title)
        assertEquals(AgendaEntry.Type.scheduled, plan[0].type)
    }

    @Test
    fun timedTaskNeverFiresEarly_noLeadTime() {
        // The alarm path has no lead time: the notify time IS the scheduled time.
        val plan = AgendaAlarmPlanner.plan(
            note("* TODO Review PR\nSCHEDULED: <2026-11-24 Tue 09:00>"), now,
        )
        // 08:00 (now) < notify 09:00: notification would arrive in exactly
        // 60 min, not 60-minus-lead.
        assertEquals(3600_000L, plan[0].notifyAtMillis - now.timeInMillis)
    }

    @Test
    fun deadlineEntriesCarryDueType() {
        val plan = AgendaAlarmPlanner.plan(
            note("* TODO File taxes\nDEADLINE: <2026-11-25 Wed 17:30>"), now,
        )
        assertEquals(1, plan.size)
        assertEquals(AgendaEntry.Type.deadline, plan[0].type)
        assertEquals(cal(2026, 11, 25, 17, 30).timeInMillis, plan[0].notifyAtMillis)
    }

    // --- date-only tasks ---------------------------------------------------

    @Test
    fun dateOnlyTaskMapsToEightAmDefault() {
        val plan = AgendaAlarmPlanner.plan(
            note("* TODO Pay rent\nSCHEDULED: <2026-11-25 Wed>"), now,
        )
        assertEquals(1, plan.size)
        assertEquals(cal(2026, 11, 25, 8, 0).timeInMillis, plan[0].notifyAtMillis)
    }

    @Test
    fun dateOnlyTaskHonorsConfiguredHour() {
        val plan = AgendaAlarmPlanner.plan(
            note("* TODO Pay rent\nSCHEDULED: <2026-11-25 Wed>"), now, dateOnlyHour = 14,
        )
        assertEquals(cal(2026, 11, 25, 14, 0).timeInMillis, plan[0].notifyAtMillis)
    }

    @Test
    fun dateOnlyTodayWhoseHourPassedIsExcluded_notScheduledInPast() {
        // 08:00 default already passed at now=09:30 → not a future alarm.
        val at = cal(2026, 11, 24, 9, 30)
        val plan = AgendaAlarmPlanner.plan(
            note("* TODO Morning pages\nSCHEDULED: <2026-11-24 Tue>"), at,
        )
        assertTrue(plan.isEmpty())
        // ...but it IS a catch-up candidate for the rest of the same day.
        val catchUp = AgendaAlarmPlanner.catchUpCandidates(
            note("* TODO Morning pages\nSCHEDULED: <2026-11-24 Tue>"), at,
        )
        assertEquals(1, catchUp.size)
        assertEquals(cal(2026, 11, 24, 8, 0).timeInMillis, catchUp[0].notifyAtMillis)
    }

    // --- DONE / CLOSED / reschedule ----------------------------------------

    @Test
    fun doneTasksAreExcluded() {
        val plan = AgendaAlarmPlanner.plan(
            note("* DONE Review PR\nSCHEDULED: <2026-11-24 Tue 09:00>"), now,
        )
        assertTrue(plan.isEmpty())
    }

    @Test
    fun closedTasksAreExcluded() {
        val plan = AgendaAlarmPlanner.plan(
            note("* Review PR\nCLOSED: [2026-11-23 Mon 12:00]\nSCHEDULED: <2026-11-24 Tue 09:00>"), now,
        )
        assertTrue(plan.isEmpty())
    }

    @Test
    fun rescheduledTaskMovesToNewTime() {
        val before = note("* TODO Review PR\nSCHEDULED: <2026-11-24 Tue 09:00>")
        val after = note("* TODO Review PR\nSCHEDULED: <2026-11-24 Tue 11:30>")
        val oldPlan = AgendaAlarmPlanner.plan(before, now)
        val newPlan = AgendaAlarmPlanner.plan(after, now)
        assertEquals(cal(2026, 11, 24, 9, 0).timeInMillis, oldPlan[0].notifyAtMillis)
        assertEquals(cal(2026, 11, 24, 11, 30).timeInMillis, newPlan[0].notifyAtMillis)
        // The new plan fully replaces the old one — an alarm registered from
        // the old plan must not survive a refresh.
        assertFalse(newPlan.any { it.notifyAtMillis == oldPlan[0].notifyAtMillis })
    }

    @Test
    fun stillPlannedDropsRescheduledEntry() {
        val old = "* TODO Review PR\nSCHEDULED: <2026-11-24 Tue 09:00>\n"
        val edited = "* TODO Review PR\nSCHEDULED: <2026-11-24 Tue 11:30>\n"
        val at = cal(2026, 11, 24, 9, 0).timeInMillis
        assertTrue(AgendaAlarmPlanner.stillPlanned(old, "Review PR", deadline = false, notifyAtMillis = at))
        assertFalse(AgendaAlarmPlanner.stillPlanned(edited, "Review PR", deadline = false, notifyAtMillis = at))
        val done = "* TODO Review PR\nSCHEDULED: <2026-11-24 Tue 09:00>\n"
        // Marked DONE after registration:
        assertFalse(
            AgendaAlarmPlanner.stillPlanned(
                done.replace("TODO", "DONE"), "Review PR", deadline = false, notifyAtMillis = at,
            )
        )
    }

    @Test
    fun stillPlannedAcceptsRepeaterFiredOccurrence() {
        val text = "* TODO Water plants\nSCHEDULED: <2026-11-20 Fri 09:00 +1d>\n"
        // 2026-11-24 is 4 days after the base — a '+' repeater occurrence.
        val at = cal(2026, 11, 24, 9, 0).timeInMillis
        assertTrue(AgendaAlarmPlanner.stillPlanned(text, "Water plants", deadline = false, notifyAtMillis = at))
    }

    // --- repeaters ---------------------------------------------------------

    @Test
    fun repeaterSchedulesOnlyNextOccurrence() {
        val plan = AgendaAlarmPlanner.plan(
            note("* TODO Water plants\nSCHEDULED: <2026-11-24 Tue 09:00 +1w>"), now,
        )
        assertEquals(1, plan.size)
        assertEquals(cal(2026, 11, 24, 9, 0).timeInMillis, plan[0].notifyAtMillis)
    }

    @Test
    fun repeaterNextOccurrenceAfterFiring() {
        // At fire+1min, the next weekly occurrence is the only future one.
        val justAfterFirst = cal(2026, 11, 24, 9, 1)
        val plan = AgendaAlarmPlanner.plan(
            note("* TODO Water plants\nSCHEDULED: <2026-11-24 Tue 09:00 +1w>"), justAfterFirst,
        )
        assertEquals(1, plan.size)
        assertEquals(cal(2026, 12, 1, 9, 0).timeInMillis, plan[0].notifyAtMillis)
    }

    @Test
    fun dateOnlyRepeaterMapsEachOccurrenceToEightAm() {
        // now on the Friday before: the next weekly occurrence is Tuesday,
        // and its notify time is the 08:00 local mapping, not midnight.
        val plan = AgendaAlarmPlanner.plan(
            note("* TODO Trash day\nSCHEDULED: <2026-11-24 Tue +1w>"), cal(2026, 11, 20, 7, 0),
        )
        assertEquals(1, plan.size)
        assertEquals(cal(2026, 11, 24, 8, 0).timeInMillis, plan[0].notifyAtMillis)
    }

    // --- multiple entries / ordering / cap ---------------------------------

    @Test
    fun planIsSortedAndDeduplicated() {
        // Two same-titled entries in one note at the same time dedupe to one
        // alarm (same (path,title,time) → same notification id anyway).
        val plan = AgendaAlarmPlanner.plan(
            listOf(
                "a.org" to listOf(
                    "* TODO Second\nSCHEDULED: <2026-11-24 Tue 10:00>",
                    "* TODO First\nSCHEDULED: <2026-11-24 Tue 09:30>",
                    "* TODO First\nSCHEDULED: <2026-11-24 Tue 09:30>",
                ).joinToString("\n"),
            ),
            now,
        )
        assertEquals(2, plan.size)
        assertEquals("First", plan[0].title)
        assertEquals("Second", plan[1].title)
    }

    @Test
    fun planIsCappedAtMaxRegistered() {
        val sections = (1..12).map { i -> "* TODO Task $i\nSCHEDULED: <2026-11-24 Tue ${"%02d".format(9 + i % 12)}:${"%02d".format(i)}> " }
        val plan = AgendaAlarmPlanner.plan(listOf("a.org" to sections.joinToString("\n")), now)
        assertEquals(AgendaAlarms.MAX_REGISTERED, plan.size)
        // Earliest kept: sorted by notify time before the cap.
        assertTrue(plan.first().notifyAtMillis <= plan.last().notifyAtMillis)
    }

    // --- catch-up window ---------------------------------------------------

    @Test
    fun catchUpIsSameDayOnly() {
        val text = note("* TODO Missed while off\nSCHEDULED: <2026-11-23 Mon 09:00>")
        // Boot at 2026-11-24 07:00: yesterday's missed task must NOT post.
        assertTrue(AgendaAlarmPlanner.catchUpCandidates(text, cal(2026, 11, 24, 7, 0)).isEmpty())
        // Boot at 2026-11-23 12:00 (same day): it should.
        val sameDay = AgendaAlarmPlanner.catchUpCandidates(text, cal(2026, 11, 23, 12, 0))
        assertEquals(1, sameDay.size)
        assertEquals(cal(2026, 11, 23, 9, 0).timeInMillis, sameDay[0].notifyAtMillis)
    }

    @Test
    fun futureTasksAreNeverCatchUpCandidates() {
        val catchUp = AgendaAlarmPlanner.catchUpCandidates(
            note("* TODO Later today\nSCHEDULED: <2026-11-24 Tue 23:00>"), now,
        )
        assertTrue(catchUp.isEmpty())
    }

    // --- alarms dropped from plan entirely ---------------------------------

    @Test
    fun deletedNoteYieldsEmptyPlan() {
        val plan = AgendaAlarmPlanner.plan(emptyList(), now)
        assertTrue(plan.isEmpty())
    }

    @Test
    fun unparsableNoteIsSkipped() {
        val plan = AgendaAlarmPlanner.plan(listOf("x.org" to "not even close to org [[[[{"), now)
        assertTrue(plan.isEmpty())
    }
}
