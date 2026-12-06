package com.connor.notes.org

/** Heading folding for the plain-text editor (OrgEditor).
 *
 *  View mode folds by mutating [OrgHeadline.visibility] on the parsed tree.
 *  The editor works on raw text, so its fold state is carried as a set of
 *  [HeadlineId]s (the same identity [carryFoldState] uses), in two grades:
 *
 *  - [EditorFoldState.folded]: the heading's body and whole subtree are
 *    hidden (view mode's [Visibility.folded]).
 *  - [EditorFoldState.bodyFolded]: only the heading's own body lines are
 *    hidden; child headlines still show (view mode's [Visibility.contents]).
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
) {
    fun isFolded(id: HeadlineId): Boolean = id in folded

    /** Chevron tap: fully folded → unfold; body-only folded → unfold;
     *  unfolded → fold the whole subtree. A descendant's own fold state is
     *  never touched by toggling an ancestor. */
    fun toggle(id: HeadlineId): EditorFoldState = when {
        id in folded -> copy(folded = folded - id)
        id in bodyFolded -> copy(bodyFolded = bodyFolded - id)
        else -> copy(folded = folded + id, bodyFolded = bodyFolded - id)
    }

    /** Reveal [id] completely (used when a jump target lands inside it). */
    fun unfold(id: HeadlineId): EditorFoldState =
        copy(folded = folded - id, bodyFolded = bodyFolded - id)

    companion object {
        val NONE = EditorFoldState()
    }
}

/** The fold state the editor should start from, read off a parsed
 *  document's view-mode visibility. [Visibility.hidden] (sparse-filter
 *  artifact) counts as folded so hidden content stays hidden. */
fun OrgDocument.editorFoldState(): EditorFoldState {
    val ids = headlineIds()
    val folded = HashSet<HeadlineId>()
    val bodyFolded = HashSet<HeadlineId>()
    for (s in allSections()) {
        val h = s.headline ?: continue
        val id = ids[s] ?: continue
        when (h.visibility) {
            Visibility.folded, Visibility.hidden -> folded += id
            Visibility.contents -> bodyFolded += id
            else -> Unit
        }
    }
    return EditorFoldState(folded, bodyFolded)
}

/** Write an editor fold state back onto a parsed document's visibility:
 *  folded → [Visibility.folded], body-folded → [Visibility.contents],
 *  everything else → [Visibility.subtree] (the expandAll default). */
fun OrgDocument.applyEditorFoldState(state: EditorFoldState) {
    val ids = headlineIds()
    for (s in allSections()) {
        val h = s.headline ?: continue
        val id = ids[s] ?: continue
        h.visibility = when {
            id in state.folded -> Visibility.folded
            id in state.bodyFolded -> Visibility.contents
            else -> Visibility.subtree
        }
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
        h.visibility = when {
            id in state.folded -> Visibility.folded
            id in state.bodyFolded -> Visibility.contents
            else -> Visibility.subtree
        }
    }
}

private fun OrgSection.subtreeFoldStates(roots: List<OrgSection>): EditorFoldState {
    val ids = headlineIdsOf(roots)
    val folded = HashSet<HeadlineId>()
    val bodyFolded = HashSet<HeadlineId>()
    for ((s, id) in ids) {
        if (roots.size == 1 && s === roots[0]) continue
        val h = s.headline ?: continue
        when (h.visibility) {
            Visibility.folded, Visibility.hidden -> folded += id
            Visibility.contents -> bodyFolded += id
            else -> Unit
        }
    }
    return EditorFoldState(folded, bodyFolded)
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
    return (folded.map { entry("F", it) } + bodyFolded.map { entry("B", it) })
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
        }
    }
    return EditorFoldState(folded, bodyFolded)
}

// ---------------------------------------------------------------------------
// Projection
// ---------------------------------------------------------------------------

/** One heading's place in a projection. [displayLine] is -1 when the
 *  heading itself is hidden by a folded ancestor. [sectionEndLine] is the
 *  last source line of the heading's subtree (inclusive). */
data class FoldHeading(
    val id: HeadlineId,
    val sourceLine: Int,
    val level: Int,
    val displayLine: Int,
    val folded: Boolean,
    val bodyFolded: Boolean,
    val sectionEndLine: Int,
    /** Last source line this heading's fold hides: the section end for a
     *  full fold, the body end for a body-only fold, its own line when
     *  unfolded. */
    val hideEndLine: Int,
    /** The heading has at least one line under it to hide or reveal. */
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

    val hidden = BooleanArray(lineCount)
    val foldPointLine = IntArray(lineCount) { -1 } // heading line hiding this line
    for (i in raw.indices) {
        val r = raw[i]
        val range: IntRange? = when {
            r.id in state.folded -> (r.line + 1)..sectionEnd(i)
            r.id in state.bodyFolded -> (r.line + 1)..bodyEnd(i)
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
    val foldedLines = raw.filter { it.id in state.folded || it.id in state.bodyFolded }
        .map { it.line }.toSet()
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
            bodyFolded = r.id in state.bodyFolded,
            sectionEndLine = sectionEnd(i),
            hideEndLine = when {
                r.id in state.folded -> sectionEnd(i)
                r.id in state.bodyFolded -> bodyEnd(i)
                else -> r.line
            },
            hasContent = sectionEnd(i) > r.line,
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
