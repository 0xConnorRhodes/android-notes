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
 *  [line] so the reader pane can scroll straight to it, and [id], which
 *  survives the line moving (see [HeadlineId]). */
data class TodoEntry(
    val title: String,
    val keyword: String,
    val priority: String?,
    val tags: List<String>,
    val sourcePath: String,
    val sourceName: String,
    val line: Int,
    val id: HeadlineId,
    val scheduled: OrgTimestamp?,
    val deadline: OrgTimestamp?,
) {
    /** Where this task was when the list was scanned. */
    val ref: HeadlineRef get() = HeadlineRef(id, line)
}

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
    val ids = headlineIds()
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
            id = ids.getValue(section),
            scheduled = h.planning?.scheduled,
            deadline = h.planning?.deadline,
        )
    }
    return out
}

// ===========================================================================
// Headline identity across edits.
// ===========================================================================

/** The title an empty headline is known by, in entries and ids alike. */
internal fun OrgHeadline.identityTitle(): String = toPlainText().ifBlank { "(no title)" }

/** Identity of one headline in its note, independent of its line: level,
 *  plain title, tags, and the 0-based ordinal among the note's headlines
 *  with the same level, title and tags, in document order, whatever their
 *  keyword (so marking a duplicate DONE never renumbers the rest).
 *
 *  Why not the line: every Agenda edit writes the whole note back through
 *  [OrgSerializer], which normalizes spacing (blank lines between sections,
 *  `#+title:` case, tag spacing), and 9 in 10 notes with tasks are not
 *  already in that form. The first edit to such a note moves every later
 *  headline's line, and the task list holds the pre-edit lines until its
 *  re-scan lands (2026-11-28: a swipe in that window resolved to no headline
 *  and was dropped, or to a different headline and cycled THAT one). */
data class HeadlineId(
    val level: Int,
    val title: String,
    val tags: List<String>,
    val ordinal: Int,
)

/** Where a headline was when the caller last saw it: its [HeadlineId] plus
 *  its 1-based line then (0 when unknown). [OrgDocument.findSection] resolves
 *  it against the note as it is now. */
data class HeadlineRef(val id: HeadlineId, val line: Int)

/** [HeadlineId] of every headline section, in one pass. */
fun OrgDocument.headlineIds(): Map<OrgSection, HeadlineId> {
    val seen = HashMap<HeadlineId, Int>()
    val out = HashMap<OrgSection, HeadlineId>()
    for (s in allSections()) {
        val h = s.headline ?: continue
        val probe = HeadlineId(h.level, h.identityTitle(), h.tags, 0)
        out[s] = probe.copy(ordinal = seen[probe] ?: 0)
        seen[probe] = (seen[probe] ?: 0) + 1
    }
    return out
}

/** The [HeadlineId] of [section] in this document, or null when it has no
 *  headline or is not in this tree. */
fun OrgDocument.headlineId(section: OrgSection): HeadlineId? = headlineIds()[section]

/** The section [ref] points at, in this document as parsed from the CURRENT
 *  text. Candidates are the headlines with the same level, title and tags:
 *  one wins outright. Otherwise the one at the remembered ordinal (an edit
 *  elsewhere renumbers nothing); a duplicate added or removed above shifts
 *  the ordinals, and then the remembered ordinal names a same-worded
 *  neighbor, or, once it is gone, the nearest remembered line decides.
 *  Null only when no headline like it is left in the note. */
fun OrgDocument.findSection(ref: HeadlineRef): OrgSection? {
    val candidates = allSections().filter { s ->
        val h = s.headline ?: return@filter false
        h.level == ref.id.level && h.tags == ref.id.tags && h.identityTitle() == ref.id.title
    }
    if (candidates.size <= 1) return candidates.firstOrNull()
    candidates.getOrNull(ref.id.ordinal)?.let { return it }
    return candidates.minByOrNull { s ->
        val here = if (s.sourceLine >= 0) s.sourceLine + 1 else Int.MAX_VALUE / 2
        kotlin.math.abs(here - ref.line)
    }
}
