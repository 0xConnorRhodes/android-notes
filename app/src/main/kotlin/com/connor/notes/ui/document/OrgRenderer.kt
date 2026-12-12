package com.connor.notes.ui.document

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.connor.notes.org.CheckboxState
import com.connor.notes.org.OrgBlock
import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgFootnote
import com.connor.notes.org.OrgHeadline
import com.connor.notes.org.OrgLatex
import com.connor.notes.org.OrgLink
import com.connor.notes.org.OrgListItem
import com.connor.notes.org.OrgList
import com.connor.notes.org.OrgMarkup
import com.connor.notes.org.OrgNode
import com.connor.notes.org.OrgParagraph
import com.connor.notes.org.OrgPropertyDrawer
import com.connor.notes.org.OrgRule
import com.connor.notes.org.OrgSection
import com.connor.notes.org.SourceScrollTarget
import com.connor.notes.org.sourceOffsetForListItemTap
import com.connor.notes.org.sourceOffsetForTap
import com.connor.notes.org.scrollTargetForLine
import com.connor.notes.org.sourceLineAtViewport
import com.connor.notes.org.OrgTable
import com.connor.notes.org.OrgText
import com.connor.notes.org.OrgTimestamp
import com.connor.notes.org.Visibility
import com.connor.notes.org.OrgInline
import com.connor.notes.org.isEmpty
import com.connor.notes.org.toPlainText
import com.connor.notes.ui.FilterData
import com.connor.notes.ui.SearchQuery

/** Render settings applied to the document. */
data class OrgRenderSettings(
    val textScale: Float = 1f,
    val readerMode: Boolean = false,
    val remoteImages: Boolean = true,
    val fontFamily: String = "monospace",
    /** Multiplier applied to every line-height (1.0 = the original's default spacing).
     *  Exposed in Settings as "Line spacing". */
    val lineSpacing: Float = 1.0f,
)

/** Base body font size (sp). the original app uses 18sp (Fira Code); we use 16sp as a
 *  comfortable mobile default. Headlines inherit this size — the upstream Flutter package
 *  renders headlines at the same size as body text, just bold + level-colored. */
private const val BASE_FONT_SP = 16

/** Line-height (sp) for a given [factor], scaled by text scale + line spacing. */
private fun lineHeightSp(settings: OrgRenderSettings, factor: Double) =
    ((BASE_FONT_SP * factor * settings.lineSpacing) * settings.textScale).sp

private fun fontFamilyFor(name: String): FontFamily = when (name) {
    "serif" -> FontFamily.Serif
    "sans" -> FontFamily.SansSerif
    "default" -> FontFamily.Default
    else -> FontFamily.Monospace
}

// ===========================================================================
// Flattening: walk the doc (respecting visibility + filter) into an ordered
// list of [RenderRow]s. Driving a LazyColumn from this gives stable item keys
// (the source node identity) so search-result navigation can scroll-to-item.
// ===========================================================================

sealed class RenderRow {
    abstract val key: Any
    abstract fun searchText(): String
}

private class HeadlineRow(val section: OrgSection, val depth: Int) : RenderRow() {
    override val key get() = section
    override fun searchText() = section.headline?.toPlainText().orEmpty()
}
private class ParagraphRow(val para: OrgParagraph, val depth: Int) : RenderRow() {
    override val key get() = para
    override fun searchText() = para.toPlainText()
}
private class BlockRow(val block: OrgBlock, val depth: Int) : RenderRow() {
    override val key get() = block
    override fun searchText() = block.body
}
private class TableRow(val table: OrgTable, val depth: Int) : RenderRow() {
    override val key get() = table
    override fun searchText() = table.toPlainText()
}
private class ListRow(val list: OrgList, val depth: Int) : RenderRow() {
    override val key get() = list
    override fun searchText() = list.toPlainText()
}
private class RuleRow(val rule: OrgRule) : RenderRow() {
    override val key get() = rule
    override fun searchText() = ""
}
private class FixedWidthRow(val fw: com.connor.notes.org.OrgFixedWidth, val depth: Int) : RenderRow() {
    override val key get() = fw
    override fun searchText() = fw.text
}
private class FootnoteRow(val fn: OrgFootnote, val depth: Int) : RenderRow() {
    override val key get() = fn
    override fun searchText() = fn.toPlainText()
}
private class KeywordRow(val kw: com.connor.notes.org.OrgKeyword, val depth: Int) : RenderRow() {
    override val key get() = kw
    override fun searchText() = "#+${kw.key}: ${kw.value}"
}
private class CommentRow(val comment: com.connor.notes.org.OrgComment, val depth: Int) : RenderRow() {
    override val key get() = comment
    override fun searchText() = comment.text
}
private class PropertiesRow(val drawer: OrgPropertyDrawer, val depth: Int) : RenderRow() {
    override val key get() = drawer
    override fun searchText() = drawer.properties.joinToString(" ") { (k, v) -> "$k $v" }
}
private class LogbookRow(val section: OrgSection, val depth: Int) : RenderRow() {
    override val key get() = section.headline?.logbook.hashCode()
    override fun searchText() = section.headline?.logbook.orEmpty().joinToString(" ")
}

/** Per-heading clock menu state: no clock anywhere, this heading is the
 *  clocked one, or a different heading is clocked. */
enum class ClockMenuState { CanClockIn, ClockOut, Elsewhere }
/** 0-based source line where this row's block begins, or -1 if unknown. */
private fun RenderRow.sourceLine(): Int = when (this) {
    is HeadlineRow -> section.sourceLine
    is ParagraphRow -> para.sourceLine
    is BlockRow -> block.sourceLine
    is TableRow -> table.sourceLine
    is ListRow -> list.sourceLine
    is RuleRow -> rule.sourceLine
    is FixedWidthRow -> fw.sourceLine
    is FootnoteRow -> fn.sourceLine
    is KeywordRow -> kw.sourceLine
    is CommentRow -> comment.sourceLine
    is PropertiesRow -> drawer.sourceLine
    is LogbookRow -> section.sourceLine
}

private fun rowStartLines(rows: List<RenderRow>): List<Int> = rows.map { it.sourceLine() }

/** Source line at the top of the document viewport. See [sourceLineAtViewport]. */
fun documentSourceLineAt(
    doc: OrgDocument,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    firstVisibleItemSizePx: Int,
    filter: FilterData = FilterData(),
): Int = sourceLineAtViewport(
    rowStartLines(flattenDocument(doc, filter)),
    firstVisibleItemIndex,
    firstVisibleItemScrollOffset,
    firstVisibleItemSizePx,
)

/** LazyColumn target that puts [line] (0-based source line) at the top. */
fun documentScrollTarget(
    doc: OrgDocument,
    line: Int,
    filter: FilterData = FilterData(),
): SourceScrollTarget = scrollTargetForLine(rowStartLines(flattenDocument(doc, filter)), line)

/** Same as [documentSourceLineAt] for a narrowed subtree. */
fun subtreeSourceLineAt(
    section: OrgSection,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    firstVisibleItemSizePx: Int,
): Int = sourceLineAtViewport(
    rowStartLines(flattenSubtreeLive(section)),
    firstVisibleItemIndex,
    firstVisibleItemScrollOffset,
    firstVisibleItemSizePx,
)

/** Same as [documentScrollTarget] for a narrowed subtree. */
fun subtreeScrollTarget(section: OrgSection, line: Int): SourceScrollTarget =
    scrollTargetForLine(rowStartLines(flattenSubtreeLive(section)), line)

/** Scroll so [target] sits at the top of this list. A non-zero fraction
 *  waits until the row has been measured (it may be taller than the
 *  viewport — a long list or paragraph is one row) and then offsets into it. */
suspend fun LazyListState.alignToSource(target: SourceScrollTarget) {
    if (target.fraction <= 0.01f) {
        scrollToItem(target.itemIndex)
        return
    }
    scrollToItem(target.itemIndex)
    val size = withTimeoutOrNull(400) {
        snapshotFlow {
            layoutInfo.visibleItemsInfo.firstOrNull { it.index == target.itemIndex }?.size ?: 0
        }.first { it > 0 }
    } ?: return
    scrollToItem(target.itemIndex, (target.fraction * size).toInt())
}

/** Flatten the document into display rows, applying visibility + filter.
 *
 *  Visibility follows the upstream Flutter package's `OrgSectionWidget` semantics:
 *  - folded   → headline only (body + children hidden)
 *  - contents → headline only, but recurse into child sections (so all
 *               descendant headlines show; body text hidden everywhere)
 *  - children → headline + body content + child sections (each per own state)
 *  - subtree  → headline + body + child sections fully expanded
 *  - hidden   → omitted entirely (sparse-tree filter) */
fun flattenDocument(
    doc: OrgDocument,
    filter: FilterData = FilterData(),
): List<RenderRow> {
    val out = mutableListOf<RenderRow>()
    doc.sections.forEach { flattenSection(it, 0, filter, out) }
    return out
}

/** Index (into [flattenDocument]'s output) of the headline row whose source
 *  line (from a [com.connor.notes.org.headlineLineMap]-built map) equals
 *  [targetLine], or -1 if not found. Used by the agenda reader pane to scroll
 *  a [androidx.compose.foundation.lazy.LazyListState] straight to a tapped
 *  headline. */
fun headlineItemIndex(
    doc: OrgDocument,
    lineForSection: Map<OrgSection, Int>,
    targetLine: Int,
): Int {
    val rows = flattenDocument(doc)
    rows.forEachIndexed { i, row ->
        if (row is HeadlineRow && lineForSection[row.section] == targetLine) return i
    }
    return -1
}

/** Flatten a single section as a root, fully expanded (for narrow view). */
fun flattenSubtree(section: OrgSection): List<RenderRow> {
    val out = mutableListOf<RenderRow>()
    flattenSectionExpanded(section, 0, out)
    return out
}

/** Flatten a single section as a root for the narrow view, but unlike
 *  [flattenSubtree] respect each *descendant* section's own visibility so a
 *  headline tap can fold/unfold sub-sections inside a narrowed view (the root
 *  is always shown expanded — we're narrowed to it). Mirrors the original app, where a
 *  narrow is just a normal document page over the subtree. */
fun flattenSubtreeLive(section: OrgSection, filter: FilterData = FilterData()): List<RenderRow> {
    val out = mutableListOf<RenderRow>()
    if (section.headline != null) out += HeadlineRow(section, 0)
    section.headline?.propertyDrawer?.takeIf { it.properties.isNotEmpty() }
        ?.let { out += PropertiesRow(it, 1) }
    section.headline?.logbook?.takeIf { it.isNotEmpty() }?.let { out += LogbookRow(section, 1) }
    section.body.filter { it !is OrgSection }.forEach { flattenNode(it, 1, filter, out) }
    section.childrenSections.forEach { flattenSection(it, 1, filter, out) }
    return out
}

/** A LazyColumn item key that is (a) Bundle-saveable — Compose stores per-item
 *  saveable state (e.g. a block's horizontal scroll) keyed by this, and Bundle
 *  only holds primitives/Parcelable/Serializable, NOT arbitrary AST objects —
 *  and (b) unique + stable across fold/unfold. The node's identity hash is
 *  stable for the life of the parsed doc (appending a hash-code suffix alone
 *  crashed every document open: `IllegalArgumentException: Type of the key …
 *  is not supported`).
 *
 *  Keys must NOT embed the row's list position OR anything structural: a fold
 *  removes rows (shifting indices) and mutates `visibility` in place —
 *  OrgSection's data-class hashCode covers the headline, whose hash covers
 *  `visibility`, so structural hashes re-keyed half the list on every fold
 *  and Compose's lazy reuse misaligned the rendered list (a folded heading's
 *  body row stayed visible under its `...` row while a sibling row vanished;
 *  rows from earlier folds resurfaced as ghosts in no key set). Keys use
 *  System.identityHashCode: stable for the AST node's lifetime, so a fold
 *  changes only WHICH rows exist, never any key value. The fold MARKER is
 *  kept fresh by subscribing rows to the visibility revision (see
 *  [HeadlineComposable]).
 *
 *  [rowKeys] precomputes the whole list so the per-item key lambda is O(1);
 *  the occurrence counter dedupes rows with no node hash (rules, fixed-width
 *  lines) and any accidental identity collision. */
private fun rowKeys(rows: List<RenderRow>): List<String> {
    val seen = HashMap<String, Int>(rows.size)
    return rows.map { row ->
        val base = when (row) {
            is HeadlineRow -> "h-${System.identityHashCode(row.section)}"
            is ParagraphRow -> "p-${System.identityHashCode(row.para)}"
            is BlockRow -> "b-${System.identityHashCode(row.block)}"
            is TableRow -> "t-${System.identityHashCode(row.table)}"
            is ListRow -> "l-${System.identityHashCode(row.list)}"
            is FootnoteRow -> "f-${System.identityHashCode(row.fn)}"
            is KeywordRow -> "k-${System.identityHashCode(row.kw)}"
            is CommentRow -> "c-${System.identityHashCode(row.comment)}"
            is PropertiesRow -> "props-${System.identityHashCode(row.drawer)}"
            is LogbookRow -> "logbook-${System.identityHashCode(row.section)}"
            is FixedWidthRow -> "w"
            is RuleRow -> "r"
        }
        val n = seen[base] ?: 0
        seen[base] = n + 1
        "$base-$n"
    }
}

private fun flattenSection(section: OrgSection, depth: Int, filter: FilterData, out: MutableList<RenderRow>) {
    val h = section.headline
    if (h != null) {
        if (h.visibility == Visibility.hidden) return
        if (!filter.isEmpty && !sectionSurvives(section, filter)) return
        out += HeadlineRow(section, depth)
    }
    val showBody = h == null || h.visibility == Visibility.children ||
        h.visibility == Visibility.subtree || h.visibility == Visibility.unchanged
    val showChildren = h == null || h.visibility != Visibility.folded && h.visibility != Visibility.hidden
    if (showBody) {
        h?.propertyDrawer?.takeIf { it.properties.isNotEmpty() }
            ?.let { out += PropertiesRow(it, depth + 1) }
        h?.logbook?.takeIf { it.isNotEmpty() }?.let { out += LogbookRow(section, depth + 1) }
        section.body.filter { it !is OrgSection }.forEach { flattenNode(it, depth + 1, filter, out) }
    }
    if (showChildren) {
        section.childrenSections.forEach { flattenSection(it, depth + 1, filter, out) }
    }
}

/** Fully-expanded flatten (narrow view): ignore per-section visibility. */
private fun flattenSectionExpanded(section: OrgSection, depth: Int, out: MutableList<RenderRow>) {
    if (section.headline != null) out += HeadlineRow(section, depth)
    section.headline?.propertyDrawer?.takeIf { it.properties.isNotEmpty() }
        ?.let { out += PropertiesRow(it, depth + 1) }
    section.headline?.logbook?.takeIf { it.isNotEmpty() }?.let { out += LogbookRow(section, depth + 1) }
    section.body.filter { it !is OrgSection }.forEach { flattenNodeExpanded(it, depth + 1, out) }
    section.childrenSections.forEach { flattenSectionExpanded(it, depth + 1, out) }
}

private fun flattenNode(node: OrgNode, depth: Int, filter: FilterData, out: MutableList<RenderRow>) {
    when (node) {
        is OrgSection -> flattenSection(node, depth, filter, out)
        is OrgParagraph -> out += ParagraphRow(node, depth)
        is OrgList -> out += ListRow(node, depth)
        is OrgBlock -> out += BlockRow(node, depth)
        is OrgTable -> out += TableRow(node, depth)
        is OrgRule -> out += RuleRow(node)
        is com.connor.notes.org.OrgFixedWidth -> out += FixedWidthRow(node, depth)
        is com.connor.notes.org.OrgKeyword -> out += KeywordRow(node, depth)
        is com.connor.notes.org.OrgComment -> out += CommentRow(node, depth)
        is OrgFootnote -> out += FootnoteRow(node, depth)
        is OrgPropertyDrawer -> if (node.properties.isNotEmpty()) out += PropertiesRow(node, depth)
        else -> {}
    }
}

private fun flattenNodeExpanded(node: OrgNode, depth: Int, out: MutableList<RenderRow>) {
    when (node) {
        is OrgSection -> flattenSectionExpanded(node, depth, out)
        else -> flattenNode(node, depth, FilterData(), out)
    }
}

private fun sectionSurvives(section: OrgSection, filter: FilterData): Boolean {
    if (sectionMatches(section, filter)) return true
    return section.childrenSections.any { sectionSurvives(it, filter) }
}

private fun sectionMatches(section: OrgSection, filter: FilterData): Boolean {
    val h = section.headline ?: return false
    if (filter.keywords.isNotEmpty() && h.keyword != null &&
        filter.keywords.any { it.equals(h.keyword, true) }) return true
    if (filter.tags.isNotEmpty() && h.tags.any { t -> filter.tags.any { it.equals(t, true) } }) return true
    if (filter.priorities.isNotEmpty() && h.priority != null &&
        filter.priorities.any { it.equals(h.priority, true) }) return true
    if (filter.customFilter.isNotBlank()) {
        val text = h.toPlainText() + " " + section.body.joinToString("") { it.toPlainText() }
        if (text.contains(filter.customFilter, ignoreCase = true)) return true
    }
    return false
}

// ===========================================================================
// Interaction callbacks threaded through every row.
// ===========================================================================

private class RowInteractions(
    val onToggleSection: (OrgSection) -> Unit,
    val onLongPressSection: (OrgSection) -> Unit,
    val onLinkTap: (String) -> Unit,
    val onCheckboxToggle: (OrgListItem) -> Unit,
    val onTimestampTap: (OrgTimestamp) -> Unit,
    val onCitationTap: (List<String>) -> Unit,
    val onImageTap: (String) -> Unit,
    val onCycleTodo: (OrgSection) -> Unit,
    /** Swipe-left menu → Schedule/deadline overlay for this heading. */
    val onSchedule: (OrgSection) -> Unit = {},
    /** Swipe-left menu → Refile: open the target picker for this heading. */
    val onRefile: (OrgSection) -> Unit = {},
    val onClock: (OrgSection) -> Unit = {},
    val clockStateFor: (OrgSection) -> ClockMenuState = { ClockMenuState.CanClockIn },
    val highlightedSection: OrgSection? = null,
    /** When false, NEITHER swipe gesture is installed on headlines — no
     *  swipe-right-to-cycle-TODO and no swipe-left action menu — so
     *  horizontal drags fall through to a parent gesture consumer. */
    val enableSwipeTodo: Boolean = true,
)

@Composable
fun OrgDocumentView(
    doc: OrgDocument,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    filter: FilterData,
    onToggleSection: (OrgSection) -> Unit,
    onLongPressSection: (OrgSection) -> Unit,
    onLinkTap: (String) -> Unit,
    onCheckboxToggle: (OrgListItem) -> Unit,
    onTimestampTap: (OrgTimestamp) -> Unit = {},
    onCitationTap: (List<String>) -> Unit = {},
    onImageTap: (String) -> Unit = {},
    onCycleTodo: (OrgSection) -> Unit = {},
    /** Swipe-left on a headline → per-heading action menu (Schedule, Refile). */
    onSchedule: (OrgSection) -> Unit = {},
    /** Swipe left on a headline → per-heading action menu (Refile today). */
    onRefile: (OrgSection) -> Unit = {},
    onClock: (OrgSection) -> Unit = {},
    clockStateFor: (OrgSection) -> ClockMenuState = { ClockMenuState.CanClockIn },
    highlightedSection: OrgSection? = null,
    /** When false, headlines don't install the swipe gestures (right to
     *  cycle TODO, left for the action menu), so horizontal drags pass
     *  through to a parent gesture consumer. */
    enableSwipeTodo: Boolean = true,
    /** Bumped on in-place visibility mutations so this view recomposes even
     *  though [doc] is the same instance (see folding-narrowing-noop learning). */
    revision: Int = 0,
    modifier: Modifier = Modifier,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    /** Raw source text of [doc], used to map a double tap to a source
     *  caret offset. Empty disables the mapping (double tap does nothing). */
    sourceText: String = "",
    /** Double tap on the note body: enter edit mode with the caret at this
     *  source character offset (from the SECOND tap's position), and the
     *  tapped line's top at this screen Y (px, window coordinates; -1
     *  when unknown) so the editor can keep the line exactly where it
     *  was on screen instead of scrolling it to the top. */
    onDoubleTapEdit: ((Int, Int) -> Unit)? = null,
) {
    val rows = remember(doc, filter, revision) { flattenDocument(doc, filter) }
    val keys = remember(rows) { rowKeys(rows) }
    // Snapshot mirror of [revision]: a same-key Lazy item composition survives
    // provider swaps with nothing to observe a fold by, so each item reads this
    // epoch to subscribe itself and re-render (fold marker) on the next bump.
    val foldEpoch = remember { mutableStateOf(0) }
    if (foldEpoch.value != revision) foldEpoch.value = revision
    val colors = orgColors()
    val ix = remember(
        onToggleSection, onLongPressSection, onLinkTap, onCheckboxToggle,
        onTimestampTap, onCitationTap, onImageTap, onCycleTodo, onSchedule, onRefile, enableSwipeTodo,
    ) {
        RowInteractions(onToggleSection, onLongPressSection, onLinkTap, onCheckboxToggle, onTimestampTap, onCitationTap, onImageTap, onCycleTodo, onSchedule, onRefile, onClock = onClock, clockStateFor = clockStateFor, highlightedSection = highlightedSection, enableSwipeTodo = enableSwipeTodo)
    }
    // Screen Y of the LazyColumn's top edge, for double-tap anchors.
    var listWindowTop by remember { mutableStateOf(-1) }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp)
            .onGloballyPositioned { listWindowTop = it.positionInWindow().y.toInt() },
    ) {
        items(rows.size, key = { i -> keys[i] }) { i ->
            val row = rows[i]
            val startLine = row.sourceLine()
            val endLine = (i + 1 until rows.size).firstNotNullOfOrNull { j ->
                rows[j].sourceLine().takeIf { it > startLine }
            }
            // Screen Y of the tapped line's top: the row item's viewport
            // offset + the line's top within the item, shifted by the
            // column's own window position. -1 when the row isn't in the
            // visible item info (cannot happen for a real tap).
            fun anchorFor(withinItemTop: Float): Int {
                val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == i }
                return if (item != null && listWindowTop >= 0) {
                    listWindowTop + item.offset + withinItemTop.toInt()
                } else -1
            }
            val tapHandler: ((String, Int, Float) -> Unit)? =
                if (onDoubleTapEdit != null && sourceText.isNotEmpty() && startLine >= 0) {
                    { rendered, off, withinItemTop ->
                        onDoubleTapEdit(
                            sourceOffsetForTap(sourceText, startLine, endLine, rendered, off),
                            anchorFor(withinItemTop),
                        )
                    }
                } else null
            val listTapHandler: ((List<String>, Int, String, Int, Float) -> Unit)? =
                if (onDoubleTapEdit != null && sourceText.isNotEmpty() && startLine >= 0) {
                    { itemTexts, idx, rendered, off, withinItemTop ->
                        onDoubleTapEdit(
                            sourceOffsetForListItemTap(sourceText, startLine, endLine, itemTexts, idx, rendered, off),
                            anchorFor(withinItemTop),
                        )
                    }
                } else null
            RenderRowView(row, doc, settings, searchQuery, ix, colors, foldEpoch, tapHandler, listTapHandler)
        }
        item {
            // Below the last row: a double tap here lands at the end of the
            // text (an empty note has only this spacer, so it lands at 0).
            // The anchor is the last row's screen top (an empty note: the
            // column top), the closest line top to the tapped area.
            val endTap = if (onDoubleTapEdit != null) {
                Modifier.pointerInput(sourceText) {
                    detectTapGestures(onDoubleTap = {
                        val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()
                        val anchor = if (listWindowTop >= 0) {
                            listWindowTop + (last?.offset ?: 0)
                        } else -1
                        onDoubleTapEdit(sourceText.length, anchor)
                    })
                }
            } else Modifier
            Spacer(Modifier.size(72.dp).then(endTap))
        }
    }
}

/** Render a single section as the document root (narrow view). */
@Composable
fun OrgSubtreeView(
    section: OrgSection,
    doc: OrgDocument,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    onToggleSection: (OrgSection) -> Unit,
    onLongPressSection: (OrgSection) -> Unit,
    onLinkTap: (String) -> Unit,
    onCheckboxToggle: (OrgListItem) -> Unit,
    onTimestampTap: (OrgTimestamp) -> Unit = {},
    onCitationTap: (List<String>) -> Unit = {},
    onImageTap: (String) -> Unit = {},
    onCycleTodo: (OrgSection) -> Unit = {},
    onSchedule: (OrgSection) -> Unit = {},
    onRefile: (OrgSection) -> Unit = {},
    onClock: (OrgSection) -> Unit = {},
    clockStateFor: (OrgSection) -> ClockMenuState = { ClockMenuState.CanClockIn },
    highlightedSection: OrgSection? = null,
    enableSwipeTodo: Boolean = true,
    revision: Int = 0,
    modifier: Modifier = Modifier,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
) {
    val rows = remember(section, revision) { flattenSubtreeLive(section) }
    val keys = remember(rows) { rowKeys(rows) }
    // Snapshot mirror of [revision] — see OrgDocumentView's foldEpoch.
    val foldEpoch = remember { mutableStateOf(0) }
    if (foldEpoch.value != revision) foldEpoch.value = revision
    val colors = orgColors()
    val ix = remember(onToggleSection, onLongPressSection, onLinkTap, onCheckboxToggle, onTimestampTap, onCitationTap, onImageTap, onCycleTodo, onSchedule, onRefile, enableSwipeTodo) {
        RowInteractions(onToggleSection, onLongPressSection, onLinkTap, onCheckboxToggle, onTimestampTap, onCitationTap, onImageTap, onCycleTodo, onSchedule, onRefile, onClock = onClock, clockStateFor = clockStateFor, highlightedSection = highlightedSection, enableSwipeTodo = enableSwipeTodo)
    }
    LazyColumn(state = listState, modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        items(rows.size, key = { i -> keys[i] }) { i ->
            RenderRowView(rows[i], doc, settings, searchQuery, ix, colors, foldEpoch)
        }
        item { Spacer(Modifier.size(72.dp)) }
    }
}

@Composable
private fun RenderRowView(
    row: RenderRow,
    doc: OrgDocument,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    ix: RowInteractions,
    colors: OrgColors,
    /** Snapshot mirror of the document visibility revision — see
     *  [OrgDocumentView.foldEpoch]. Passed through so [HeadlineComposable]
     *  can subscribe to folds directly. */
    foldEpoch: androidx.compose.runtime.State<Int>,
    onDoubleTapText: ((String, Int, Float) -> Unit)? = null,
    onListDoubleTap: ((List<String>, Int, String, Int, Float) -> Unit)? = null,
) {
    val density = LocalDensity.current
    when (row) {
        is HeadlineRow -> HeadlineComposable(row.section, doc, settings, searchQuery, ix, colors, foldEpoch, onDoubleTapText)
        is PropertiesRow -> PropertiesCardComposable(row.drawer, settings, searchQuery, ix, row.depth, colors, onDoubleTapText)
        is LogbookRow -> LogbookComposable(row.section, settings, row.depth)
        is ParagraphRow -> ParagraphComposable(row.para, settings, searchQuery, ix, row.depth, colors, onDoubleTapText)
        is ListRow -> ListComposable(row.list, settings, searchQuery, ix, row.depth, colors, onListDoubleTap)
        is BlockRow -> BlockComposable(row.block, settings, colors)
        is TableRow -> TableComposable(row.table, settings, colors)
        is RuleRow -> HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
        is FixedWidthRow -> SelectableAnnotatedText(
            text = AnnotatedString(": " + row.fw.text),
            style = baseTextStyle(settings).copy(color = colors.codeColor),
            modifier = Modifier.padding(start = (row.depth * 4).dp),
            onDoubleTap = onDoubleTapText?.let { h -> { off: Int, lt: Float -> h(": " + row.fw.text, off, lt) } },
        )
        is KeywordRow -> SelectableAnnotatedText(
            text = AnnotatedString("#+${row.kw.key}: ${row.kw.value}"),
            style = baseTextStyle(settings).copy(color = colors.metaColor),
            modifier = Modifier.padding(start = (row.depth * 4).dp, top = 1.dp, bottom = 1.dp),
            onDoubleTap = onDoubleTapText?.let { h ->
                { off: Int, lt: Float -> h("#+${row.kw.key}: ${row.kw.value}", off, lt + with(density) { 1.dp.toPx() }) }
            },
        )
        is CommentRow -> SelectableAnnotatedText(
            text = AnnotatedString("#${row.comment.text}"),
            style = baseTextStyle(settings).copy(color = colors.metaColor),
            modifier = Modifier.padding(start = (row.depth * 4).dp, top = 1.dp, bottom = 1.dp),
            onDoubleTap = onDoubleTapText?.let { h ->
                { off: Int, lt: Float -> h("#" + row.comment.text, off, lt + with(density) { 1.dp.toPx() }) }
            },
        )
        is FootnoteRow -> SelectableAnnotatedText(
            text = AnnotatedString("[fn:${row.fn.label}] " + row.fn.body.joinToString("") { it.toPlainText() }),
            onDoubleTap = onDoubleTapText?.let { h ->
                { off: Int, lt: Float -> h("[fn:${row.fn.label}] " + row.fn.body.joinToString("") { it.toPlainText() }, off, lt) }
            },
            style = baseTextStyle(settings).copy(
                color = colors.footnoteColor,
                fontSize = ((BASE_FONT_SP - 1) * settings.textScale).sp,
            ),
        )
    }
}

/** The body text style everything inherits from (the upstream Flutter package's NotesRootWidget
 *  `style`). Monospace (the original's default Fira Code), BASE sp. */
@Composable
private fun baseTextStyle(settings: OrgRenderSettings) = androidx.compose.ui.text.TextStyle(
    fontFamily = fontFamilyFor(settings.fontFamily),
    fontSize = (BASE_FONT_SP * settings.textScale).sp,
    lineHeight = lineHeightSp(settings, 1.4),
    color = MaterialTheme.colorScheme.onSurface,
)

// --- Heading swipe (shared) -------------------------------------------------

/** The heading swipe slide: right reveals the Cycle TODO pane and fires
 *  [onCycleTodo] past half its width, left reveals the heading-menu pane
 *  and opens [HeadingActionMenu] anchored to the row. This is THE view-mode
 *  implementation (directions, 130dp panes, half-width fire thresholds,
 *  spring settle); note headings and Agenda task rows both use it, so the
 *  gestures cannot drift apart. [content] receives the modifier that
 *  slides the row and installs the drag detector; it must apply it.
 *  When [enabled] is false, [content] is emitted plain, with no panes,
 *  no drag detector, and no menu, so horizontal drags fall through. */
@Composable
fun HeadingSwipeRow(
    isDone: Boolean,
    onCycleTodo: () -> Unit,
    onSchedule: () -> Unit,
    onRefile: () -> Unit,
    onClock: () -> Unit = {},
    clockLabel: String = "Clock in",
    clockEnabled: Boolean = true,
    enabled: Boolean = true,
    resetKey: Any? = null,
    content: @Composable (Modifier) -> Unit,
) {
    if (!enabled) { content(Modifier); return }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val colors = orgColors()
    val todoWidthPx = with(density) { TODO_SLIDE_WIDTH.dp.toPx() }
    val menuWidthPx = with(density) { MENU_SLIDE_WIDTH.dp.toPx() }
    val todoFirePx = todoWidthPx * 0.5f
    val menuFirePx = menuWidthPx * 0.5f
    val slideX = remember(resetKey) { Animatable(0f) }
    val actionColor = if (isDone) colors.doneColor else colors.todoColor
    val menuColor = MaterialTheme.colorScheme.secondaryContainer
    val onMenuColor = MaterialTheme.colorScheme.onSecondaryContainer
    val surfaceColor = MaterialTheme.colorScheme.surface
    var headingMenuOpen by remember(resetKey) { mutableStateOf(false) }
    var menuTouchX by remember(resetKey) { mutableFloatStateOf(0f) }

    Box(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)),
    ) {
        Box(Modifier.matchParentSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.align(Alignment.CenterStart).width(TODO_SLIDE_WIDTH.dp)
                    .fillMaxHeight().background(actionColor).padding(start = 20.dp),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, tint = Color.White)
                Spacer(Modifier.width(8.dp))
                Text("Cycle TODO", color = Color.White, fontWeight = FontWeight.Bold)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.align(Alignment.CenterEnd).width(MENU_SLIDE_WIDTH.dp)
                    .fillMaxHeight().background(menuColor).padding(end = 20.dp),
            ) {
                Text("Menu", color = onMenuColor, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null, tint = onMenuColor)
            }
        }
        val swipeModifier = Modifier
            .graphicsLayer { translationX = slideX.value }
            .background(surfaceColor)
            .pointerInput(resetKey) {
                var acc = 0f
                var fired = false
                detectHorizontalDragGestures(
                    onDragStart = { acc = 0f; fired = false; scope.launch { slideX.stop() } },
                    onDragEnd = {
                        scope.launch {
                            if (!fired && acc >= todoFirePx) { fired = true; onCycleTodo() }
                            else if (!fired && acc <= -menuFirePx) { fired = true; headingMenuOpen = true }
                            slideX.animateTo(0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow))
                        }
                    },
                    onDragCancel = {
                        scope.launch { slideX.animateTo(0f, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)) }
                    },
                ) { change, dragAmount ->
                    acc = (acc + dragAmount).coerceIn(-menuWidthPx, todoWidthPx)
                    menuTouchX = change.position.x
                    scope.launch { slideX.snapTo(acc) }
                }
            }
        content(swipeModifier)
        if (headingMenuOpen) {
            HeadingActionMenu(
                expanded = true,
                onDismiss = { headingMenuOpen = false },
                onSchedule = { headingMenuOpen = false; onSchedule() },
                onRefile = { headingMenuOpen = false; onRefile() },
                onClock = { headingMenuOpen = false; onClock() },
                clockLabel = clockLabel,
                clockEnabled = clockEnabled,
                offsetX = with(density) { menuTouchX.toDp() },
            )
        }
    }
}

// --- Headline ---------------------------------------------------------

/** Render a headline exactly as the upstream Flutter package's `OrgHeadlineWidget` does:
 *  leading stars (colored by level), the whole line bold and level-colored,
 *  TODO/DONE keyword in red/green, `[#priority]` in the priority color, tags
 *  appended inline, and a trailing `...` ellipsis when the section is folded
 *  (NO arrow icon — that's the "dots, not arrows" the Flutter app shows). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HeadlineComposable(
    section: OrgSection,
    doc: OrgDocument,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    ix: RowInteractions,
    colors: OrgColors,
    /** Snapshot mirror of the document visibility revision. Fold state is
     *  mutated in place on the AST, so a fold changes NO parameter of this
     *  call — under the compose compiler's strong skipping every parameter
     *  compares equal and a reused same-key Lazy row would skip re-rendering
     *  its fold marker entirely. Reading the epoch here subscribes THIS
     *  composable's restart scope to fold bumps, which re-executes the body
     *  (state reads invalidate regardless of parameter equality) and
     *  recomputes the `...` marker from the live visibility. */
    foldEpoch: androidx.compose.runtime.State<Int>,
    onDoubleTapText: ((String, Int, Float) -> Unit)? = null,
) {
    foldEpoch.value // subscribe: fold bumps must re-render the fold marker
    val headline = section.headline ?: return
    val isArchive = headline.tags.any { it.equals("ARCHIVE", ignoreCase = false) }
    val levelColor = if (isArchive) colors.codeColor else colors.levelColor(headline.level)
    val showEllipsis = showEllipsis(section, headline.visibility)

    val annotated = remember(headline, settings, searchQuery, colors, showEllipsis) {
        buildHeadlineString(headline, settings, searchQuery, colors, levelColor, showEllipsis) { kw ->
            doc.todoSettings.isDone(kw)
        }
    }
    val base = androidx.compose.ui.text.TextStyle(
        fontFamily = fontFamilyFor(settings.fontFamily),
        fontSize = (BASE_FONT_SP * settings.textScale).sp,
        color = levelColor,
        fontWeight = FontWeight.Bold,
        lineHeight = lineHeightSp(settings, 1.8),
    )
    // Native Android ripple (expands from the touch point) for both tap and
    // long-press — mirrors the original's Ink feedback on a tappable headline.
    val interactionSource = remember { MutableInteractionSource() }
    // Tap handling is a single detectTapGestures (the same detector the
    // paragraph and list rows use), NOT combinedClickable: since v113 the
    // headline's taps are arbitrated inside HeadingSwipeRow, whose
    // horizontal-drag detector shares this row, and a real finger's second
    // tap (slight horizontal drift, unlike the AVD injector's perfectly
    // still taps) can be claimed by that arbitration before
    // combinedClickable's double-click ever fires, degrading the double
    // tap to two fold toggles. One detector owning tap, long-press and
    // double-tap removes the competition; the drag detector still sees
    // every event and a genuine swipe (past touch slop) still wins, so
    // the heading swipes are unchanged.
    // Double-tap-to-edit: the row's own text layout plus the last
    // pointer-down position (observed, never consumed, in the Initial
    // pass) supply the second tap's coordinates. The observer sits inside
    // the row's 2.dp vertical padding, so its positions are already in
    // text coordinates.
    val currentDoubleTapText = rememberUpdatedState(onDoubleTapText)
    // Whether double-tap edit exists at all: with no double-tap handler
    // the tap detector must fire single taps immediately, not hold them
    // for the double-tap window.
    val doubleTapEnabled = onDoubleTapText != null
    var headlineLayout by remember(section) { mutableStateOf<TextLayoutResult?>(null) }
    var lastDownPos by remember(section) { mutableStateOf(Offset.Zero) }

    val density = LocalDensity.current
    val isDone = headline.keyword?.let { doc.todoSettings.isDone(it) } ?: false

    // The slide itself is HeadingSwipeRow (shared with Agenda task rows):
    // right cycles TODO, left opens the per-heading menu anchored here.
    val clockState = ix.clockStateFor(section)
    HeadingSwipeRow(
        isDone = isDone,
        enabled = ix.enableSwipeTodo,
        onCycleTodo = { ix.onCycleTodo(section) },
        onSchedule = { ix.onSchedule(section) },
        onRefile = { ix.onRefile(section) },
        onClock = { ix.onClock(section) },
        clockLabel = when (clockState) { ClockMenuState.CanClockIn -> "Clock in"; ClockMenuState.ClockOut -> "Clock out"; ClockMenuState.Elsewhere -> "Clocked in elsewhere" },
        clockEnabled = clockState != ClockMenuState.Elsewhere,
        resetKey = section,
    ) { swipeModifier ->
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier
                .fillMaxWidth()
                .indication(interactionSource, LocalIndication.current)
                .pointerInput(section, doubleTapEnabled) {
                    detectTapGestures(
                        onPress = { offset ->
                            val press = PressInteraction.Press(offset)
                            interactionSource.tryEmit(press)
                            val released = tryAwaitRelease()
                            interactionSource.tryEmit(
                                if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press)
                            )
                        },
                        onTap = {
                            android.util.Log.d("NarrowFoldDbg", "headline tap '${headline.toPlainText()}' vis=${headline.visibility} sec=${section.hashCode()} doubleTap=$doubleTapEnabled")
                            ix.onToggleSection(section)
                        },
                        onLongPress = { ix.onLongPressSection(section) },
                        onDoubleTap = if (!doubleTapEnabled) null else { _ ->
                            val h = currentDoubleTapText.value
                            val lr = headlineLayout
                            if (h != null && lr != null) {
                                val off = lr.getOffsetForPosition(lastDownPos)
                                h(annotated.text, off, lr.getLineTop(lr.getLineForOffset(off)) + with(density) { 2.dp.toPx() })
                            }
                        },
                    )
                }
                .then(swipeModifier)
                .then(if (ix.highlightedSection === section) Modifier.background(MaterialTheme.colorScheme.primaryContainer) else Modifier)
                .padding(top = 2.dp, bottom = 2.dp)
                .then(if (onDoubleTapText == null) Modifier else Modifier.pointerInput(section) {
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            ev.changes.forEach { if (it.changedToDown()) lastDownPos = it.position }
                        }
                    }
                }),
        ) {
            Text(
                text = annotated,
                style = base,
                onTextLayout = { headlineLayout = it },
                modifier = Modifier.widthIn(max = 1000.dp),
            )
        }
    }
}

/** Width of the revealed action pane (in dp) for the swipe-to-cycle-TODO
 *  gesture. Matches flutter_slidable's default action extent feel. */
private val TODO_SLIDE_WIDTH = 130

/** Width of the swipe-LEFT action pane (the heading menu). Same feel as the
 *  TODO pane; fire threshold is half the width, like the TODO swipe. */
private val MENU_SLIDE_WIDTH = 130

/** The per-heading action menu. Opens anchored to the heading row (swipe
 *  left) or under the narrow top bar's button — at the heading's position on
 *  screen, never as a bottom sheet. Schedule/deadline and Refile today;
 *  other lesser-used heading functions belong here as they arrive. */
@Composable
fun HeadingActionMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onSchedule: () -> Unit = {},
    onRefile: () -> Unit,
    onClock: () -> Unit = {},
    clockLabel: String = "Clock in",
    clockEnabled: Boolean = true,
    offsetX: Dp = 0.dp,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        offset = DpOffset(offsetX, 0.dp),
    ) {
        DropdownMenuItem(
            text = { Text("Refile") },
            leadingIcon = {
                Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null)
            },
            onClick = onRefile,
        )
        DropdownMenuItem(
            text = { Text("Schedule") },
            leadingIcon = {
                Icon(Icons.Filled.Event, contentDescription = null)
            },
            onClick = onSchedule,
        )
        DropdownMenuItem(
            text = { Text(clockLabel) },
            leadingIcon = {
                Icon(Icons.Filled.Schedule, contentDescription = null)
            },
            onClick = onClock,
            enabled = clockEnabled,
        )
    }
}

/** Index of [section]'s headline row in flattened [rows] (identity match),
 *  or -1. A refile moves rows around while leaving the AST's source lines
 *  stale, so scroll-to-new-location matches the moved instance, not a line. */
fun headlineRowIndex(rows: List<RenderRow>, section: OrgSection): Int =
    rows.indexOfFirst { it is HeadlineRow && it.section === section }

/** Whether the headline should show the org-mode `...` "folded" ellipsis.
 *  Mirrors the upstream Flutter package `OrgSectionWidget._openEnough`. */
private fun showEllipsis(section: OrgSection, vis: Visibility): Boolean = when (vis) {
    Visibility.folded -> !section.isEmpty
    Visibility.contents -> section.body.any { it !is OrgSection }
    Visibility.children, Visibility.subtree, Visibility.unchanged -> false
    Visibility.hidden -> false
}

private fun buildHeadlineString(
    headline: OrgHeadline,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    colors: OrgColors,
    levelColor: androidx.compose.ui.graphics.Color,
    showEllipsis: Boolean,
    isDoneKeyword: (String) -> Boolean,
): AnnotatedString = runCatching {
    buildAnnotatedString {
        // Leading stars (colored by level), then the separating space.
        val stars = "*".repeat(headline.level.coerceAtLeast(1))
        withStyle(SpanStyle(color = levelColor)) { append(stars) }
        append(' ')
        // TODO/DONE keyword.
        headline.keyword?.let { kw ->
            val kc = if (isDoneKeyword(kw)) colors.doneColor else colors.todoColor
            withStyle(SpanStyle(color = kc)) { append(kw) }
            append(' ')
        }
        // Priority [#A].
        headline.priority?.let { p ->
            withStyle(SpanStyle(color = colors.priorityColor)) { append("[#$p]") }
            append(' ')
        }
        // Title (inline markup/links/timestamps, level-colored by inheritance).
        // Track the title's plain text in `sb` so search highlights can be
        // applied at the correct absolute offsets (offset by the prefix length).
        val titleStart = this.length
        val titleSb = StringBuilder()
        appendInlineNodes(headline.title, settings, colors, titleSb, searchQuery, settings.readerMode)
        if (searchQuery != null && titleSb.isNotEmpty()) {
            for (range in searchQuery.matches(titleSb.toString())) {
                addStyle(SpanStyle(background = colors.highlightColor), titleStart + range.first, titleStart + range.last + 1)
            }
        }
        // Tags inline (the upstream Flutter package simpleLayout path).
        if (!settings.readerMode && headline.tags.isNotEmpty()) {
            append(' ')
            withStyle(SpanStyle(color = levelColor)) {
                append(headline.tags.joinToString("") { ":$it" } + ":")
            }
        }
        if (showEllipsis) append("...")
    }
}.getOrElse {
    AnnotatedString(headline.toPlainText())
}

/** Look up an inline annotation at [offset] in the already-built [annotated]
 *  string and dispatch the right callback; fall back to [fallback] (e.g. cycle
 *  the section's visibility). Offset alignment is exact because the annotation
 *  ranges were laid down at absolute positions while building the string. */
private fun dispatchInlineClick(
    annotated: AnnotatedString,
    offset: Int,
    ix: RowInteractions,
    fallback: () -> Unit,
) {
    annotated.getStringAnnotations(TS_TAG, offset, offset).firstOrNull()?.let {
        ix.onTimestampTap(OrgInline.parseTimestamp(it.item) ?: return@let); return
    }
    annotated.getStringAnnotations(CITE_TAG, offset, offset).firstOrNull()?.let {
        ix.onCitationTap(it.item.split(',').filter(String::isNotBlank)); return
    }
    annotated.getStringAnnotations(LINK_TAG, offset, offset).firstOrNull()?.let {
        ix.onLinkTap(it.item); return
    }
    fallback()
}

// --- Properties drawer (metadata card) -------------------------------

/** View-mode rendering of a `:PROPERTIES:` drawer (design B, approved
 *  2026-11-27): a compact card at the drawer's position under its
 *  heading, one row per property. The key is muted, the value is
 *  normal text. Values go through the inline parser and the same
 *  renderer as body text, so an org link in a value stays tappable.
 *  The raw `:PROPERTIES:` / `:KEY:` / `:END:` lines never render.
 *  Edit mode is untouched: it still edits the raw drawer text. */
@Composable
private fun PropertiesCardComposable(
    drawer: OrgPropertyDrawer,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    ix: RowInteractions,
    depth: Int,
    colors: OrgColors,
    onDoubleTapText: ((String, Int, Float) -> Unit)? = null,
) {
    val keyStyle = baseTextStyle(settings).copy(
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = ((BASE_FONT_SP - 2) * settings.textScale).sp,
        lineHeight = lineHeightSp(settings, 1.3),
    )
    val valueStyle = baseTextStyle(settings).copy(
        fontSize = ((BASE_FONT_SP - 2) * settings.textScale).sp,
        lineHeight = lineHeightSp(settings, 1.3),
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (depth * 4).dp, top = 4.dp, bottom = 6.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        drawer.properties.forEach { (key, value) ->
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth()) {
                Text(text = key, style = keyStyle, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                val annotated = renderInline(
                    OrgInline.parse(value), settings, searchQuery, colors, settings.readerMode,
                )
                Box(Modifier.weight(2f)) {
                    SelectableAnnotatedText(
                        text = annotated,
                        style = valueStyle,
                        onClick = { off -> dispatchInlineClick(annotated, off, ix) {} },
                        onDoubleTap = onDoubleTapText?.let { h ->
                            { off: Int, lt: Float -> h(annotated.text, off, lt) }
                        },
                    )
                }
            }
        }
    }
}

/** LOGBOOK drawer: its CLOCK lines, plus today's total for this heading. */
@Composable
private fun LogbookComposable(section: OrgSection, settings: OrgRenderSettings, depth: Int) {
    val lines = section.headline?.logbook.orEmpty()
    if (lines.isEmpty()) return
    val style = baseTextStyle(settings).copy(color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = ((BASE_FONT_SP - 2) * settings.textScale).sp)
    Column(Modifier.fillMaxWidth().padding(start = (depth * 4).dp, top = 2.dp, bottom = 4.dp)) {
        lines.forEach { Text(it, style = style) }
        val today = com.connor.notes.org.OrgClock.sectionTodayTotalMinutes(section)
        if (today > 0) Text("Today: " + com.connor.notes.org.OrgClock.formatDuration(today), style = style.copy(fontWeight = FontWeight.Bold))
    }
}

// --- Paragraph / list / block / table --------------------------------

@Composable
private fun ParagraphComposable(
    para: OrgParagraph,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    ix: RowInteractions,
    depth: Int,
    colors: OrgColors,
    onDoubleTapText: ((String, Int, Float) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val single = para.content.singleOrNull()
    if (single is OrgLink && single.isImage) {
        ImageParagraph(single, settings, colors, ix)
        return
    }
    val annotated = renderInline(para.content, settings, searchQuery, colors, settings.readerMode)
    SelectableAnnotatedText(
        text = annotated,
        style = baseTextStyle(settings).copy(lineHeight = lineHeightSp(settings, 1.4)),
        onClick = { off -> dispatchInlineClick(annotated, off, ix) {} },
        onDoubleTap = onDoubleTapText?.let { h ->
            { off: Int, lt: Float -> h(annotated.text, off, lt + with(density) { 2.dp.toPx() }) }
        },
        modifier = Modifier.fillMaxWidth().padding(start = (depth * 4).dp, top = 2.dp, bottom = 2.dp),
    )
}

/** Standalone image link paragraph (`[[url.png]]` on its own line).
 *  Renders inline when remote images are enabled; falls back to a tappable
 *  link (the original's _ImageError behavior) when disabled or when the fetch fails,
 *  so a gated/offline image is visible as a link instead of a silent blank.
 *
 *  MUST use coil's `AsyncImage(model=...)`, NOT a bare
 *  `Image(rememberAsyncImagePainter(...))`: the painter-only form never
 *  attaches coil's ConstraintsSizeResolver, so in a LazyColumn (unbounded
 *  height, no intrinsic size while loading) it measures 0x0, never draws,
 *  and never even launches the request ($home_repo/apps/android/learnings/
 *  remote-images-authelia-gate-blank.md). */
@Composable
private fun ImageParagraph(
    link: OrgLink,
    settings: OrgRenderSettings,
    colors: OrgColors,
    ix: RowInteractions,
) {
    var failed by remember(link.target) { mutableStateOf(false) }
    if (settings.remoteImages && !failed) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(link.target)
                .crossfade(true)
                .build(),
            contentDescription = link.description?.joinToString("") { it.toPlainText() },
            onError = { failed = true },
            modifier = Modifier
                .padding(vertical = 4.dp)
                .widthIn(max = 700.dp)
                .clickable { ix.onImageTap(link.target) },
        )
        return
    }
    val annotated = renderInline(listOf(link), settings, null, colors, settings.readerMode)
    SelectableAnnotatedText(
        text = annotated,
        style = baseTextStyle(settings).copy(lineHeight = lineHeightSp(settings, 1.4)),
        onClick = { off -> dispatchInlineClick(annotated, off, ix) {} },
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 2.dp),
    )
}

@Composable
private fun ListComposable(
    list: OrgList,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    ix: RowInteractions,
    depth: Int,
    colors: OrgColors,
    onListDoubleTap: ((List<String>, Int, String, Int, Float) -> Unit)? = null,
) {
    val density = LocalDensity.current
    // Rendered content of every item, in order: the double-tap mapping
    // locates the tapped item's source slice by finding these in order.
    val itemRenderedTexts = remember(list, settings, searchQuery, colors) {
        list.items.map { renderInline(it.content, settings, searchQuery, colors, settings.readerMode).text }
    }
    Column(modifier = Modifier.padding(start = (depth * 4).dp, bottom = 4.dp)) {
        list.items.forEachIndexed { itemIndex, item ->
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                // the upstream Flutter package renders the literal bullet ("-"/"+"/"*"/"1.") and
                // the checkbox ("[ ]"/"[-]/"[X]") as bold text — not a "•" glyph.
                SelectableAnnotatedText(
                    text = AnnotatedString(
                        (item.bullet + " ") +
                            (item.checkbox?.let { cb ->
                                when (cb) {
                                    CheckboxState.off -> "[ ]"
                                    CheckboxState.started -> "[-]"
                                    CheckboxState.done -> "[X]"
                                }
                            } ?: "") + (if (item.checkbox != null) " " else "")
                    ),
                    style = baseTextStyle(settings).copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier
                        .widthIn(min = 24.dp)
                        .then(
                            if (item.checkbox != null) Modifier.clickable { ix.onCheckboxToggle(item) } else Modifier,
                        ),
                )
                item.tag?.let { tag ->
                    val annotated = AnnotatedString(tag, SpanStyle(fontWeight = FontWeight.Bold))
                    SelectableAnnotatedText(
                        text = annotated,
                        style = baseTextStyle(settings),
                    )
                    SelectableAnnotatedText(
                        text = AnnotatedString(" :: "),
                        style = baseTextStyle(settings).copy(fontWeight = FontWeight.Bold),
                    )
                }
                val annotated = renderInline(item.content, settings, searchQuery, colors, settings.readerMode)
                SelectableAnnotatedText(
                    text = annotated,
                    style = baseTextStyle(settings).copy(lineHeight = lineHeightSp(settings, 1.4)),
                    onClick = { off -> dispatchInlineClick(annotated, off, ix) {} },
                    onDoubleTap = onListDoubleTap?.let { h ->
                        // +1.dp: the item Row's vertical padding above the text.
                        { off: Int, lt: Float ->
                            h(itemRenderedTexts, itemIndex, annotated.text, off, lt + with(density) { 1.dp.toPx() })
                        }
                    },
                    modifier = Modifier.widthIn(max = 700.dp),
                )
            }
        }
    }
}

@Composable
private fun BlockComposable(block: OrgBlock, settings: OrgRenderSettings, colors: OrgColors) {
    when (block.blockType) {
        "src", "example", "export" -> {
            // the upstream Flutter package: example/export bodies are codeColor; src blocks are
            // monospace (optionally syntax-highlighted). We render verbatim in a
            // tinted box.
            val bodyColor = if (block.blockType == "src") MaterialTheme.colorScheme.onSurface else colors.codeColor
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(4.dp)),
            ) {
                val header = "#+BEGIN_${block.blockType}${if (block.parameters.isNotBlank()) " " + block.parameters else ""}"
                Text(
                    header,
                    color = colors.metaColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = ((BASE_FONT_SP - 2) * settings.textScale).sp,
                    modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, top = 6.dp),
                )
                Text(
                    block.body,
                    color = bodyColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = ((BASE_FONT_SP - 2) * settings.textScale).sp,
                    modifier = Modifier.padding(8.dp).horizontalScroll(rememberScrollState()),
                )
                Text(
                    "#+END_${block.blockType}",
                    color = colors.metaColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = ((BASE_FONT_SP - 2) * settings.textScale).sp,
                    modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, bottom = 6.dp),
                )
            }
        }
        "quote" -> Column(modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp)) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                Text(block.body, fontStyle = FontStyle.Italic, fontSize = (BASE_FONT_SP * settings.textScale).sp,
                    modifier = Modifier.padding(start = 8.dp).widthIn(max = 700.dp))
            }
        }
        "center" -> Text(block.body, fontSize = (BASE_FONT_SP * settings.textScale).sp,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).widthIn(max = 700.dp))
        "verse" -> Text(block.body, fontStyle = FontStyle.Italic, fontFamily = FontFamily.Serif,
            fontSize = (BASE_FONT_SP * settings.textScale).sp, modifier = Modifier.padding(vertical = 4.dp))
        "comment" -> {}
        else -> Text(block.body, fontSize = (BASE_FONT_SP * settings.textScale).sp, modifier = Modifier.padding(vertical = 4.dp))
    }
}

@Composable
private fun TableComposable(table: OrgTable, settings: OrgRenderSettings, colors: OrgColors) {
    val tColor = colors.tableColor
    Column(modifier = Modifier.padding(vertical = 4.dp).widthIn(max = 1000.dp)) {
        table.rows.forEach { row ->
            if (row.isSeparator) {
                HorizontalDivider(
                    color = tColor.copy(alpha = 0.5f),
                    thickness = 1.dp,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            } else {
                Row(modifier = Modifier.fillMaxWidth()) {
                    row.cells.forEach { cell ->
                        SelectableAnnotatedText(
                            text = renderInline(cell, settings, null, colors, settings.readerMode),
                            style = baseTextStyle(settings).copy(color = tColor),
                            modifier = Modifier.widthIn(min = 40.dp).padding(end = 12.dp, bottom = 1.dp),
                        )
                    }
                }
            }
        }
    }
}

// ===========================================================================
// Inline rendering → AnnotatedString, with search highlighting + citations.
// Mirrors the upstream Flutter package's `OrgSpanBuilder` (lib/src/span.dart):
//  - emphasis markers (`*`, `/`, …) are kept VISIBLE by default (the upstream Flutter package's
//    `hideEmphasisMarkers` is false); reader mode hides them.
//  - code/verbatim → codeColor (no font-family switch; base is already mono).
//  - links → linkColor + underline; timestamps → dateColor + underline;
//    citations → citationColor.
// ===========================================================================

private const val LINK_TAG = "link"
private const val TS_TAG = "ts"
private const val CITE_TAG = "cite"

private fun renderInline(
    nodes: List<OrgNode>,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    colors: OrgColors,
    hideEmphasisMarkers: Boolean = false,
): AnnotatedString = runCatching {
    buildAnnotatedString {
        val sb = StringBuilder()
        appendInlineNodes(nodes, settings, colors, sb, searchQuery, hideEmphasisMarkers)
        if (searchQuery != null && sb.isNotEmpty()) {
            for (range in searchQuery.matches(sb.toString())) {
                addStyle(SpanStyle(background = colors.highlightColor), range.first, range.last + 1)
            }
        }
    }
}.getOrElse {
    AnnotatedString(nodes.joinToString("") { runCatching { it.toPlainText() }.getOrElse { "" } })
}

private fun AnnotatedString.Builder.appendInlineNodes(
    nodes: List<OrgNode>,
    settings: OrgRenderSettings,
    colors: OrgColors,
    sb: StringBuilder,
    searchQuery: SearchQuery?,
    hideEmphasisMarkers: Boolean,
) {
    nodes.forEach { appendInlineNode(it, settings, colors, sb, searchQuery, hideEmphasisMarkers) }
}

private fun AnnotatedString.Builder.appendInlineNode(
    node: OrgNode,
    settings: OrgRenderSettings,
    colors: OrgColors,
    sb: StringBuilder,
    searchQuery: SearchQuery?,
    hideEmphasisMarkers: Boolean,
) {
    when (node) {
        is OrgText -> { append(node.text); sb.append(node.text) }
        is OrgMarkup -> {
            // the upstream Flutter package `fontStyleForOrgStyle`: bold/italic/underline/strike
            // mutate style; code/verbatim just recolor to codeColor.
            val style = when (node.marker) {
                '*' -> SpanStyle(fontWeight = FontWeight.Bold)
                '/' -> SpanStyle(fontStyle = FontStyle.Italic)
                '_' -> SpanStyle(textDecoration = TextDecoration.Underline)
                '+' -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                '=', '~' -> SpanStyle(color = colors.codeColor)
                else -> null
            }
            if (!hideEmphasisMarkers) {
                val markerStyle = when (node.marker) {
                    '=', '~' -> SpanStyle(color = colors.codeColor)
                    else -> style ?: SpanStyle()
                }
                withStyle(markerStyle) { append(node.marker) }
                sb.append(node.marker)
            }
            if (style != null) withStyle(style) {
                appendInlineNodes(node.content, settings, colors, sb, searchQuery, hideEmphasisMarkers)
            } else {
                appendInlineNodes(node.content, settings, colors, sb, searchQuery, hideEmphasisMarkers)
            }
            if (!hideEmphasisMarkers) {
                val markerStyle2 = when (node.marker) {
                    '=', '~' -> SpanStyle(color = colors.codeColor)
                    else -> style ?: SpanStyle()
                }
                withStyle(markerStyle2) { append(node.marker) }
                sb.append(node.marker)
            }
        }
        is OrgLink -> {
            val keys = citationKeys(node.target)
            if (keys != null) {
                val display = keys.joinToString(",") { it }
                pushStringAnnotation(CITE_TAG, keys.joinToString(","))
                withStyle(SpanStyle(color = colors.citationColor)) { append("[$display]") }
                pop()
                sb.append("[$display]")
                return
            }
            val display = node.description ?: listOf(OrgText(node.target))
            pushStringAnnotation(LINK_TAG, node.target)
            withStyle(SpanStyle(color = colors.linkColor, textDecoration = TextDecoration.Underline)) {
                display.forEach { appendInlineNode(it, settings, colors, sb, searchQuery, hideEmphasisMarkers) }
            }
            pop()
        }
        is OrgTimestamp -> {
            pushStringAnnotation(TS_TAG, node.raw)
            withStyle(SpanStyle(color = colors.dateColor, textDecoration = TextDecoration.Underline)) { append(node.raw) }
            pop()
            sb.append(node.raw)
        }
        is OrgLatex -> {
            withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = colors.metaColor)) { append(node.raw) }
            sb.append(node.raw)
        }
        else -> {}
    }
}

/** Recognise `cite[a-z]*:@key(;@key)` link targets → list of "@key". */
private fun citationKeys(target: String): List<String>? {
    val m = Regex("^cite[a-z]*:@", RegexOption.IGNORE_CASE).find(target) ?: return null
    val rest = target.substring(m.range.last + 1)
    val keys = rest.split(';').mapNotNull { k ->
        val trimmed = k.trim()
        if (trimmed.isEmpty()) null else if (trimmed.startsWith("@")) trimmed else "@$trimmed"
    }
    return keys.ifEmpty { null }
}
