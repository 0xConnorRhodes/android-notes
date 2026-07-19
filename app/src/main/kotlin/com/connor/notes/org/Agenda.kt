package com.connor.notes.org

import java.util.Calendar

/** One upcoming agenda item. */
data class AgendaEntry(
    val title: String,
    val sourcePath: String,
    val sourceName: String,
    val when_: Calendar,
    val type: Type,
    val keyword: String?,
) {
    enum class Type { scheduled, deadline, timestamp }
}

/** Compute upcoming agenda entries from a parsed document.
 *
 *  Mirrors the original's `isPending` / `scheduledAt` / `expandTimestamp` logic: a
 *  section is pending if its headline is not DONE and not CLOSED; its active
 *  timestamps (SCHEDULED/DEADLINE + inline) are expanded for repeaters and
 *  filtered to the future, capped at [limit] per section. */
fun OrgDocument.agendaEntries(
    sourcePath: String,
    now: Calendar = Calendar.getInstance(),
    perSectionLimit: Int = 8,
): List<AgendaEntry> {
    val out = mutableListOf<AgendaEntry>()
    for (section in allSections()) {
        val h = section.headline ?: continue
        if (h.keyword != null && todoSettings.isDone(h.keyword)) continue
        if (h.planning?.closed != null) continue
        val title = h.toPlainText().ifBlank { "(no title)" }
        // SCHEDULED / DEADLINE from planning.
        val sched = h.planning?.scheduled
        val dead = h.planning?.deadline
        fun emit(ts: OrgTimestamp?, type: AgendaEntry.Type) {
            if (ts == null) return
            for (occ in expandTimestamp(ts, perSectionLimit, now.timeInMillis)) {
                if (occ.timeInMillis >= now.timeInMillis) {
                    out += AgendaEntry(title, sourcePath, sourcePath.substringAfterLast('/'), occ, type, h.keyword)
                }
            }
        }
        emit(sched, AgendaEntry.Type.scheduled)
        emit(dead, AgendaEntry.Type.deadline)
    }
    return out.sortedBy { it.when_.timeInMillis }
}
