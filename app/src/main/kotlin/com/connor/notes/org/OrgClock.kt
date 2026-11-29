package com.connor.notes.org

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Org clock (Emacs org-clock) format, scan and AST edits.
 *
 *  Pure JVM. The org files are the source of truth: an open CLOCK line in a
 *  heading's LOGBOOK drawer is a running clock, wherever it was started.
 *  Emacs writes, and we write:
 *    CLOCK: [2026-11-28 Sat 09:30]
 *  and on clock out:
 *    CLOCK: [2026-11-28 Sat 09:30]--[2026-11-28 Sat 10:35] =>  1:05
 *  Duration is H:MM, hours unpadded, minutes two digits, preceded by two
 *  spaces after => (org-clock's format for durations under 10 hours is
 *  a leading space to align; we always emit two spaces, matching Emacs
 *  output for the common <10h case and parsing any spacing). */
object OrgClock {
    private val tsRe = Regex("""(\d{4})-(\d{2})-(\d{2})(?:\s+\S+)?(?:\s+(\d{1,2}):(\d{2}))?""")
    val CLOCK_LINE_RE = Regex("""^\s*CLOCK:\s*\[([^\]]+)\](?:--\[([^\]]+)\](?:\s*=>\s*(\d+):(\d{2}))?)?\s*$""")

    data class Entry(val start: LocalDateTime, val end: LocalDateTime?, val line: String) {
        val isOpen: Boolean get() = end == null
        fun durationMinutes(now: LocalDateTime = LocalDateTime.now()): Long =
            Duration.between(start, end ?: now).toMinutes().coerceAtLeast(0)
    }

    fun parseTimestampInside(s: String): LocalDateTime? {
        val m = tsRe.find(s) ?: return null
        return runCatching {
            LocalDateTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(), m.groupValues[4].toIntOrNull() ?: 0, m.groupValues[5].toIntOrNull() ?: 0)
        }.getOrNull()
    }

    fun parseClockLine(line: String): Entry? {
        val m = CLOCK_LINE_RE.matchEntire(line.trimEnd()) ?: return null
        val start = parseTimestampInside(m.groupValues[1]) ?: return null
        val end = if (m.groupValues[2].isBlank()) null else parseTimestampInside(m.groupValues[2])
        if (m.groupValues[2].isNotBlank() && end == null) return null
        return Entry(start, end, line.trim())
    }

    fun formatTimestamp(dt: LocalDateTime): String {
        val day = dt.format(DateTimeFormatter.ofPattern("EEE", Locale.US))
        return "%04d-%02d-%02d %s %02d:%02d".format(dt.year, dt.monthValue, dt.dayOfMonth, day, dt.hour, dt.minute)
    }

    fun formatDuration(totalMinutes: Long): String {
        val m = totalMinutes.coerceAtLeast(0)
        return "%d:%02d".format(m / 60, m % 60)
    }

    /** Mode-line style elapsed: [H:MM] */
    fun formatElapsed(totalMinutes: Long): String = "[" + formatDuration(totalMinutes) + "]"

    fun openLine(now: LocalDateTime): String = "CLOCK: [" + formatTimestamp(now) + "]"

    fun closedLine(entry: Entry, end: LocalDateTime): String {
        val mins = Duration.between(entry.start, end).toMinutes().coerceAtLeast(0)
        return "CLOCK: [" + formatTimestamp(entry.start) + "]--[" + formatTimestamp(end) + "] =>  " + formatDuration(mins)
    }

    // --- Text scan (global single clock) -----------------------------------

    data class Active(
        val path: String,
        val title: String,
        val start: LocalDateTime,
        val line: String,
        /** 1-based headline line in [path], 0 if unknown. */
        val headlineLine: Int = 0,
    ) {
        fun elapsedMinutes(now: LocalDateTime = LocalDateTime.now()): Long =
            Duration.between(start, now).toMinutes().coerceAtLeast(0)
    }

    private val headlineRe = Regex("""^(\*+)\s+(.*)$""")

    /** Plain headline title from a raw headline line: strip TODO keyword
     *  candidates and trailing tags. Good enough for display; identity
     *  matching in the app uses HeadlineRef on the parsed doc. */
    fun plainTitle(rawRest: String, todoKeywords: Set<String> = DEFAULT_TODO): String {
        var s = rawRest.trim()
        s = s.replace(Regex("""\s+:[A-Za-z0-9_@:]+:\s*$"""), "")
        val first = s.split(Regex("\\s+"), limit = 2)
        if (first.size == 2 && first[0] in todoKeywords) s = first[1]
        s = s.replace(Regex("""^\[#[A-Z0-9@!]\]\s*"""), "")
        return s.trim().ifBlank { "(no title)" }
    }
    private val DEFAULT_TODO = setOf("TODO", "DONE", "NEXT", "WAITING", "HOLD", "CANCELLED", "CANCELED")

    /** Find the (first) open CLOCK line in one note's text. */
    fun findActive(text: String, path: String): Active? {
        var title = "(no title)"; var headlineLine = 0; var inLogbook = false
        val lines = text.lines()
        for ((i, line) in lines.withIndex()) {
            val hm = headlineRe.matchEntire(line)
            if (hm != null) { title = plainTitle(hm.groupValues[2]); headlineLine = i + 1; inLogbook = false; continue }
            if (Regex("""^\s*:LOGBOOK:\s*$""", RegexOption.IGNORE_CASE).matches(line)) { inLogbook = true; continue }
            if (Regex("""^\s*:END:\s*$""", RegexOption.IGNORE_CASE).matches(line)) { inLogbook = false; continue }
            // Emacs also allows a CLOCK line directly under a heading with no drawer yet in some configs; accept any open CLOCK line.
            val e = parseClockLine(line) ?: continue
            if (e.isOpen) return Active(path, title, e.start, line.trim(), headlineLine)
        }
        return null
    }

    /** Scan many notes (path to text) for the single running clock. */
    fun findActiveIn(notes: Iterable<Pair<String, String>>): Active? {
        for ((path, text) in notes) findActive(text, path)?.let { return it }
        return null
    }

    // --- AST edits (headline logbook) ---------------------------------------

    fun entriesOf(section: OrgSection): List<Entry> =
        section.headline?.logbook.orEmpty().mapNotNull { parseClockLine(it) }

    fun sectionTodayTotalMinutes(section: OrgSection, today: LocalDate = LocalDate.now(), now: LocalDateTime = LocalDateTime.now()): Long =
        entriesOf(section).filter { it.start.toLocalDate() == today }.sumOf { it.durationMinutes(now) }

    /** Clock in on [section]: new headline with an open line at the top of
     *  its LOGBOOK (created if absent). Null if already clocked there. */
    fun clockInHeadline(h: OrgHeadline, now: LocalDateTime): OrgHeadline? {
        val lines = h.logbook.orEmpty()
        if (lines.any { parseClockLine(it)?.isOpen == true }) return null
        return h.copy(logbook = listOf(openLine(now)) + lines)
    }

    /** Clock out of [section]: close its open line. Null if none open. */
    fun clockOutHeadline(h: OrgHeadline, now: LocalDateTime): OrgHeadline? {
        val lines = h.logbook ?: return null
        var done = false
        val out = lines.map { line ->
            if (!done) { val e = parseClockLine(line); if (e != null && e.isOpen) { done = true; closedLine(e, now) } else line } else line
        }
        return if (done) h.copy(logbook = out) else null
    }

    fun headlineHasOpenClock(h: OrgHeadline?): Boolean =
        h?.logbook.orEmpty().any { parseClockLine(it)?.isOpen == true }
}
