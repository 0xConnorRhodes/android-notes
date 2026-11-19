package com.connor.notes.ui.document

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import com.connor.notes.org.OrgRule
import com.connor.notes.org.OrgSection
import com.connor.notes.org.SourceScrollTarget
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
    section.body.filter { it !is OrgSection }.forEach { flattenNode(it, 1, filter, out) }
    section.childrenSections.forEach { flattenSection(it, 1, filter, out) }
    return out
}

/** A LazyColumn item key that is (a) Bundle-saveable — Compose stores per-item
 *  saveable state (e.g. a block's horizontal scroll) keyed by this, and Bundle
 *  only holds primitives/Parcelable/Serializable, NOT arbitrary AST objects —
 *  and (b) unique + stable. Using the AST node itself as the key crashed every
 *  document open with `IllegalArgumentException: Type of the key … is not
 *  supported. On Android you can only use types which can be stored inside the
 *  Bundle.` (see telemetry). The node's identity hash is stable for the life of
 *  the parsed doc; appending the index guarantees uniqueness even if two nodes
 *  happen to share a hash code. */
private fun rowKey(row: RenderRow, index: Int): String = when (row) {
    is HeadlineRow -> "h-${row.section.hashCode()}-$index"
    is ParagraphRow -> "p-${row.para.hashCode()}-$index"
    is BlockRow -> "b-${row.block.hashCode()}-$index"
    is TableRow -> "t-${row.table.hashCode()}-$index"
    is ListRow -> "l-${row.list.hashCode()}-$index"
    is FootnoteRow -> "f-${row.fn.hashCode()}-$index"
    is KeywordRow -> "k-${row.kw.hashCode()}-$index"
    is CommentRow -> "c-${row.comment.hashCode()}-$index"
    is FixedWidthRow -> "w-$index"
    is RuleRow -> "r-$index"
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
        section.body.filter { it !is OrgSection }.forEach { flattenNode(it, depth + 1, filter, out) }
    }
    if (showChildren) {
        section.childrenSections.forEach { flattenSection(it, depth + 1, filter, out) }
    }
}

/** Fully-expanded flatten (narrow view): ignore per-section visibility. */
private fun flattenSectionExpanded(section: OrgSection, depth: Int, out: MutableList<RenderRow>) {
    if (section.headline != null) out += HeadlineRow(section, depth)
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
    /** When false, NEITHER swipe gesture is installed on headlines — no
     *  swipe-right-to-cycle-TODO and no swipe-left action menu — so
     *  horizontal drags fall through to a parent gesture consumer (e.g. the
     *  home screen's tab [HorizontalPager]). Used by the read-only agenda
     *  reader pane, where both actions are no-ops anyway. */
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
    /** When false, headlines don't install the swipe gestures (right to
     *  cycle TODO, left for the action menu), so horizontal drags pass
     *  through to a parent pager. */
    enableSwipeTodo: Boolean = true,
    /** Bumped on in-place visibility mutations so this view recomposes even
     *  though [doc] is the same instance (see folding-narrowing-noop learning). */
    revision: Int = 0,
    modifier: Modifier = Modifier,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
) {
    // Key flatten on revision: visibility is mutated in place on the AST.
    val rows = remember(doc, filter, revision) { flattenDocument(doc, filter) }
    val colors = orgColors()
    val ix = remember(
        onToggleSection, onLongPressSection, onLinkTap, onCheckboxToggle,
        onTimestampTap, onCitationTap, onImageTap, onCycleTodo, onSchedule, onRefile, enableSwipeTodo,
    ) {
        RowInteractions(onToggleSection, onLongPressSection, onLinkTap, onCheckboxToggle, onTimestampTap, onCitationTap, onImageTap, onCycleTodo, onSchedule, onRefile, enableSwipeTodo)
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp),
    ) {
        items(rows.size, key = { i -> rowKey(rows[i], i) }) { i ->
            RenderRowView(rows[i], doc, settings, searchQuery, ix, colors)
        }
        item { Spacer(Modifier.size(72.dp)) }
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
    enableSwipeTodo: Boolean = true,
    revision: Int = 0,
    modifier: Modifier = Modifier,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
) {
    val rows = remember(section, revision) { flattenSubtreeLive(section) }
    val colors = orgColors()
    val ix = remember(onToggleSection, onLongPressSection, onLinkTap, onCheckboxToggle, onTimestampTap, onCitationTap, onImageTap, onCycleTodo, onSchedule, onRefile, enableSwipeTodo) {
        RowInteractions(onToggleSection, onLongPressSection, onLinkTap, onCheckboxToggle, onTimestampTap, onCitationTap, onImageTap, onCycleTodo, onSchedule, onRefile, enableSwipeTodo)
    }
    LazyColumn(state = listState, modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        items(rows.size, key = { i -> rowKey(rows[i], i) }) { i ->
            RenderRowView(rows[i], doc, settings, searchQuery, ix, colors)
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
) {
    when (row) {
        is HeadlineRow -> HeadlineComposable(row.section, doc, settings, searchQuery, ix, colors)
        is ParagraphRow -> ParagraphComposable(row.para, settings, searchQuery, ix, row.depth, colors)
        is ListRow -> ListComposable(row.list, settings, searchQuery, ix, row.depth, colors)
        is BlockRow -> BlockComposable(row.block, settings, colors)
        is TableRow -> TableComposable(row.table, settings, colors)
        is RuleRow -> HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
        is FixedWidthRow -> SelectableAnnotatedText(
            text = AnnotatedString(": " + row.fw.text),
            style = baseTextStyle(settings).copy(color = colors.codeColor),
            modifier = Modifier.padding(start = (row.depth * 4).dp),
        )
        is KeywordRow -> SelectableAnnotatedText(
            text = AnnotatedString("#+${row.kw.key}: ${row.kw.value}"),
            style = baseTextStyle(settings).copy(color = colors.metaColor),
            modifier = Modifier.padding(start = (row.depth * 4).dp, top = 1.dp, bottom = 1.dp),
        )
        is CommentRow -> SelectableAnnotatedText(
            text = AnnotatedString("#${row.comment.text}"),
            style = baseTextStyle(settings).copy(color = colors.metaColor),
            modifier = Modifier.padding(start = (row.depth * 4).dp, top = 1.dp, bottom = 1.dp),
        )
        is FootnoteRow -> SelectableAnnotatedText(
            text = AnnotatedString("[fn:${row.fn.label}] " + row.fn.body.joinToString("") { it.toPlainText() }),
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
) {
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

    // --- Swipe actions (the original's section slide, both directions) ------------
    // Right: reveal the Cycle TODO pane; fire past half the pane width. Left:
    // reveal the heading-menu pane; on release, open the per-heading menu
    // anchored to THIS row (at the heading's vertical position, near the
    // finger — never a bottom sheet). The slide is contained entirely inside
    // HeadlineComposable so it never touches the LazyColumn item
    // enter/exit path (fold-animateitem-stable-keys learning).
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val todoWidthPx = with(density) { TODO_SLIDE_WIDTH.dp.toPx() }
    val menuWidthPx = with(density) { MENU_SLIDE_WIDTH.dp.toPx() }
    val todoFirePx = todoWidthPx * 0.5f
    val menuFirePx = menuWidthPx * 0.5f
    // Animatable so the settle animation and the finger-follow share one source
    // of truth (translationX). Keyed on section: a recycled row resets to rest.
    val slideX = remember(section) { Animatable(0f) }
    val isDone = headline.keyword?.let { doc.todoSettings.isDone(it) } ?: false
    val actionColor = if (isDone) colors.doneColor else colors.todoColor
    val menuColor = MaterialTheme.colorScheme.secondaryContainer
    val onMenuColor = MaterialTheme.colorScheme.onSecondaryContainer
    val surfaceColor = MaterialTheme.colorScheme.surface

    // The per-heading action menu. Hosted INSIDE the row box so it anchors to
    // the heading; the swipe's release x positions it near the finger.
    var headingMenuOpen by remember(section) { mutableStateOf(false) }
    var menuTouchX by remember(section) { mutableFloatStateOf(0f) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            // Clip so the sliding content never spills outside the row.
            .clip(RoundedCornerShape(6.dp)),
    ) {
        // Action panes revealed behind the content as it slides. Two
        // fixed-width strips (start = Cycle TODO, end = heading menu) so a
        // leftward drag never reveals the TODO pane and vice versa.
        Box(Modifier.matchParentSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(TODO_SLIDE_WIDTH.dp)
                    .fillMaxHeight()
                    .background(actionColor)
                    .padding(start = 20.dp),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, tint = Color.White)
                Spacer(Modifier.width(8.dp))
                Text("Cycle TODO", color = Color.White, fontWeight = FontWeight.Bold)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(MENU_SLIDE_WIDTH.dp)
                    .fillMaxHeight()
                    .background(menuColor)
                    .padding(end = 20.dp),
            ) {
                Text("Menu", color = onMenuColor, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null, tint = onMenuColor)
            }
        }

        // The headline itself, sliding with the finger. Opaque surface bg so it
        // covers the panes at rest. Tap = fold; long-press = narrow; horizontal
        // drag = the slide (the drag gesture cancels the click above).
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = slideX.value }
                .background(surfaceColor)
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = { ix.onToggleSection(section) },
                    onLongClick = { ix.onLongPressSection(section) },
                )
                .then(if (ix.enableSwipeTodo) Modifier.pointerInput(section) {
                    var acc = 0f
                    var fired = false
                    detectHorizontalDragGestures(
                        onDragStart = {
                            acc = 0f; fired = false
                            scope.launch { slideX.stop() }
                        },
                        onDragEnd = {
                            scope.launch {
                                if (!fired && acc >= todoFirePx) {
                                    fired = true
                                    ix.onCycleTodo(section)
                                } else if (!fired && acc <= -menuFirePx) {
                                    fired = true
                                    headingMenuOpen = true
                                }
                                slideX.animateTo(
                                    0f,
                                    spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessLow,
                                    ),
                                )
                            }
                        },
                        onDragCancel = {
                            scope.launch {
                                slideX.animateTo(
                                    0f,
                                    spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMedium,
                                    ),
                                )
                            }
                        },
                    ) { change, dragAmount ->
                        // Rightward opens the TODO pane, leftward the menu
                        // pane; clamp both so neither can over-reveal.
                        acc = (acc + dragAmount).coerceIn(-menuWidthPx, todoWidthPx)
                        menuTouchX = change.position.x
                        scope.launch { slideX.snapTo(acc) }
                    }
                } else Modifier)
                .padding(top = 2.dp, bottom = 2.dp),
        ) {
            // Headline is the title line only. Text after the source newline
            // (planning cookies, descriptions, …) lives in body rows below.
            // Plain Text (NOT inside a SelectionContainer): a SelectionContainer
            // would turn a long-press into a text-selection gesture and swallow
            // the narrow long-press above. Headline text isn't selectable as a
            // result — an acceptable trade so narrow stays reliable.
            Text(
                text = annotated,
                style = base,
                modifier = Modifier.widthIn(max = 1000.dp),
            )
        }

        if (headingMenuOpen) {
            HeadingActionMenu(
                expanded = true,
                onDismiss = { headingMenuOpen = false },
                onSchedule = {
                    headingMenuOpen = false
                    ix.onSchedule(section)
                },
                onRefile = {
                    headingMenuOpen = false
                    ix.onRefile(section)
                },
                offsetX = with(density) { menuTouchX.toDp() },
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

// --- Paragraph / list / block / table --------------------------------

@Composable
private fun ParagraphComposable(
    para: OrgParagraph,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    ix: RowInteractions,
    depth: Int,
    colors: OrgColors,
) {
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
) {
    Column(modifier = Modifier.padding(start = (depth * 4).dp, bottom = 4.dp)) {
        list.items.forEach { item ->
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
