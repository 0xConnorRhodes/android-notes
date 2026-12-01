package com.connor.notes.org

/** Pure logic for the editor tag picker (design B1): collect every tag in
 *  a file, find the heading a cursor belongs to, and append tags to that
 *  heading's trailing tag chain with exact colon handling.
 *
 *  Text-level, like [hasTag]: the parser's tag regex rejects `-`, but real
 *  tags use hyphens, so the scan accepts `[A-Za-z0-9_@-]` per tag. */
object HeadingTags {

    private val HeadingRe = Regex("""^(\*+)(\s+)(.*)$""")
    private const val TAG_CHARS = "[A-Za-z0-9_@-]"
    private val TrailingGroupRe = Regex("""\s+:($TAG_CHARS+(?::$TAG_CHARS+)*):\s*$""")
    private val ValidTagRe = Regex("""^$TAG_CHARS+$""")

    /** The heading a cursor belongs to: its line range and current tags. */
    data class Target(
        val lineStart: Int,
        val lineEnd: Int,
        val line: String,
        val tags: List<String>,
    )

    /** Tags of one heading [line] (its trailing `:a:b:` group), in order. */
    fun tagsOfLine(line: String): List<String> {
        if (!HeadingRe.matches(line)) return emptyList()
        val m = TrailingGroupRe.find(line) ?: return emptyList()
        return m.groupValues[1].split(':').filter { it.isNotEmpty() }
    }

    /** Every tag in [content], from every heading's tag chain, in first
     *  appearance order, duplicates removed (case-insensitive, first
     *  spelling kept). */
    fun collectTags(content: String): List<String> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<String>()
        for (line in content.split('\n')) {
            for (tag in tagsOfLine(line)) {
                if (seen.add(tag.lowercase())) out += tag
            }
        }
        return out
    }

    /** The nearest heading at or above [cursor]: the heading whose line
     *  contains the cursor, or the last heading above it when the cursor
     *  is in body text. Null when the cursor is before the first heading. */
    fun targetHeading(content: String, cursor: Int): Target? {
        val c = cursor.coerceIn(0, content.length)
        var lineStart = 0
        var last: Target? = null
        while (true) {
            val nl = content.indexOf('\n', lineStart)
            val lineEnd = if (nl < 0) content.length else nl
            val line = content.substring(lineStart, lineEnd)
            if (HeadingRe.matches(line)) {
                last = Target(lineStart, lineEnd, line, tagsOfLine(line))
            }
            // The line holding the cursor decides: its own heading, or
            // the last heading above it (null before the first heading).
            if (c in lineStart..lineEnd) return last
            if (nl < 0) return last
            lineStart = nl + 1
        }
    }

    /** Normalize text typed in the picker into a tag candidate: trim,
     *  strip surrounding colons, fold whitespace runs to `_`. Null when
     *  the result is not a valid single tag. */
    fun normalizeTag(raw: String): String? {
        val t = raw.trim().trim(':').replace(Regex("""\s+"""), "_")
        return if (t.isNotEmpty() && ValidTagRe.matches(t)) t else null
    }

    /** Separator-insensitive fuzzy match for tags: separators (`_`, `-`,
     *  space) are dropped from both sides, then the query must be a
     *  subsequence of the tag. So `datatypes` and `data` both match
     *  `data_types`, which the link picker's [NoteLink.fuzzyMatches]
     *  does not do (a letter there never matches a separator). */
    fun tagFuzzyMatches(query: String, tag: String): Boolean {
        val q = query.filter { it != '_' && it != '-' && it != ' ' }.lowercase()
        if (q.isEmpty()) return true
        val t = tag.filter { it != '_' && it != '-' && it != ' ' }.lowercase()
        var ti = 0
        for (qc in q) {
            var hit = false
            while (ti < t.length) {
                if (t[ti] == qc) { hit = true; ti++; break }
                ti++
            }
            if (!hit) return false
        }
        return true
    }

    data class Applied(val text: String, val cursor: Int)

    /** Append [toAdd] (in the given order) to the tag chain of the
     *  heading at or above [cursor]. Tags already on the heading, and
     *  repeats inside [toAdd], are skipped (case-insensitive), so no tag
     *  ever appears twice. Colon handling: an untagged heading gains
     *  ` :a:b:`, an existing `:a:` chain becomes `:a:b:` (exactly one
     *  colon between tags, one trailing colon). The cursor stays on the
     *  same character it was on: offsets at or before the heading line's
     *  end do not move, offsets in the body below shift by the number of
     *  characters added to the heading line. Null when there is no
     *  heading at or above the cursor, or nothing new to add. */
    fun applyTags(content: String, cursor: Int, toAdd: List<String>): Applied? {
        val target = targetHeading(content, cursor) ?: return null
        val existing = target.tags.map { it.lowercase() }.toMutableSet()
        val fresh = mutableListOf<String>()
        for (raw in toAdd) {
            val tag = normalizeTag(raw) ?: continue
            if (existing.add(tag.lowercase())) fresh += tag
        }
        if (fresh.isEmpty()) return null
        val line = target.line.trimEnd()
        val joined = fresh.joinToString(":")
        val newLine = if (target.tags.isEmpty()) {
            "$line :$joined:"
        } else {
            // Drop the chain's trailing colon, append, re-add one.
            line.dropLast(1) + ":$joined:"
        }
        val newText = content.substring(0, target.lineStart) + newLine +
            content.substring(target.lineEnd)
        val delta = newLine.length - (target.lineEnd - target.lineStart)
        val c = cursor.coerceIn(0, content.length)
        val newCursor = if (c > target.lineEnd) c + delta else c
        return Applied(newText, newCursor.coerceIn(0, newText.length))
    }
}
