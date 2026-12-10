package com.connor.notes.org

/** Heading folding for the plain-text editor (OrgEditor).
 *
 *  View mode folds by mutating [OrgHeadline.visibility] on the parsed tree.
 *  The editor works on raw text, so its fold state is carried as sets of
 *  [HeadlineId]s (the same identity [carryFoldState] uses), one set per
 *  view-mode visibility grade so a round trip restores each grade
 *  exactly:
 *
 *  - [EditorFoldState.folded]: the heading's body and whole subtree are
 *    hidden (view mode's [Visibility.folded]).
 *  - [EditorFoldState.bodyFolded]: only the heading's own body lines are
 *    hidden; child headlines still show (view mode's [Visibility.contents]).
 *  - [EditorFoldState.children], [EditorFoldState.hidden] and
 *    [EditorFoldState.unchanged]: carried for fidelity (see their docs).
 *
 *  [buildEditorFoldProjection] turns (text, fold state) into the text the
 *  editor displays — visible lines only, with [FOLD_ELLIPSIS] appended to a
 *  folded heading's line — plus the offset mapping between display and
 *  source coordinates. The mapping is what the editor's
 *  `VisualTransformation` plugs into: the text field keeps working in
 *  source coordinates (so autosave, undo, toolbar transforms and the IME
 *  echo guard are untouched), while taps, the caret and selection are
 *  translated so they can never land in a hidden line.
 *
 *  A folded section occupies exactly its heading line in the display: no
 *  hidden-line count, no extra row. */

/** Marker appended to a folded heading's display line. Display-only: it is
 *  never part of the source text. */
const val FOLD_ELLIPSIS = " ···"

data class EditorFoldState(
    val folded: Set<HeadlineId> = emptySet(),
    val bodyFolded: Set<HeadlineId> = emptySet(),
    /** View mode's [Visibility.children] grade, carried for fidelity: the
     *  editor displays it like a body fold (own body hidden, children
     *  shown) but writes the grade itself back, not [Visibility.contents]. */
    val children: Set<HeadlineId> = emptySet(),
    /** View mode's [Visibility.hidden] (sparse-filter artifact), carried
     *  verbatim: the editor shows the heading's text like any other (the
     *  editor is a raw-text surface), and the grade is written back as
     *  hidden, never converted to a fold. */
    val hidden: Set<HeadlineId> = emptySet(),
    /** View mode's [Visibility.unchanged], carried verbatim so an editor
     *  round trip never promotes it to [Visibility.subtree]. */
    val unchanged: Set<HeadlineId> = emptySet(),
) {
    fun isFolded(id: HeadlineId): Boolean = id in folded

    /** Chevron tap: fully folded → unfold; body-only folded → unfold;
     *  children grade → unfold; unfolded → fold the whole subtree. A
     *  descendant's own fold state is never touched by toggling an
     *  ancestor. */
    fun toggle(id: HeadlineId): EditorFoldState = when {
        id in folded -> copy(folded = folded - id)
        id in bodyFolded -> copy(bodyFolded = bodyFolded - id)
        id in children -> copy(children = children - id)
        else -> copy(
            folded = folded + id,
            bodyFolded = bodyFolded - id,
            children = children - id,
            hidden = hidden - id,
            unchanged = unchanged - id,
        )
    }

    /** Reveal [id] completely (used when a jump target lands inside it):
     *  clears every grade that hides text in the editor. The fidelity
     *  grades ([hidden], [unchanged]) hide nothing here and stay. */
    fun unfold(id: HeadlineId): EditorFoldState =
        copy(folded = folded - id, bodyFolded = bodyFolded - id, children = children - id)

    companion object {
        val NONE = EditorFoldState()
    }
}

/** Accumulates the five carried grades out of a visibility map. */
private class GradeSets {
    val folded = HashSet<HeadlineId>()
    val bodyFolded = HashSet<HeadlineId>()
    val children = HashSet<HeadlineId>()
    val hidden = HashSet<HeadlineId>()
    val unchanged = HashSet<HeadlineId>()
    fun add(id: HeadlineId, v: Visibility) {
        when (v) {
            Visibility.folded -> folded += id
            Visibility.contents -> bodyFolded += id
            Visibility.children -> children += id
            Visibility.hidden -> hidden += id
            Visibility.unchanged -> unchanged += id
            Visibility.subtree -> Unit
        }
    }
    fun toState() = EditorFoldState(folded, bodyFolded, children, hidden, unchanged)
}

/** The grade an editor fold state assigns [id]: the inverse of
 *  [GradeSets.add]. Headings the state does not mention are
 *  [Visibility.subtree] (the expandAll default). */
private fun EditorFoldState.gradeOf(id: HeadlineId): Visibility = when {
    id in folded -> Visibility.folded
    id in bodyFolded -> Visibility.contents
    id in children -> Visibility.children
    id in hidden -> Visibility.hidden
    id in unchanged -> Visibility.unchanged
    else -> Visibility.subtree
}

/** The fold state the editor should start from, read off a parsed
 *  document's view-mode visibility. Every visibility grade is carried
 *  (see [EditorFoldState]) so an editor round trip restores it exactly. */
fun OrgDocument.editorFoldState(): EditorFoldState {
    val ids = headlineIds()
    val grades = GradeSets()
    for (s in allSections()) {
        val h = s.headline ?: continue
        val id = ids[s] ?: continue
        grades.add(id, h.visibility)
    }
    return grades.toState()
}

/** Write an editor fold state back onto a parsed document's visibility,
 *  grade for grade (see [EditorFoldState.gradeOf]). */
fun OrgDocument.applyEditorFoldState(state: EditorFoldState) {
    val ids = headlineIds()
    for (s in allSections()) {
        val h = s.headline ?: continue
        val id = ids[s] ?: continue
        h.visibility = state.gradeOf(id)
    }
}

/** [editorFoldState] for one narrowed subtree alone: identities are
 *  computed over the subtree's own headline list, matching what the
 *  section editor sees in its buffer. The root's own state is excluded —
 *  a narrowed root is always shown expanded. */
fun OrgSection.subtreeEditorFoldState(): EditorFoldState {
    val state = subtreeFoldStates(listOf(this))
    return state
}

/** Apply an editor fold state to a narrowed subtree (see
 *  [subtreeEditorFoldState]); the root's own visibility is left alone. */
fun OrgSection.applySubtreeEditorFoldState(state: EditorFoldState) {
    val ids = headlineIdsOf(listOf(this))
    for ((s, id) in ids) {
        if (s === this) continue
        val h = s.headline ?: continue
        h.visibility = state.gradeOf(id)
    }
}

private fun OrgSection.subtreeFoldStates(roots: List<OrgSection>): EditorFoldState {
    val ids = headlineIdsOf(roots)
    val grades = GradeSets()
    for ((s, id) in ids) {
        if (roots.size == 1 && s === roots[0]) continue
        val h = s.headline ?: continue
        grades.add(id, h.visibility)
    }
    return grades.toState()
}

/** [headlineIds] computed over an explicit list of root sections (used for
 *  narrowed subtrees, whose headlines are identified within the subtree). */
fun headlineIdsOf(roots: List<OrgSection>): Map<OrgSection, HeadlineId> {
    val seen = HashMap<HeadlineId, Int>()
    val out = HashMap<OrgSection, HeadlineId>()
    val all = ArrayList<OrgSection>()
    fun collect(s: OrgSection) {
        all += s
        s.childrenSections.forEach { collect(it) }
    }
    roots.forEach { collect(it) }
    for (s in all) {
        val h = s.headline ?: continue
        val probe = HeadlineId(h.level, h.identityTitle(), h.tags, 0)
        out[s] = probe.copy(ordinal = seen[probe] ?: 0)
        seen[probe] = (seen[probe] ?: 0) + 1
    }
    return out
}

// ---------------------------------------------------------------------------
// Encoding for the navigation hand-off (document view ↔ editor route travel
// through SavedStateHandle, which holds strings). Fields are separated by
// U+0001 and tags by U+0002; neither can appear in a headline line.
// ---------------------------------------------------------------------------

private const val FS = "\u0001"
private const val TS = "\u0002"

fun EditorFoldState.encodeFoldState(): String {
    fun entry(kind: String, id: HeadlineId): String =
        listOf(kind, id.level.toString(), id.ordinal.toString(), id.tags.joinToString(TS), id.title)
            .joinToString(FS)
    return (folded.map { entry("F", it) } + bodyFolded.map { entry("B", it) } +
        children.map { entry("C", it) } + hidden.map { entry("H", it) } +
        unchanged.map { entry("U", it) })
        .joinToString("\n")
}

/** Inverse of [encodeFoldState]; null when [s] is null (no state handed
 *  over — the caller falls back to the text's own defaults). Malformed
 *  entries are skipped rather than failing the whole state. */
fun decodeFoldState(s: String?): EditorFoldState? {
    if (s == null) return null
    if (s.isEmpty()) return EditorFoldState.NONE
    val folded = HashSet<HeadlineId>()
    val bodyFolded = HashSet<HeadlineId>()
    val children = HashSet<HeadlineId>()
    val hidden = HashSet<HeadlineId>()
    val unchanged = HashSet<HeadlineId>()
    for (line in s.split("\n")) {
        val parts = line.split(FS)
        if (parts.size != 5) continue
        val level = parts[1].toIntOrNull() ?: continue
        val ordinal = parts[2].toIntOrNull() ?: continue
        val tags = if (parts[3].isEmpty()) emptyList() else parts[3].split(TS)
        val id = HeadlineId(level, parts[4], tags, ordinal)
        when (parts[0]) {
            "F" -> folded += id
            "B" -> bodyFolded += id
            "C" -> children += id
            "H" -> hidden += id
            "U" -> unchanged += id
        }
    }
    return EditorFoldState(folded, bodyFolded, children, hidden, unchanged)
}

// ---------------------------------------------------------------------------
// Projection
// ---------------------------------------------------------------------------

/** One heading's place in a projection. [displayLine] is -1 when the
 *  heading itself is hidden by a folded ancestor. [sectionEndLine] is the
 *  last source line of the heading's subtree (inclusive).
 *
 *  The fold itself hides only through the subtree's last non-blank line:
 *  blank separator lines between the subtree and the next heading stay
 *  visible ([hideEndLine]). A fold that hid them would re-swallow the
 *  line Enter appends after a folded heading (the blank line would
 *  always be the section's last line, so the keystroke would visibly do
 *  nothing), and a blank-only section would show a fold that hides
 *  nothing. */
data class FoldHeading(
    val id: HeadlineId,
    val sourceLine: Int,
    val level: Int,
    val displayLine: Int,
    val folded: Boolean,
    val bodyFolded: Boolean,
    val sectionEndLine: Int,
    /** Last source line this heading's fold hides: the section's last
     *  non-blank line for a full fold, the body's last non-blank line for
     *  a body-only fold, its own line when unfolded (or when the fold has
     *  only blank lines to hide). */
    val hideEndLine: Int,
    /** The heading has at least one non-blank line under it to hide or
     *  reveal. */
    val hasContent: Boolean,
)

class EditorFoldProjection(
    val sourceText: String,
    val displayText: String,
    val headings: List<FoldHeading>,
    private val sourceLineStarts: IntArray,
    private val displayLineStarts: IntArray,
    /** Source line for each display line, in display order. */
    private val displayLineSources: IntArray,
    /** Display line for each source line, -1 when hidden. */
    private val sourceLineDisplay: IntArray,
    /** For a hidden source line, the display offset of its fold point
     *  (the end of the outermost hiding heading's display line, after the
     *  ellipsis). Unused (0) for visible lines. */
    private val hiddenFoldPoint: IntArray,
    private val sourceLines: List<String>,
) {
    val lineCount: Int get() = sourceLines.size

    fun sourceLineStart(line: Int): Int =
        sourceLineStarts[line.coerceIn(0, sourceLineStarts.lastIndex)]

    /** Source offset of the end of [line]'s text (before its newline). */
    fun sourceLineEnd(line: Int): Int =
        sourceLineStart(line) + sourceLines[line.coerceIn(0, sourceLines.lastIndex)].length

    /** 0-based source line containing [offset] (clamped). */
    fun sourceLineOf(offset: Int): Int {
        val o = offset.coerceIn(0, sourceText.length)
        var lo = 0
        var hi = sourceLineStarts.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (sourceLineStarts[mid] <= o) lo = mid else hi = mid - 1
        }
        return lo
    }

    fun isHiddenLine(line: Int): Boolean =
        line in sourceLineDisplay.indices && sourceLineDisplay[line] < 0

    /** The heading whose fold hides [line] (the outermost one), or null
     *  when the line is visible. */
    fun headingHiding(line: Int): FoldHeading? {
        if (!isHiddenLine(line)) return null
        return headings
            .filter { (it.folded || it.bodyFolded) && it.sourceLine < line && line <= it.hideEndLine }
            .minByOrNull { it.sourceLine }
    }

    /** Every heading whose fold hides [line], outermost first. A line
     *  inside a folded child of a folded parent has two hiders; revealing
     *  it means unfolding both. */
    fun hidersOf(line: Int): List<FoldHeading> {
        if (!isHiddenLine(line)) return emptyList()
        return headings
            .filter { (it.folded || it.bodyFolded) && it.sourceLine < line && line <= it.hideEndLine }
            .sortedBy { it.sourceLine }
    }

    /** The source character span [heading]'s fold hides, as a range of
     *  offsets: from the newline at the end of the heading's own line
     *  through the newline at the end of the last hidden line (i.e. up to
     *  the first offset of the next visible line, or the end of the
     *  text). Null when the heading hides nothing. The span deliberately
     *  includes the seam newlines at both ends: deleting either one joins
     *  a visible line to a hidden line, which is exactly the lossy edit
     *  the fold guard exists to intercept. */
    fun hiddenSpan(heading: FoldHeading): IntRange? {
        if (!heading.folded && !heading.bodyFolded) return null
        if (heading.hideEndLine <= heading.sourceLine) return null
        val start = sourceLineEnd(heading.sourceLine)
        val end = if (heading.hideEndLine + 1 < lineCount) {
            sourceLineStart(heading.hideEndLine + 1)
        } else {
            sourceText.length
        }
        return if (start < end) start until end else null
    }

    /** True when the source range [start, end) — or the caret position,
     *  for a collapsed range — touches [span]. A caret exactly at the
     *  span's first offset (the end of the heading's text) or exactly at
     *  the first offset after it (the start of the next visible line) is
     *  a visible position and does not touch; every offset strictly
     *  between them is inside hidden text. A non-empty range touches
     *  when it removes or replaces any character of the span, seam
     *  newlines included. */
    fun spanTouches(span: IntRange, start: Int, end: Int): Boolean =
        if (start == end) {
            start > span.first && start <= span.last
        } else {
            start <= span.last && end > span.first
        }

    /** True when the source range [start, end) (or collapsed caret)
     *  touches any fold's hidden span in this projection. */
    fun rangeTouchesHidden(start: Int, end: Int): Boolean =
        headings.any { h -> hiddenSpan(h)?.let { spanTouches(it, start, end) } == true }

    /** Display offset for a source offset. Offsets inside hidden text
     *  collapse to the fold point of the heading that hides them, so the
     *  caret can never be rendered inside a fold. The end of a folded
     *  heading's own line maps to just after its ellipsis. */
    fun displayOffset(sourceOffset: Int): Int {
        val o = sourceOffset.coerceIn(0, sourceText.length)
        val line = sourceLineOf(o)
        val col = o - sourceLineStarts[line]
        val dispLine = sourceLineDisplay[line]
        if (dispLine < 0) return hiddenFoldPoint[line]
        val lineLen = sourceLines[line].length
        val start = displayLineStarts[dispLine]
        val h = headings.firstOrNull { it.sourceLine == line }
        return if (h != null && (h.folded || h.bodyFolded) && col >= lineLen) {
            start + lineLen + FOLD_ELLIPSIS.length
        } else {
            start + minOf(col, lineLen)
        }
    }

    /** Source offset for a display offset. Offsets inside a folded
     *  heading's ellipsis map to the end of that heading's source line. */
    fun sourceOffset(displayOffset: Int): Int {
        val o = displayOffset.coerceIn(0, displayText.length)
        var lo = 0
        var hi = displayLineStarts.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (displayLineStarts[mid] <= o) lo = mid else hi = mid - 1
        }
        val srcLine = displayLineSources[lo]
        val col = o - displayLineStarts[lo]
        val lineLen = sourceLines[srcLine].length
        return sourceLineStarts[srcLine] + minOf(col, lineLen)
    }
}

/** Build the display projection of [text] under [state]. Parses [text] to
 *  find the headings (the same parse the viewer uses, so identities line
 *  up with [carryFoldState]); the display itself is pure line surgery, so
 *  the source text is never altered. */
fun buildEditorFoldProjection(text: String, state: EditorFoldState): EditorFoldProjection {
    val sourceLines = text.split("\n")
    val lineCount = sourceLines.size
    val sourceLineStarts = IntArray(lineCount)
    var acc = 0
    for (i in 0 until lineCount) {
        sourceLineStarts[i] = acc
        acc += sourceLines[i].length + 1
    }

    val doc = OrgParser.parse(text)
    val lineFor = headlineLineMap(text, doc)
    val ids = doc.headlineIds()
    data class Raw(val id: HeadlineId, val line: Int, val level: Int)
    val raw = doc.allSections().mapNotNull { s ->
        val h = s.headline ?: return@mapNotNull null
        val ln = lineFor[s] ?: return@mapNotNull null
        val id = ids[s] ?: return@mapNotNull null
        Raw(id, ln - 1, h.level)
    }.sortedBy { it.line }

    // Section end: the line before the next heading of level <= this one.
    fun sectionEnd(idx: Int): Int {
        val lvl = raw[idx].level
        for (j in idx + 1 until raw.size) {
            if (raw[j].level <= lvl) return raw[j].line - 1
        }
        return lineCount - 1
    }
    // Body end (contents fold): the line before the first child heading.
    fun bodyEnd(idx: Int): Int {
        for (j in idx + 1 until raw.size) {
            if (raw[j].level > raw[idx].level) return raw[j].line - 1
            return sectionEnd(idx)
        }
        return lineCount - 1
    }

    // A fold hides through the section's last NON-BLANK line; blank
    // separator lines before the next heading stay visible. Without the
    // clamp, the line Enter appends after a folded heading would itself
    // become the section's last line and vanish into the fold again.
    fun clampToContent(end: Int, headingLine: Int): Int {
        var ln = end
        while (ln > headingLine && sourceLines[ln].isBlank()) ln--
        return ln
    }

    val clampedFull = IntArray(raw.size)
    val clampedBody = IntArray(raw.size)
    for (i in raw.indices) {
        clampedFull[i] = clampToContent(sectionEnd(i), raw[i].line)
        clampedBody[i] = clampToContent(bodyEnd(i), raw[i].line)
    }

    // The children grade displays like a body fold (own body hidden,
    // children shown); only its write-back grade differs.
    val bodyFoldIds = state.bodyFolded + state.children
    val hidden = BooleanArray(lineCount)
    val foldPointLine = IntArray(lineCount) { -1 } // heading line hiding this line
    for (i in raw.indices) {
        val r = raw[i]
        val range: IntRange? = when {
            r.id in state.folded -> (r.line + 1)..clampedFull[i]
            r.id in bodyFoldIds -> (r.line + 1)..clampedBody[i]
            else -> null
        }
        if (range != null) {
            for (ln in range) {
                if (ln in 0 until lineCount && !hidden[ln]) {
                    hidden[ln] = true
                    foldPointLine[ln] = r.line
                }
            }
        }
    }

    val displayLineSources = ArrayList<Int>()
    val sourceLineDisplay = IntArray(lineCount) { -1 }
    for (i in 0 until lineCount) {
        if (!hidden[i]) {
            sourceLineDisplay[i] = displayLineSources.size
            displayLineSources += i
        }
    }
    val foldedLines = buildSet {
        raw.forEachIndexed { i, r ->
            if ((r.id in state.folded || r.id in bodyFoldIds) &&
                (clampedFull[i] > r.line || clampedBody[i] > r.line)
            ) {
                add(r.line)
            }
        }
    }
    val sb = StringBuilder()
    val displayLineStarts = IntArray(displayLineSources.size)
    displayLineSources.forEachIndexed { di, src ->
        displayLineStarts[di] = sb.length
        sb.append(sourceLines[src])
        if (src in foldedLines) sb.append(FOLD_ELLIPSIS)
        if (di < displayLineSources.lastIndex) sb.append('\n')
    }
    val displayText = sb.toString()

    val hiddenFoldPoint = IntArray(lineCount)
    for (ln in 0 until lineCount) {
        if (hidden[ln]) {
            val hl = foldPointLine[ln]
            val disp = sourceLineDisplay[hl]
            hiddenFoldPoint[ln] = if (disp >= 0) {
                displayLineStarts[disp] + sourceLines[hl].length + FOLD_ELLIPSIS.length
            } else 0
        }
    }

    val headings = raw.mapIndexed { i, r ->
        FoldHeading(
            id = r.id,
            sourceLine = r.line,
            level = r.level,
            displayLine = sourceLineDisplay[r.line],
            folded = r.id in state.folded,
            bodyFolded = r.id in bodyFoldIds,
            sectionEndLine = sectionEnd(i),
            hideEndLine = when {
                r.id in state.folded -> clampedFull[i]
                r.id in bodyFoldIds -> clampedBody[i]
                else -> r.line
            },
            hasContent = clampedFull[i] > r.line,
        )
    }
    return EditorFoldProjection(
        sourceText = text,
        displayText = displayText,
        headings = headings,
        sourceLineStarts = sourceLineStarts,
        displayLineStarts = displayLineStarts,
        displayLineSources = displayLineSources.toIntArray(),
        sourceLineDisplay = sourceLineDisplay,
        hiddenFoldPoint = hiddenFoldPoint,
        sourceLines = sourceLines,
    )
}

// ---------------------------------------------------------------------------
// Reveal + edit guard
//
// The projection's offset mapping is many-to-one at a fold seam, so an
// edit the field reports in source coordinates can silently span hidden
// text the user never saw: delete-forward at the end of a folded heading
// line, backspace at the start of the first line after a folded section,
// or typing over a selection that crosses a fold all arrive as a source
// range covering some or all of a hidden section, and applying them
// as-is deletes that section invisibly. The helpers below are the
// editor's defence, kept pure so the dangerous paths are unit-testable:
// no edit whose removed range touches a hidden span is ever applied
// as-is; the intersected sections unfold instead and the edit is dropped.
// ---------------------------------------------------------------------------

/** [state] with every heading hiding [line] unfolded. Loops against a
 *  fresh projection because unfolding the outermost hider can expose a
 *  folded child that also hides the line (nested folds). */
fun revealFoldState(
    state: EditorFoldState,
    projection: EditorFoldProjection,
    line: Int,
): EditorFoldState {
    var s = state
    var p = projection
    while (true) {
        val hider = p.headingHiding(line) ?: return s
        s = s.unfold(hider.id)
        p = buildEditorFoldProjection(p.sourceText, s)
    }
}

/** [state] with every heading whose hidden span touches the source
 *  range [start, end) unfolded. Loops like [revealFoldState]: unfolding
 *  an outer fold can expose an inner fold touching the same range. */
fun unfoldForRange(
    state: EditorFoldState,
    projection: EditorFoldProjection,
    start: Int,
    end: Int,
): EditorFoldState {
    var s = state
    var p = projection
    while (true) {
        val hider = p.headings.firstOrNull { h ->
            p.hiddenSpan(h)?.let { p.spanTouches(it, start, end) } == true
        } ?: return s
        s = s.unfold(hider.id)
        p = buildEditorFoldProjection(p.sourceText, s)
    }
}

/** The outcome of [guardFoldEdit] intercepting an edit: apply no text
 *  change, unfold to [unfoldedState], and place the caret at [caret]. */
data class FoldGuardResult(
    val unfoldedState: EditorFoldState,
    val caret: Int,
)

/** Guard one incoming edit (old text → new text) against the folds in
 *  [state]. Returns null when the edit may be applied as-is: pure
 *  insertions never remove text, and an edit whose removed range (the
 *  common prefix/suffix diff of the two texts) touches no hidden span
 *  cannot lose hidden text. Returns a [FoldGuardResult] when the removed
 *  range touches a hidden span: the caller must drop the edit, unfold
 *  the intersected sections, and put the caret at the old selection
 *  start — the boundary the user was editing at — so the same keystroke
 *  can be repeated against now-visible text if it was deliberate.
 *
 *  There is deliberately NO special case for Select All: replacing the
 *  whole document touches every fold, so it is intercepted like any
 *  other cross-fold edit (everything unfolds, the replacement is
 *  dropped, and a second attempt edits fully visible text). */
fun guardFoldEdit(
    oldText: String,
    newText: String,
    oldSelStart: Int,
    state: EditorFoldState,
): FoldGuardResult? {
    if (state.folded.isEmpty() && state.bodyFolded.isEmpty() && state.children.isEmpty()) {
        return null
    }
    var prefix = 0
    val maxPrefix = minOf(oldText.length, newText.length)
    while (prefix < maxPrefix && oldText[prefix] == newText[prefix]) prefix++
    var suffix = 0
    val maxSuffix = minOf(oldText.length, newText.length) - prefix
    while (suffix < maxSuffix &&
        oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]
    ) {
        suffix++
    }
    val removedStart = prefix
    val removedEnd = oldText.length - suffix
    if (removedStart >= removedEnd) return null // pure insertion
    val projection = buildEditorFoldProjection(oldText, state)
    if (!projection.rangeTouchesHidden(removedStart, removedEnd)) return null
    return FoldGuardResult(
        unfoldedState = unfoldForRange(state, projection, removedStart, removedEnd),
        caret = oldSelStart.coerceIn(0, oldText.length),
    )
}
