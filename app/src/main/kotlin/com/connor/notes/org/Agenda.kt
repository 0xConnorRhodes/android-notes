package com.connor.notes.org

import java.util.Calendar

// ===========================================================================
// SCHEDULED/DEADLINE agenda (used by the notification AgendaNotifier).
// ===========================================================================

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

// ===========================================================================
// TODO agenda — every headline carrying an active (not-done) TODO keyword.
// Mirrors Emacs `org-todo-list` (the "t" agenda dispatcher): only the
// document's "needs action" states (per its #+TODO sequences) appear. This is
// the view surfaced by the Android app's Agenda tab.
// ===========================================================================

/** One headline with an active TODO keyword. Carries its 1-based source
 *  [line] so the reader pane can scroll straight to it. */
data class TodoEntry(
    val title: String,
    val keyword: String,
    val priority: String?,
    val tags: List<String>,
    val sourcePath: String,
    val sourceName: String,
    val line: Int,
    val scheduled: OrgTimestamp?,
    val deadline: OrgTimestamp?,
)

/** Matches a column-0 org headline (`* `+). Indented `*` bullets (list
 *  items) start with whitespace and so never match — exactly the lines the
 *  parser turns into [OrgSection]s. */
private val sourceHeadlineRe = Regex("^(\\*+)\\s+.*$")

/** Map each headline-bearing [OrgSection] to its 1-based source line.
 *
 *  The headline sections returned by [OrgDocument.allSections] are in
 *  document order (depth-first), and so are the `* ` lines of the source —
 *  they align index-for-index, since both contain exactly one entry per
 *  column-0 headline. (The parser checks [sourceHeadlineRe] before list
 *  parsing, so every such line becomes a section; an indented `*` bullet is
 *  never a headline in either view.) Splits with [NativeLineReader] to match
 *  the parser's own line counting. */
fun headlineLineMap(text: String, doc: OrgDocument): Map<OrgSection, Int> {
    val sections = doc.allSections().filter { it.headline != null }
    val lines = NativeLineReader.lines(text).mapIndexedNotNull { i, l ->
        if (sourceHeadlineRe.matches(l)) i + 1 else null
    }
    val out = HashMap<OrgSection, Int>()
    for ((s, ln) in sections.zip(lines)) out[s] = ln
    return out
}

/** Every headline with an active (not-done, not-closed) TODO keyword in this
 *  document — the Emacs `org-todo-list` set. [rawText] is the source used to
 *  compute per-headline line numbers. */
fun OrgDocument.todoEntries(sourcePath: String, rawText: String): List<TodoEntry> {
    val lineFor = headlineLineMap(rawText, this)
    val out = mutableListOf<TodoEntry>()
    for (section in allSections()) {
        val h = section.headline ?: continue
        val kw = h.keyword ?: continue
        if (!todoSettings.isValid(kw)) continue
        if (todoSettings.isDone(kw)) continue
        if (h.planning?.closed != null) continue
        out += TodoEntry(
            title = h.toPlainText().ifBlank { "(no title)" },
            keyword = kw,
            priority = h.priority,
            tags = h.tags,
            sourcePath = sourcePath,
            sourceName = sourcePath.substringAfterLast('/'),
            line = lineFor[section] ?: 1,
            scheduled = h.planning?.scheduled,
            deadline = h.planning?.deadline,
        )
    }
    return out
}
