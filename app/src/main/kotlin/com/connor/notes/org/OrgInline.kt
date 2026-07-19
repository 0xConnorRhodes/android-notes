package com.connor.notes.org

/**
 * Inline Org parser — resolves emphasis markup, links, timestamps, and
 * latex fragments within a line/paragraph/headline title.
 *
 * Org emphasis rules (from the manual):
 *  - PRE: marker preceded by start, whitespace, or one of  `(-{'`
 *  - POST: marker followed by non-whitespace
 *  - BORDER: closing marker preceded by non-whitespace, followed by
 *    end, whitespace, or one of `-.,:!?;'"`)[]}`
 *
 * Links: `[[target][desc]]`, `[[target]]`, and bare URLs/`file:`/`id:`.
 * Timestamps: `<2024-01-02 Wed …>` active, `[...]` inactive, ranges `--`.
 */
object OrgInline {

    private val markers = charArrayOf('*', '/', '_', '=', '~', '+')
    private val preBorder = setOf(' ', '\t', '(', '-', '{', '\'') // plus BOL
    private val postBorder = setOf(
        ' ', '\t', '.', ',', ':', '!', '?', ';', '"', '\'',
        ')', ']', '}', '-', '\\'
    )

    // Bare link targets.
    private val bareLinkRe = Regex(
        "\\b((?:https?|ftp|file|git|mailto):[^\\s<>\"']+|id:[A-Za-z0-9]+|[a-zA-Z][\\w.-]+://\\S*)"
    )
    private val imageExt = setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "bmp", "avif")

    fun parse(text: String): List<OrgNode> {
        val out = mutableListOf<OrgNode>()
        parseInto(text, 0, text.length, out, stopAtNewline = false)
        coalesce(out)
        return out
    }

    private fun parseInto(
        text: String,
        start: Int,
        end: Int,
        out: MutableList<OrgNode>,
        stopAtNewline: Boolean,
    ) {
        var i = start
        val buf = StringBuilder()

        fun flushText() {
            if (buf.isNotEmpty()) {
                out += OrgText(buf.toString())
                buf.clear()
            }
        }

        while (i < end) {
            val c = text[i]

            // Newline — keep as part of text (paragraphs may contain soft wraps).
            if (c == '\n' && stopAtNewline) break

            // Link [[...]]
            if (c == '[' && i + 1 < end && text[i + 1] == '[') {
                val close = findBalanced(text, i + 2, end, "]]")
                if (close > 0) {
                    flushText()
                    val inner = text.substring(i + 2, close)
                    out += parseLink(inner)
                    i = close + 2
                    continue
                }
            }

            // Angle timestamp <...> or square [....] (inactive)
            if (c == '<') {
                val ts = tryTimestampAt(text, i, end, active = true)
                if (ts != null) {
                    flushText()
                    out += ts.node
                    i = ts.next
                    continue
                }
            }
            if (c == '[') {
                val ts = tryTimestampAt(text, i, end, active = false)
                if (ts != null) {
                    flushText()
                    out += ts.node
                    i = ts.next
                    continue
                }
            }

            // LaTeX $...$ / $$...$$ / \(...\) / \[...\]
            if (c == '$') {
                val latex = tryLatex(text, i, end)
                if (latex != null) {
                    flushText()
                    out += latex.first
                    i = latex.second
                    continue
                }
            }

            // Emphasis marker
            if (c in markers && validPre(text, i) && i + 1 < end && !text[i + 1].isWhitespace()) {
                val close = findEmphasisClose(text, i + 1, end, c)
                if (close > 0) {
                    flushText()
                    val content = mutableListOf<OrgNode>()
                    parseInto(text, i + 1, close, content, stopAtNewline = false)
                    out += OrgMarkup(c, content)
                    i = close + 1
                    continue
                }
            }

            // Bare URL/id link
            if (c == 'h' || c == 'f' || c == 'i' || c == 'g' || c == 'm') {
                val m = bareLinkRe.find(text, i)
                if (m != null && m.range.first == i && m.range.last < end) {
                    flushText()
                    val target = m.value
                    out += OrgLink(target, null, isImage = isImageLink(target))
                    i = m.range.last + 1
                    continue
                }
            }

            buf.append(c)
            i++
        }
        flushText()
    }

    private fun coalesce(nodes: List<OrgNode>) {
        // Merge consecutive OrgText nodes (no-op hook for future normalization).
    }

    // --- Links -----------------------------------------------------------

    private fun parseLink(inner: String): OrgNode {
        // `[[target][desc]]` → inner = "target][desc"
        val sep = inner.indexOf("][")
        val target: String
        val descRaw: String?
        if (sep >= 0) {
            target = inner.substring(0, sep)
            descRaw = inner.substring(sep + 2)
        } else {
            target = inner
            descRaw = null
        }
        val isImg = isImageLink(target)
        val desc = descRaw?.let { parse(it) }
        return OrgLink(target, desc, isImage = isImg)
    }

    fun isImageLink(target: String): Boolean {
        val clean = target.substringBefore('?').substringBefore('#')
        val ext = clean.substringAfterLast('.', "").lowercase()
        if (ext in imageExt) return true
        // data: image
        return clean.startsWith("data:image", ignoreCase = true)
    }

    // --- Timestamps ------------------------------------------------------

    data class ParsedTs(val node: OrgTimestamp, val next: Int)

    private val tsInnerRe = Regex(
        "(\\d{4})-(\\d{2})-(\\d{2})(?:\\s+([A-Za-z]{3}))?" +
            "(?:\\s+(\\d{1,2}):(\\d{2}))?" +
            "(?:>--<(\\d{1,2}):(\\d{2}))?" +
            "(\\s+[.+]?\\+?\\d+[hdwmy])?" +
            "(\\s+-\\d+[hdwmy])?"
    )

    /** Public: parse a single timestamp whose brackets are already known. */
    fun parseTimestamp(bracketed: String): OrgTimestamp? {
        val active = bracketed.startsWith('<')
        val close = if (active) '>' else ']'
        val end = bracketed.indexOf(close)
        if (end < 0) return null
        val inner = bracketed.substring(1, end)
        val m = tsInnerRe.matchEntire(inner.trim()) ?: return null
        return buildTs(active, m, inner)
    }

    private fun tryTimestampAt(text: String, i: Int, end: Int, active: Boolean): ParsedTs? {
        val close = if (active) '>' else ']'
        val closeIdx = text.indexOf(close, i + 1)
        if (closeIdx < 0 || closeIdx > end) return null
        val inner = text.substring(i + 1, closeIdx)
        val m = tsInnerRe.matchEntire(inner.trim()) ?: return null
        // Timestamps must begin with a digit right after the bracket.
        if (inner.isNotEmpty() && !inner.first().isDigit()) return null
        return ParsedTs(buildTs(active, m, inner), closeIdx + 1)
    }

    private fun buildTs(active: Boolean, m: MatchResult, raw: String): OrgTimestamp {
        val year = m.groupValues[1].toInt()
        val month = m.groupValues[2].toInt()
        val day = m.groupValues[3].toInt()
        val dayName = m.groupValues[4].takeIf { it.isNotBlank() }
        val hour = m.groupValues[5].takeIf { it.isNotBlank() }?.toIntOrNull()
        val minute = m.groupValues[6].takeIf { it.isNotBlank() }?.toIntOrNull()
        val repeater = m.groupValues[9].trim().takeIf { it.isNotBlank() }
        val warning = m.groupValues[10].trim().takeIf { it.isNotBlank() }
        val fullRaw = (if (active) "<" else "[") + raw + (if (active) ">" else "]")
        return OrgTimestamp(
            isActive = active, year = year, month = month, day = day,
            dayName = dayName, hour = hour, minute = minute,
            repeater = repeater, warning = warning, raw = fullRaw,
        )
    }

    // --- LaTeX -----------------------------------------------------------

    private fun tryLatex(text: String, i: Int, end: Int): Pair<OrgLatex, Int>? {
        if (i + 1 < end && text[i + 1] == '$') {
            val close = text.indexOf("$$", i + 2)
            if (close in (i + 2) until end) {
                return OrgLatex(text.substring(i, close + 2), display = true) to (close + 2)
            }
        }
        val close = text.indexOf('$', i + 1)
        if (close in (i + 1) until end && text[close - 1] != '\\') {
            return OrgLatex(text.substring(i, close + 1), display = false) to (close + 1)
        }
        return null
    }

    // --- Emphasis helpers ------------------------------------------------

    private fun validPre(text: String, i: Int): Boolean {
        if (i == 0) return true
        val p = text[i - 1]
        return p.isWhitespace() || p in preBorder
    }

    private fun findEmphasisClose(text: String, from: Int, end: Int, marker: Char): Int {
        var i = from
        while (i < end) {
            if (text[i] == marker) {
                val prev = text[i - 1]
                // Border rule: preceded by non-whitespace.
                if (prev.isWhitespace()) { i++; continue }
                // Followed by valid post border or end.
                val next = text.getOrNull(i + 1)
                val okPost = next == null || next.isWhitespace() || next in postBorder
                if (okPost) return i
            }
            i++
        }
        return -1
    }

    private fun findBalanced(text: String, from: Int, end: Int, closeTok: String): Int {
        // For `]]` we just find the next occurrence.
        val idx = text.indexOf(closeTok, from)
        return if (idx in from until end) idx else -1
    }
}
