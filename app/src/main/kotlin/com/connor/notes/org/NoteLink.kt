package com.connor.notes.org

import com.connor.notes.sync.NoteRenameMove

/** Pure logic for the editor link picker (Option A): fuzzy matching,
 *  heading extraction, and org file-link construction.
 *
 *  Relative targets reuse [NoteRenameMove.linkTarget], the same path
 *  logic rename/move uses when it recomputes org file links from each
 *  linking note, so a picker-inserted link and a rename-rewritten link
 *  spell the same target identically. */
object NoteLink {

    data class Heading(val level: Int, val text: String)

    /** Indices of [query]'s characters inside [text], in order, skipping
     *  allowed (subsequence, case-insensitive). Null when not a match.
     *  An empty query matches with no indices. Separator characters
     *  (space, hyphen, underscore) are interchangeable: a separator in
     *  the query matches any separator in the text, and a separator in
     *  the text matches only a separator in the query. */
    fun fuzzyIndices(query: String, text: String): List<Int>? {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val out = mutableListOf<Int>()
        var ti = 0
        for (qc in q) {
            var found = -1
            while (ti < text.length) {
                if (fuzzyCharMatches(qc, text[ti])) { found = ti; ti++; break }
                ti++
            }
            if (found < 0) return null
            out += found
        }
        return out
    }

    private fun isSeparator(c: Char): Boolean = c == ' ' || c == '-' || c == '_'

    private fun fuzzyCharMatches(qc: Char, tc: Char): Boolean =
        if (isSeparator(qc)) isSeparator(tc) else tc.equals(qc, ignoreCase = true)

    fun fuzzyMatches(query: String, text: String): Boolean =
        fuzzyIndices(query, text) != null

    /** A note matches when the query fuzzily matches its file name or
     *  its full root-relative path. */
    fun noteMatches(query: String, path: String): Boolean {
        if (query.isBlank()) return true
        val name = path.substringAfterLast('/')
        return fuzzyMatches(query, name) || fuzzyMatches(query, path)
    }

    /** Rank for filtered notes: tighter, earlier matches in the file
     *  name first, then matches in the path, then shorter paths. Lower
     *  is better. Non-matches sort last. */
    fun noteRank(query: String, path: String): Int {
        val name = path.substringAfterLast('/')
        val ni = fuzzyIndices(query, name)
        if (ni != null) return span(ni)
        val pi = fuzzyIndices(query, path)
        if (pi != null) return 10000 + span(pi)
        return Int.MAX_VALUE / 2
    }

    private fun span(indices: List<Int>): Int =
        if (indices.isEmpty()) 0 else indices.last() - indices.first() + 1

    /** Headings of a note's [content] in document order, as plain text
     *  (TODO keyword, priority, tags and markup stripped by the parser),
     *  trimmed, blanks dropped. */
    fun headings(content: String): List<Heading> =
        OrgParser.parse(content).headlines.mapNotNull { h ->
            val t = h.toPlainText().trim()
            if (t.isEmpty()) null else Heading(h.level, t)
        }

    /** Make heading text safe inside a `[[...][...]]` link: trim, and
     *  replace brackets, which would break the link delimiters, with
     *  parentheses. */
    fun sanitizeHeading(text: String): String =
        text.trim().replace('[', '(').replace(']', ')')

    /** Display label for a whole-note link: the file name without `.org`. */
    fun noteLabel(targetPath: String): String =
        targetPath.substringAfterLast('/').removeSuffix(".org")

    /** `[[file:<rel>][<label>]]` from the note at [currentPath] (root-
     *  relative; empty string means the notes root / unknown, in which
     *  case the target path is used as-is) to [targetPath]. */
    fun wholeNoteLink(currentPath: String, targetPath: String): String {
        val rel = NoteRenameMove.linkTarget(NoteRenameMove.dirOf(currentPath), targetPath)
        return "[[file:$rel][${noteLabel(targetPath)}]]"
    }

    /** `[[file:<rel>::*<heading>][<heading>]]`, heading sanitized. */
    fun headingLink(currentPath: String, targetPath: String, heading: String): String {
        val rel = NoteRenameMove.linkTarget(NoteRenameMove.dirOf(currentPath), targetPath)
        val h = sanitizeHeading(heading)
        return "[[file:$rel::*$h][$h]]"
    }
}
