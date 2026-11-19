package com.connor.notes.org

import java.time.LocalDate
import java.time.LocalTime

/** Schedule/deadline overlay: planning-line read/write logic.
 *
 *  Pure JVM (no Android deps) so the write rules are unit-testable. The
 *  write target is the planning line directly under a heading
 *  (`SCHEDULED: <…> DEADLINE: <…> CLOSED: […]`); the rules that matter:
 *
 *  - Setting a kind writes `KIND: <YYYY-MM-DD Ddd[ HH:MM]>` — replacing that
 *    kind's existing timestamp, never touching the rest of the line (a
 *    CLOSED timestamp stays put), inserting the new token in org's canonical
 *    order (SCHEDULED before DEADLINE before everything else).
 *  - A repeater (`+1w`) already on the date survives a date change (the
 *    overlay has no repeat controls); so does a warning (`-5d`) unless the
 *    overlay explicitly picks one (Deadline side only).
 *  - A bare heading (no TODO keyword) gets TODO when a date is set; an
 *    existing keyword is kept.
 *  - Nothing is removed: the overlay only sets and changes dates. */
object PlanningEdit {

    /** Matches one `KIND: <…>` / `KIND: […]` token on a planning line. */
    val PLANNING_LINE_RE = Regex("(SCHEDULED|DEADLINE|CLOSED):\\s*[<\\[]([^>\\]]*)[>\\]]")

    /** One side's pick in the overlay. */
    data class Pick(
        val year: Int,
        val month: Int,
        val day: Int,
        val hour: Int? = null,
        val minute: Int? = null,
        /** Deadline warning days; written as `-Nd`. null → nothing written
         *  (an existing Emacs-set warning is preserved instead). */
        val warningDays: Int? = null,
    )

    private val WEEKDAYS = arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    // --- Read --------------------------------------------------------------

    /** Parse the timestamps of one planning line. Tokens that fail to parse
     *  are skipped (they still survive a rewrite verbatim — rewrite surgery
     *  works on the raw line, not this parse). */
    fun parsePlanningLine(line: String): OrgPlanning {
        var scheduled: OrgTimestamp? = null
        var deadline: OrgTimestamp? = null
        var closed: OrgTimestamp? = null
        for (m in PLANNING_LINE_RE.findAll(line)) {
            // groupValues[0] is "KIND: <…>"; parseTimestamp wants the bracketed form.
            val ts = OrgInline.parseTimestamp(m.value.substringAfter(':').trim()) ?: continue
            when (m.groupValues[1]) {
                "SCHEDULED" -> if (scheduled == null) scheduled = ts
                "DEADLINE" -> if (deadline == null) deadline = ts
                "CLOSED" -> if (closed == null) closed = ts
            }
        }
        return OrgPlanning(scheduled, deadline, closed)
    }

    /** `-Nd` warning days of [ts], or null (incl. non-day forms like `-2w`,
     *  which are preserved verbatim on rewrite instead of round-tripped). */
    fun warningDaysOf(ts: OrgTimestamp?): Int? =
        ts?.warning?.let { w -> Regex("^-(\\d+)d$").matchEntire(w)?.groupValues?.get(1)?.toIntOrNull() }

    /** Warning start = the deadline date minus [days] (org shows the task
     *  as due-warning from that day). */
    fun warningStart(pick: Pick, days: Int): LocalDate =
        LocalDate.of(pick.year, pick.month, pick.day).minusDays(days.toLong())

    // --- Time field --------------------------------------------------------

    /** The typed digits of the overlay's time field rendered with the
     *  auto-colon: "" → "", "09" → "09", "093" → "09:3", "0930" → "09:30".
     *  A colon typed by the user is dropped by the field's digit filter, so
     *  the HH:MM and bare-digit forms converge on the same value. */
    fun formatTimeField(digits: String): String = when (digits.length) {
        0 -> ""
        1, 2 -> digits
        3 -> digits.take(2) + ":" + digits.last()
        else -> digits.take(2) + ":" + digits.takeLast(2)
    }

    /** The time field's contents as a 24-hour time. Both entry forms parse:
     *  the bare-digit "0930" / "1645" and the colon form "09:30" (colons are
     *  dropped by the digit filter, so they reduce to the bare form). Fewer
     *  than 4 digits is a work-in-progress entry → null; an out-of-range
     *  4-digit entry (e.g. 9999) is not a time → null (the field keeps
     *  showing what was typed; the write simply carries no time). */
    fun parseTimeField(raw: String): LocalTime? {
        val digits = raw.filter { it.isDigit() }
        if (digits.length != 4) return null
        val hour = digits.take(2).toInt()
        val minute = digits.takeLast(2).toInt()
        if (hour > 23 || minute > 59) return null
        return LocalTime.of(hour, minute)
    }

    // --- Calendar day states ----------------------------------------------

    /** Where a calendar day stands relative to today: past days render
     *  dimmed (and stay fully pickable — a past date is a legitimate
     *  schedule/deadline), today is highlighted, future days are normal.
     *  Compared against the actual date, not the displayed month, so a
     *  future month renders all-[future] and a past month all-[past]. */
    enum class DayState { past, today, future }

    /** [date]'s state relative to [today]. */
    fun dayState(date: LocalDate, today: LocalDate): DayState = when {
        date.isBefore(today) -> DayState.past
        date == today -> DayState.today
        else -> DayState.future
    }

    // --- Write -------------------------------------------------------------

    /** `<2026-11-16 Mon 09:00 +1w -5d>` — the picked date, the optional time,
     *  and the repeater/warning carried from [existing]: the overlay has no
     *  repeat controls and no warning control on the Scheduled side, so an
     *  Emacs-set extra rides along; an explicitly picked warning replaces the
     *  carried one. */
    fun formatTimestamp(pick: Pick, existing: OrgTimestamp?): String {
        val dayName = WEEKDAYS[LocalDate.of(pick.year, pick.month, pick.day).dayOfWeek.value - 1]
        val sb = StringBuilder("%04d-%02d-%02d %s".format(pick.year, pick.month, pick.day, dayName))
        if (pick.hour != null && pick.minute != null) sb.append(" %02d:%02d".format(pick.hour, pick.minute))
        existing?.repeater?.let { sb.append(' ').append(it) }
        val warning = pick.warningDays?.let { "-${it}d" } ?: existing?.warning
        warning?.let { sb.append(' ').append(it) }
        return "<$sb>"
    }

    /** Rewritten planning line: [scheduledRaw]/[deadlineRaw] replace their
     *  kind's token (or are inserted — SCHEDULED before an existing DEADLINE,
     *  DEADLINE after an existing SCHEDULED, either at the front otherwise);
     *  everything else on the line (CLOSED, extra text) is left alone.
     *  null raw = that kind is not written, its token untouched. */
    fun rewritePlanningLine(line: String, scheduledRaw: String?, deadlineRaw: String?): String {
        var out = line
        if (scheduledRaw != null) out = replaceOrInsert(out, "SCHEDULED", scheduledRaw)
        if (deadlineRaw != null) out = replaceOrInsert(out, "DEADLINE", deadlineRaw)
        return out
    }

    private fun tokenRe(kind: String) = Regex("$kind:\\s*[<\\[]([^>\\]]*)[>\\]]")

    private fun replaceOrInsert(line: String, kind: String, raw: String): String {
        tokenRe(kind).find(line)?.let { m -> return line.replaceRange(m.range, "$kind: $raw") }
        val token = "$kind: $raw"
        if (line.isBlank()) return token
        return if (kind == "DEADLINE") {
            // Canonical org order: DEADLINE after SCHEDULED, before CLOSED.
            tokenRe("SCHEDULED").find(line)?.let { m ->
                line.substring(0, m.range.last + 1) + "  " + token + line.substring(m.range.last + 1)
            } ?: (token + "  " + line)
        } else {
            token + "  " + line
        }
    }

    // --- Section AST -------------------------------------------------------

    /** The section's planning paragraph: the first body paragraph whose text
     *  contains a planning token (mirrors the parser's leading-only lift). */
    fun planningParagraph(section: OrgSection): OrgParagraph? =
        section.body.firstOrNull {
            it is OrgParagraph && PLANNING_LINE_RE.containsMatchIn((it as OrgParagraph).toPlainText())
        } as? OrgParagraph

    /** Apply the overlay's picks to [section]: the planning paragraph's first
     *  line is rewritten in place (rest of the paragraph kept), a missing
     *  planning line is prepended directly under the heading (merged into
     *  the first paragraph's text so no blank line appears), and a bare
     *  heading (no TODO state) gains TODO. [headline.planning] is refreshed
     *  from the new line so the agenda reflects the change without a re-parse.
     *  Returns null when there is nothing to do (no picks). */
    fun applyToSection(section: OrgSection, scheduled: Pick?, deadline: Pick?): OrgSection? {
        val h = section.headline ?: return null
        if (scheduled == null && deadline == null) return null
        val para = planningParagraph(section)
        var newLine: String
        val newBody: List<OrgNode>
        if (para != null) {
            val plain = para.toPlainText()
            val nl = plain.indexOf('\n')
            val firstLine = if (nl >= 0) plain.substring(0, nl) else plain
            val rest = if (nl >= 0) plain.substring(nl) else "" // keeps the leading \n
            val existing = parsePlanningLine(firstLine)
            newLine = firstLine
            scheduled?.let { newLine = rewritePlanningLine(newLine, formatTimestamp(it, existing.scheduled), null) }
            deadline?.let { newLine = rewritePlanningLine(newLine, null, formatTimestamp(it, existing.deadline)) }
            val newText = newLine + rest
            newBody = section.body.map { if (it === para) OrgParagraph(listOf(OrgText(newText))) else it }
        } else {
            val existing = OrgPlanning()
            val parts = mutableListOf<String>()
            scheduled?.let { parts += "SCHEDULED: " + formatTimestamp(it, existing.scheduled) }
            deadline?.let { parts += "DEADLINE: " + formatTimestamp(it, existing.deadline) }
            newLine = parts.joinToString("  ")
            val head = section.body.firstOrNull()
            newBody = if (head is OrgParagraph) {
                // Prepend into the first paragraph's text: the planning line
                // sits directly under the heading, the paragraph's own first
                // line follows it — no blank line introduced.
                section.body.mapIndexed { i, n ->
                    if (i == 0) OrgParagraph(listOf(OrgText(newLine + "\n")) + head.content) else n
                }
            } else {
                listOf(OrgParagraph(listOf(OrgText(newLine)))) + section.body
            }
        }
        val newHeadline0 = if (h.keyword == null) h.copy(keyword = "TODO") else h
        val newHeadline = newHeadline0.copy(planning = parsePlanningLine(newLine))
        return OrgSection(newHeadline, newBody)
    }

    /** The planning line [applyToSection] would write — the overlay's live
     *  preview (and nothing else: no headline line preview needed). */
    fun previewPlanningLine(section: OrgSection, scheduled: Pick?, deadline: Pick?): String? {
        val next = applyToSection(section, scheduled, deadline) ?: return null
        val para = planningParagraph(next) ?: return null
        val plain = para.toPlainText()
        val nl = plain.indexOf('\n')
        return if (nl >= 0) plain.substring(0, nl) else plain
    }
}
