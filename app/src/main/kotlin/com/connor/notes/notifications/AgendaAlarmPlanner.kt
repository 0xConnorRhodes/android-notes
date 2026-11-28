package com.connor.notes.notifications

import com.connor.notes.org.AgendaEntry
import com.connor.notes.org.OrgNode
import com.connor.notes.org.OrgParser
import com.connor.notes.org.OrgTimestamp
import com.connor.notes.org.allSections
import com.connor.notes.org.expandTimestamp
import com.connor.notes.org.toPlainText
import java.util.Calendar

// ===========================================================================
// Exact-alarm agenda planning — the pure (no-Android) half of the alarm path.
//
// The alarm path delivers agenda reminders via AlarmManager exact alarms
// (AgendaAlarms + AgendaAlarmReceiver). This planner answers the two questions
// the alarm machinery needs, from nothing but parsed note text:
//
//   1. Which reminders should fire next (future notify times)?
//   2. Which reminders already came due but were apparently missed (device
//      was off / alarm chain broken) and are still worth posting?
//
// Notification-time mapping:
//   - Timed entries (timestamp carries an hour) fire AT that time. Never
//     early: there is no lead time in the alarm path.
//   - Date-only entries fire at [dateOnlyHour]:00 local on the scheduled
//     date (org semantics: a bare <2026-11-24 Tue> is "that day", and
//     midnight would routinely land inside Doze/no-notify hours). Default
//     08:00, user-configurable via the agenda_date_only_hour preference.
//
// Pending = headline keyword not DONE and no CLOSED planning line, exactly
// like the original app / Agenda.kt's agendaEntries. Repeaters expand via
// expandTimestamp (the original's expandTimestamp port) so a daily task schedules
// its next occurrence only; after each fire the receiver re-runs the plan.
// ===========================================================================

/** One concrete reminder to deliver: the [AgendaEntry.Type] picks the card
 *  title ("Scheduled:" / "Due:"), [notifyAtMillis] is the exact wall-clock
 *  epoch the alarm targets. */
data class PlannedAlarm(
    val path: String,
    val title: String,
    val type: AgendaEntry.Type,
    val notifyAtMillis: Long,
)

object AgendaAlarmPlanner {
    const val DEFAULT_DATE_ONLY_HOUR = 8

    /** Wall-clock notification time for one expanded occurrence of [ts].
     *  Timed → the occurrence itself; date-only → [dateOnlyHour]:00 local. */
    fun notifyTimeFor(ts: OrgTimestamp, occ: Calendar, dateOnlyHour: Int): Calendar {
        if (ts.hour != null) return occ
        val c = (occ.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, dateOnlyHour.coerceIn(0, 23))
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return c
    }

    /** Next reminders to register exact alarms for, earliest first, capped at
     *  [maxAlarms]. Only strictly-future notify times; anything already due
     *  belongs to [catchUpCandidates]. Repeating entries contribute only their
     *  next occurrence — the fire receiver re-plans after every delivery. One
     *  alarm per (note, entry title, planning type): the notification id is
     *  per-(note,title), so a second future occurrence of the same entry would
     *  only overwrite the same card. */
    fun plan(
        notes: List<Pair<String, String>>,
        now: Calendar,
        dateOnlyHour: Int = DEFAULT_DATE_ONLY_HOUR,
        maxAlarms: Int = AgendaAlarms.MAX_REGISTERED,
    ): List<PlannedAlarm> {
        val out = collect(notes, now, dateOnlyHour)
        return out
            .filter { it.notifyAtMillis > now.timeInMillis }
            .groupBy { Triple(it.path, it.title, it.type) }
            .mapNotNull { (_, same) -> same.minByOrNull { it.notifyAtMillis } }
            .sortedBy { it.notifyAtMillis }
            .take(maxAlarms)
    }

    /** Reminders whose notify time has already passed but fall on the same
     *  local calendar day as [now] — the boot / hourly-sweep catch-up set.
     *  Same-day bound keeps a device that was off for a week from spamming a
     *  week of stale cards on boot. Same [maxAlarms] cap as [plan]. */
    fun catchUpCandidates(
        notes: List<Pair<String, String>>,
        now: Calendar,
        dateOnlyHour: Int = DEFAULT_DATE_ONLY_HOUR,
        maxAlarms: Int = AgendaAlarms.MAX_REGISTERED,
    ): List<PlannedAlarm> =
        collect(notes, now, dateOnlyHour)
            .filter { it.notifyAtMillis <= now.timeInMillis && isSameLocalDay(it.notifyAtMillis, now) }
            .groupBy { Triple(it.path, it.title, it.type) }
            .mapNotNull { (_, same) -> same.minByOrNull { it.notifyAtMillis } }
            .sortedBy { it.notifyAtMillis }
            .take(maxAlarms)

    /** True when the (path, title, type) reminder at [notifyAtMillis] is still
     *  pending in [noteText] — used by the fire receiver to drop alarms for
     *  entries that were edited, rescheduled, marked DONE/CLOSED, or whose
     *  note was deleted between registration and firing. The anchor is a
     *  moment before [notifyAtMillis] so the fired occurrence itself is in the
     *  expansion (at fire time `now` has already passed it). */
    fun stillPlanned(
        noteText: String,
        title: String,
        deadline: Boolean,
        notifyAtMillis: Long,
        dateOnlyHour: Int = DEFAULT_DATE_ONLY_HOUR,
    ): Boolean {
        val doc = runCatching { OrgParser.parse(noteText) }.getOrNull() ?: return false
        val anchor = (Calendar.getInstance().apply { timeInMillis = notifyAtMillis }).apply { add(Calendar.MILLISECOND, -1000) }
        for (section in doc.allSections()) {
            val h = section.headline ?: continue
            if (h.keyword != null && doc.todoSettings.isDone(h.keyword)) continue
            if (h.planning?.closed != null) continue
            val entryTitle = h.toPlainText().ifBlank { "(no title)" }
            if (entryTitle != title) continue
            val ts = (if (deadline) h.planning?.deadline else h.planning?.scheduled) ?: continue
            for (occ in expandTimestamp(ts, 64, anchor.timeInMillis)) {
                if (notifyTimeFor(ts, occ, dateOnlyHour).timeInMillis == notifyAtMillis) return true
            }
        }
        return false
    }

    /** Cheap gate for whole-vault planning: a note can only contribute a
     *  reminder through a SCHEDULED or DEADLINE timestamp, and the parser
     *  lifts one only from a line carrying that literal, case-sensitive
     *  keyword (OrgParser's planning pattern). So a note with neither
     *  substring is skipped without a parse; never the reverse.
     *
     *  On the vault this app ships against, 87% of the bytes have neither.
     *  Parsing every note on boot / app update is what the alarm receiver
     *  was still doing when the system declared the app unresponsive
     *  (2026-11-27: `ANR ... Broadcast of Intent { act=BOOT_COMPLETED ...
     *  AgendaEventReceiver }`, with the Agenda tab's own scans competing
     *  for the CPU). */
    fun hasPlanningLine(text: String): Boolean =
        text.contains("SCHEDULED:") || text.contains("DEADLINE:")

    /** Same local calendar day (year + day-of-year), evaluated in the device's
     *  current timezone. */
    fun isSameLocalDay(millis: Long, now: Calendar): Boolean {
        val at = (now.clone() as Calendar).apply { timeInMillis = millis }
        return at.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
            at.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
    }

    /** All pending entries mapped to their notification times (future AND
     *  past) — the shared iteration for [plan] / [catchUpCandidates]. */
    private fun collect(
        notes: List<Pair<String, String>>,
        now: Calendar,
        dateOnlyHour: Int,
    ): List<PlannedAlarm> {
        val out = mutableListOf<PlannedAlarm>()
        for ((path, text) in notes) {
            if (!hasPlanningLine(text)) continue
            val doc = runCatching { OrgParser.parse(text) }.getOrNull() ?: continue
            for (section in doc.allSections()) {
                val h = section.headline ?: continue
                if (h.keyword != null && doc.todoSettings.isDone(h.keyword)) continue
                if (h.planning?.closed != null) continue
                val title = h.toPlainText().ifBlank { "(no title)" }
                fun emit(ts: OrgTimestamp?, type: AgendaEntry.Type) {
                    if (ts == null) return
                    for (occ in expandTimestamp(ts, 8, now.timeInMillis)) {
                        out += PlannedAlarm(path, title, type, notifyTimeFor(ts, occ, dateOnlyHour).timeInMillis)
                    }
                }
                emit(h.planning?.scheduled, AgendaEntry.Type.scheduled)
                emit(h.planning?.deadline, AgendaEntry.Type.deadline)
            }
        }
        return out
    }
}
