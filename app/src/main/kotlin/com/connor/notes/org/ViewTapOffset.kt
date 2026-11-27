package com.connor.notes.org

/** Mapping from a tap in view mode to a character offset in the raw source
 *  text (the editor's buffer), for the double-tap-to-edit gesture.
 *
 *  View mode does NOT render the source as one text: it is a LazyColumn of
 *  rows (headline / paragraph / list / keyword / ...), each row its own
 *  Compose `Text` with its own `TextLayoutResult`. There is no whole-note
 *  layout to map coordinates through. The coordinate half therefore lives
 *  in the UI layer, per row: the row's real `TextLayoutResult` turns the
 *  second tap's position into a caret offset in that row's *rendered* text
 *  (`getOffsetForPosition`, which already clamps a tap past a line's end to
 *  that line's end and a tap below the text to the text's end).
 *
 *  This file is the separable half: rendered offset -> source offset. The
 *  rendered text of a row is not always its source text (a link renders
 *  only its description, a folded headline gains a trailing "...", a list
 *  item's content renders without its bullet), so the two strings are
 *  aligned character by character (LCS) and the rendered caret is carried
 *  across the alignment. Source-only characters before a rendered caret
 *  (the `[[target][` of a link, a list bullet) are skipped: the caret lands
 *  after them, on the rendered character the user actually tapped. */

/** Largest rendered*source size for which the LCS table is built. Larger
 *  rows fall back to a direct (identity) mapping, clamped. */
private const val MAX_ALIGN_CELLS = 1_000_000

/** Caret map for [rendered] aligned against [source]: the result has
 *  `rendered.length + 1` entries and entry `r` is the source caret offset
 *  corresponding to rendered caret offset `r`. */
fun alignRenderedToSource(rendered: String, source: String): IntArray {
    val n = rendered.length
    val m = source.length
    val map = IntArray(n + 1)
    if (n == 0) { map[0] = m; return map }
    if (m == 0) { return map }
    if (n.toLong() * m.toLong() > MAX_ALIGN_CELLS) {
        for (i in 0..n) map[i] = i.coerceAtMost(m)
        map[n] = m
        return map
    }
    // dp[i][j] = LCS length of rendered[i:] and source[j:].
    val dp = Array(n + 1) { IntArray(m + 1) }
    for (i in n - 1 downTo 0) {
        for (j in m - 1 downTo 0) {
            dp[i][j] = if (rendered[i] == source[j]) dp[i + 1][j + 1] + 1
            else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
    }
    var i = 0
    var j = 0
    while (i < n || j < m) {
        when {
            // Source character whose deletion loses no LCS length: skip it
            // without consuming a rendered caret position. This makes the
            // alignment the LATEST optimal one: a rendered character that
            // also occurs inside source-only syntax (the 't' of a link
            // target's "https") aligns to its visible occurrence (the
            // link description), not the hidden one. map[i] is only written
            // when the rendered character at i is consumed (or at the end),
            // so a caret at i lands after any run of skipped source chars.
            j < m && dp[i][j + 1] == dp[i][j] -> j++
            i < n && j < m && rendered[i] == source[j] -> { map[i] = j; i++; j++ }
            j < m && (i == n || dp[i][j + 1] >= dp[i + 1][j]) -> j++
            else -> { map[i] = j; i++ } // rendered-only character
        }
    }
    map[n] = m
    return map
}

/** Source segment (start offset, text with trailing line breaks removed)
 *  for the source lines [startLine, endLine). */
private fun sourceSegment(sourceText: String, startLine: Int, endLine: Int?): Pair<Int, String> {
    if (sourceText.isEmpty() || startLine < 0) return 0 to ""
    val start = charOffsetOfSourceLine(sourceText, startLine)
    val end = if (endLine != null && endLine > startLine) {
        charOffsetOfSourceLine(sourceText, endLine)
    } else sourceText.length
    val raw = sourceText.substring(start, end.coerceIn(start, sourceText.length))
    return start to raw.trimEnd('\n', '\r')
}

/**
 * Source caret offset for a tap whose layout-resolved caret in the row's
 * rendered text is [renderedOffset]. The row occupies source lines
 * [rowStartLine] up to (not including) [rowEndLine] (null = end of text).
 *
 * Cases (all clamped to a valid offset in [sourceText]):
 * - mid-line tap: the corresponding source character position;
 * - tap past a line's end: the layout already resolved it to that line's
 *   rendered end, which maps to the source line's end;
 * - tap below the row's last line: rendered offset = rendered length,
 *   which maps to the end of the row's source segment (for the last row,
 *   the end of the text);
 * - empty note / empty row: 0.
 */
fun sourceOffsetForTap(
    sourceText: String,
    rowStartLine: Int,
    rowEndLine: Int?,
    renderedText: String,
    renderedOffset: Int,
): Int {
    if (sourceText.isEmpty()) return 0
    val (segmentStart, segment) = sourceSegment(sourceText, rowStartLine, rowEndLine)
    if (segment.isEmpty()) return segmentStart.coerceIn(0, sourceText.length)
    val map = alignRenderedToSource(renderedText, segment)
    val r = renderedOffset.coerceIn(0, renderedText.length)
    return (segmentStart + map[r]).coerceIn(0, sourceText.length)
}

/**
 * Source caret offset for a tap in one list item's rendered content.
 * [itemRenderedTexts] are the rendered content strings of every item of
 * the list in order; the tapped item is [itemIndex]. The item's source
 * slice (its line, bullet and checkbox included) is located by finding
 * each item's content in the list's source segment in order, then the
 * rendered caret is aligned against that slice, so the bullet/checkbox
 * prefix is skipped and the caret lands on the tapped content character.
 * Falls back to aligning against the whole list segment when an item's
 * content cannot be located (e.g. a link-only item whose rendered text
 * does not appear verbatim in the source).
 */
fun sourceOffsetForListItemTap(
    sourceText: String,
    listStartLine: Int,
    listEndLine: Int?,
    itemRenderedTexts: List<String>,
    itemIndex: Int,
    renderedText: String,
    renderedOffset: Int,
): Int {
    if (sourceText.isEmpty()) return 0
    val (segmentStart, segment) = sourceSegment(sourceText, listStartLine, listEndLine)
    if (segment.isEmpty() || itemIndex !in itemRenderedTexts.indices) {
        return segmentStart.coerceIn(0, sourceText.length)
    }
    var cursor = 0
    var sliceStart = -1
    var sliceEnd = segment.length
    for (k in 0..itemIndex) {
        val needle = itemRenderedTexts[k]
        if (needle.isEmpty()) return segmentStart.coerceIn(0, sourceText.length)
        val idx = segment.indexOf(needle, cursor)
        if (idx < 0) {
            return sourceOffsetForTap(sourceText, listStartLine, listEndLine, renderedText, renderedOffset)
        }
        if (k == itemIndex) {
            sliceStart = segment.lastIndexOf('\n', idx - 1) + 1
            if (k + 1 < itemRenderedTexts.size && itemRenderedTexts[k + 1].isNotEmpty()) {
                val nextIdx = segment.indexOf(itemRenderedTexts[k + 1], idx + needle.length)
                if (nextIdx >= 0) sliceEnd = segment.lastIndexOf('\n', nextIdx - 1) + 1
            }
        }
        cursor = idx + needle.length
    }
    if (sliceStart < 0) return segmentStart.coerceIn(0, sourceText.length)
    val slice = segment.substring(sliceStart, sliceEnd).trimEnd('\n', '\r')
    val map = alignRenderedToSource(renderedText, slice)
    val r = renderedOffset.coerceIn(0, renderedText.length)
    return (segmentStart + sliceStart + map[r]).coerceIn(0, sourceText.length)
}
