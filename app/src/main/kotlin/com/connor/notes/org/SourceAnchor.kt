package com.connor.notes.org

/** 0-based source line containing [charOffset] — the count of `\n` before it. */
fun sourceLineAtChar(text: String, charOffset: Int): Int {
    val end = charOffset.coerceIn(0, text.length)
    var line = 0
    for (i in 0 until end) if (text[i] == '\n') line++
    return line
}

/** Char offset of the first character of 0-based [line]. The end of [text]
 *  when [line] is past the last line. */
fun charOffsetOfSourceLine(text: String, line: Int): Int {
    if (line <= 0) return 0
    var remaining = line
    var i = 0
    while (i < text.length) {
        if (text[i] == '\n') {
            remaining--
            if (remaining == 0) return (i + 1).coerceAtMost(text.length)
        }
        i++
    }
    return text.length
}

/** A flattened-row scroll target. [fraction] is how far through that row
 *  (0 = its first source line, approaching 1 = just before the next row). */
data class SourceScrollTarget(val itemIndex: Int, val fraction: Float)

/**
 * Source line at the top of a viewport.
 *
 * [rowStartLines] is parallel to the visible rows, in source order. A
 * negative entry means "line unknown" and is skipped. [offsetPx]/[sizePx]
 * is how far the first visible row has been scrolled into itself, so a tall
 * paragraph or list (one row, many source lines) still maps to the line
 * actually on screen.
 */
fun sourceLineAtViewport(
    rowStartLines: List<Int>,
    firstVisibleIndex: Int,
    offsetPx: Int,
    sizePx: Int,
): Int {
    if (rowStartLines.isEmpty()) return 0
    val idx = firstVisibleIndex.coerceIn(0, rowStartLines.lastIndex)
    val start = knownStartAtOrBefore(rowStartLines, idx)
    val end = knownStartAfter(rowStartLines, idx) ?: return start
    if (sizePx <= 0 || end <= start) return start
    val frac = (offsetPx.toFloat() / sizePx).coerceIn(0f, 0.99f)
    return start + ((end - start) * frac).toInt()
}

/** Row to put at the top of the viewport so [line] (0-based) is showing. */
fun scrollTargetForLine(rowStartLines: List<Int>, line: Int): SourceScrollTarget {
    if (rowStartLines.isEmpty()) return SourceScrollTarget(0, 0f)
    val clamped = line.coerceAtLeast(0)
    var best = 0
    var bestLine = 0
    var found = false
    for (i in rowStartLines.indices) {
        val s = rowStartLines[i]
        if (s < 0) continue
        if (s <= clamped) {
            best = i
            bestLine = s
            found = true
        } else break
    }
    if (!found) return SourceScrollTarget(0, 0f)
    val end = knownStartAfter(rowStartLines, best)
    val frac = if (end == null || end <= bestLine) 0f
    else ((clamped - bestLine).toFloat() / (end - bestLine)).coerceIn(0f, 0.99f)
    return SourceScrollTarget(best, frac)
}

private fun knownStartAtOrBefore(lines: List<Int>, idx: Int): Int {
    for (i in idx downTo 0) if (lines[i] >= 0) return lines[i]
    return 0
}

private fun knownStartAfter(lines: List<Int>, idx: Int): Int? {
    for (i in idx + 1 until lines.size) if (lines[i] >= 0) return lines[i]
    return null
}
