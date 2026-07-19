package com.connor.notes.ui.document

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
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
import com.connor.notes.org.OrgPlanning
import com.connor.notes.org.OrgRule
import com.connor.notes.org.OrgSection
import com.connor.notes.org.OrgTable
import com.connor.notes.org.OrgText
import com.connor.notes.org.OrgTimestamp
import com.connor.notes.org.Visibility
import com.connor.notes.org.OrgInline
import com.connor.notes.org.toPlainText
import com.connor.notes.ui.FilterData
import com.connor.notes.ui.SearchQuery

/** Render settings applied to the document. */
data class OrgRenderSettings(
    val textScale: Float = 1f,
    val readerMode: Boolean = false,
    val remoteImages: Boolean = true,
    val fontFamily: String = "monospace",
)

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
private class RuleRow : RenderRow() {
    override val key get() = "rule"
    override fun searchText() = ""
}
private class FixedWidthRow(val fw: FixedWidthRowData, val depth: Int) : RenderRow() {
    override val key get() = fw
    override fun searchText() = fw.text
}
private class FootnoteRow(val fn: OrgFootnote, val depth: Int) : RenderRow() {
    override val key get() = fn
    override fun searchText() = fn.toPlainText()
}
private class FixedWidthRowData(val text: String)

/** Flatten the document into display rows, applying visibility + filter. */
fun flattenDocument(
    doc: OrgDocument,
    filter: FilterData = FilterData(),
): List<RenderRow> {
    val out = mutableListOf<RenderRow>()
    doc.sections.forEach { flattenSection(it, 0, filter, out) }
    return out
}

/** Flatten a single section as a root, fully expanded (for narrow view). */
fun flattenSubtree(section: OrgSection): List<RenderRow> {
    val out = mutableListOf<RenderRow>()
    out += HeadlineRow(section, 0)
    section.body.forEach { flattenNode(it, 1, FilterData(), out) }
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
    is FixedWidthRow -> "w-$index"
    is RuleRow -> "r-$index"
}

private fun flattenSection(section: OrgSection, depth: Int, filter: FilterData, out: MutableList<RenderRow>) {
    if (!filter.isEmpty && !sectionSurvives(section, filter)) return
    val h = section.headline
    if (h != null) out += HeadlineRow(section, depth)
    val showBody = h == null || h.visibility == Visibility.children ||
        h.visibility == Visibility.content || h.visibility == Visibility.unchanged
    if (showBody) {
        section.body.forEach { flattenNode(it, depth + 1, filter, out) }
    }
}

private fun flattenNode(node: OrgNode, depth: Int, filter: FilterData, out: MutableList<RenderRow>) {
    when (node) {
        is OrgSection -> flattenSection(node, depth, filter, out)
        is OrgParagraph -> out += ParagraphRow(node, depth)
        is OrgList -> out += ListRow(node, depth)
        is OrgBlock -> out += BlockRow(node, depth)
        is OrgTable -> out += TableRow(node, depth)
        is OrgRule -> out += RuleRow()
        is com.connor.notes.org.OrgFixedWidth -> out += FixedWidthRow(FixedWidthRowData(node.text), depth)
        is OrgFootnote -> out += FootnoteRow(node, depth)
        else -> {}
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
    modifier: Modifier = Modifier,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
) {
    val rows = flattenDocument(doc, filter)
    val ix = remember(
        onToggleSection, onLongPressSection, onLinkTap, onCheckboxToggle,
        onTimestampTap, onCitationTap, onImageTap, onCycleTodo,
    ) {
        RowInteractions(onToggleSection, onLongPressSection, onLinkTap, onCheckboxToggle, onTimestampTap, onCitationTap, onImageTap, onCycleTodo)
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp),
    ) {
        items(rows.size, key = { i -> rowKey(rows[i], i) }) { i ->
            RenderRowView(rows[i], doc, settings, searchQuery, ix)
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
    modifier: Modifier = Modifier,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
) {
    val rows = flattenSubtree(section)
    val ix = remember(onToggleSection, onLongPressSection, onLinkTap, onCheckboxToggle, onTimestampTap, onCitationTap, onImageTap, onCycleTodo) {
        RowInteractions(onToggleSection, onLongPressSection, onLinkTap, onCheckboxToggle, onTimestampTap, onCitationTap, onImageTap, onCycleTodo)
    }
    LazyColumn(state = listState, modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        items(rows.size, key = { i -> rowKey(rows[i], i) }) { i ->
            RenderRowView(rows[i], doc, settings, searchQuery, ix)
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
) {
    when (row) {
        is HeadlineRow -> HeadlineComposable(row.section, doc, settings, searchQuery, ix)
        is ParagraphRow -> ParagraphComposable(row.para, settings, searchQuery, ix, row.depth)
        is ListRow -> ListComposable(row.list, settings, searchQuery, ix, row.depth)
        is BlockRow -> BlockComposable(row.block, settings)
        is TableRow -> TableComposable(row.table, settings)
        is RuleRow -> HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
        is FixedWidthRow -> SelectableAnnotatedText(
            text = AnnotatedString(": " + row.fw.text),
            style = MaterialTheme.typography.bodyLarge.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = (13 * settings.textScale).sp,
            ),
            modifier = Modifier.padding(start = (row.depth * 4).dp),
        )
        is FootnoteRow -> SelectableAnnotatedText(
            text = AnnotatedString("[fn:${row.fn.label}] " + row.fn.body.joinToString("") { it.toPlainText() }),
            style = MaterialTheme.typography.bodyLarge.copy(
                color = MaterialTheme.colorScheme.outline,
                fontSize = (12 * settings.textScale).sp,
            ),
        )
    }
}

// --- Headline ---------------------------------------------------------

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun HeadlineComposable(
    section: OrgSection,
    doc: OrgDocument,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    ix: RowInteractions,
) {
    val headline = section.headline ?: return
    val base = Modifier
        .fillMaxWidth()
        .combinedClickable(onClick = { ix.onToggleSection(section) }, onLongClick = { ix.onLongPressSection(section) })
        .pointerInput(section) {
            // Swipe-to-cycle-TODO (the original's section slide action).
            var acc = 0f
            var fired = false
            detectHorizontalDragGestures(
                onDragStart = { acc = 0f; fired = false },
                onDragEnd = {},
            ) { _, dragAmount ->
                acc += dragAmount
                if (!fired && acc > 120f) { fired = true; ix.onCycleTodo(section) }
            }
        }
        .padding(start = (section.headline.level - 1).coerceAtLeast(0).let { it * 4 }.dp, top = 4.dp, bottom = 2.dp)
    val isDone = headline.keyword != null && doc.todoSettings.isDone(headline.keyword!!)
    val keywordColor = if (isDone) Color(0xFF2E7D32) else Color(0xFFC62828)
    val folded = headline.visibility == Visibility.folded
    Row(verticalAlignment = Alignment.Top, modifier = base) {
        if (!settings.readerMode) {
            Icon(
                imageVector = if (folded) Icons.Filled.ArrowRight else Icons.Filled.ArrowDropDown,
                contentDescription = if (folded) "Expand" else "Fold",
                modifier = Modifier.size(18.dp).padding(top = 2.dp),
                tint = MaterialTheme.colorScheme.outline,
            )
            Spacer(Modifier.width(2.dp))
        }
        Column(modifier = Modifier.widthIn(max = 1000.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                if (headline.keyword != null) {
                    Text(
                        headline.keyword!!,
                        color = keywordColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = (14 * settings.textScale).sp,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
                headline.priority?.let {
                    Text(
                        "[#$it]",
                        color = Color(0xFF6A1B9A),
                        fontWeight = FontWeight.Bold,
                        fontSize = (14 * settings.textScale).sp,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                SelectableAnnotatedText(
                    text = renderInline(headline.title, settings, searchQuery),
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = (15 * settings.textScale).sp,
                        fontFamily = fontFamilyFor(settings.fontFamily),
                    ),
                    onClick = { off -> handleInlineClick(headline.title, off, ix) { ix.onToggleSection(section) } },
                    modifier = Modifier.widthIn(max = 700.dp),
                )
            }
            headline.planning?.let { PlanningLine(it, settings) }
            if (!settings.readerMode && headline.tags.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                ) {
                    headline.tags.forEach { tag ->
                        Text(
                            ":$tag:",
                            color = MaterialTheme.colorScheme.outline,
                            fontSize = (11 * settings.textScale).sp,
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(3.dp))
                                .padding(horizontal = 3.dp, vertical = 1.dp),
                        )
                        Spacer(Modifier.width(3.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun PlanningLine(planning: OrgPlanning, settings: OrgRenderSettings) {
    val parts = buildList {
        planning.scheduled?.let { add("SCHEDULED: ${it.raw}") }
        planning.deadline?.let { add("DEADLINE: ${it.raw}") }
        if (!settings.readerMode) planning.closed?.let { add("CLOSED: ${it.raw}") }
    }
    if (parts.isEmpty()) return
    Text(
        parts.joinToString("  "),
        color = MaterialTheme.colorScheme.outline,
        fontSize = (12 * settings.textScale).sp,
        modifier = Modifier.padding(start = 18.dp, bottom = 2.dp),
    )
}

// --- Paragraph / list / block / table --------------------------------

@Composable
private fun ParagraphComposable(
    para: OrgParagraph,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    ix: RowInteractions,
    depth: Int,
) {
    val single = para.content.singleOrNull()
    if (single is OrgLink && single.isImage) {
        if (settings.remoteImages) {
            AsyncImage(
                model = single.target,
                contentDescription = single.description?.joinToString("") { it.toPlainText() },
                modifier = Modifier
                    .padding(vertical = 4.dp)
                    .widthIn(max = 700.dp)
                    .clickable { ix.onImageTap(single.target) },
            )
        }
        return
    }
    SelectableAnnotatedText(
        text = renderInline(para.content, settings, searchQuery),
        style = MaterialTheme.typography.bodyLarge.copy(
            fontSize = (14 * settings.textScale).sp,
            fontFamily = fontFamilyFor(settings.fontFamily),
        ),
        onClick = { off -> handleInlineClick(para.content, off, ix) {} },
        modifier = Modifier.fillMaxWidth().padding(start = (depth * 4).dp, top = 3.dp, bottom = 3.dp),
    )
}

@Composable
private fun ListComposable(
    list: OrgList,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
    ix: RowInteractions,
    depth: Int,
) {
    Column(modifier = Modifier.padding(start = (depth * 4 + 4).dp, bottom = 4.dp)) {
        list.items.forEach { item ->
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                Text(
                    if (list.ordered) "${item.counter ?: ""}." else "•",
                    fontSize = (14 * settings.textScale).sp,
                    modifier = Modifier.width(20.dp),
                )
                item.checkbox?.let { cb ->
                    Text(
                        when (cb) {
                            CheckboxState.off -> "[ ]"
                            CheckboxState.started -> "[-]"
                            CheckboxState.done -> "[X]"
                        },
                        fontSize = (14 * settings.textScale).sp,
                        color = if (cb == CheckboxState.done) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(end = 6.dp).clickable { ix.onCheckboxToggle(item) },
                    )
                }
                item.tag?.let { tag ->
                    Text("$tag :: ", fontWeight = FontWeight.Bold, fontSize = (14 * settings.textScale).sp)
                }
                SelectableAnnotatedText(
                    text = renderInline(item.content, settings, searchQuery),
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = (14 * settings.textScale).sp,
                        fontFamily = fontFamilyFor(settings.fontFamily),
                    ),
                    onClick = { off -> handleInlineClick(item.content, off, ix) {} },
                    modifier = Modifier.widthIn(max = 700.dp),
                )
            }
        }
    }
}

@Composable
private fun BlockComposable(block: OrgBlock, settings: OrgRenderSettings) {
    when (block.blockType) {
        "src", "example", "export" -> Box(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(4.dp)),
        ) {
            Text(
                block.body,
                fontFamily = FontFamily.Monospace,
                fontSize = (12 * settings.textScale).sp,
                modifier = Modifier.padding(8.dp).horizontalScroll(rememberScrollState()),
            )
        }
        "quote" -> Column(modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp)) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                Text(block.body, fontStyle = FontStyle.Italic, fontSize = (14 * settings.textScale).sp,
                    modifier = Modifier.padding(start = 8.dp).widthIn(max = 700.dp))
            }
        }
        "center" -> Text(block.body, fontSize = (14 * settings.textScale).sp,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).widthIn(max = 700.dp))
        "verse" -> Text(block.body, fontStyle = FontStyle.Italic, fontFamily = FontFamily.Serif,
            fontSize = (14 * settings.textScale).sp, modifier = Modifier.padding(vertical = 4.dp))
        "comment" -> {}
        else -> Text(block.body, fontSize = (14 * settings.textScale).sp, modifier = Modifier.padding(vertical = 4.dp))
    }
}

@Composable
private fun TableComposable(table: OrgTable, settings: OrgRenderSettings) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        table.rows.forEach { row ->
            if (row.isSeparator) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
            } else {
                Row(modifier = Modifier.fillMaxWidth()) {
                    row.cells.forEach { cell ->
                        Text(
                            text = renderInline(cell, settings, null),
                            fontSize = (13 * settings.textScale).sp,
                            modifier = Modifier.widthIn(min = 40.dp).padding(end = 12.dp, bottom = 1.dp),
                        )
                    }
                }
            }
        }
    }
}

// ===========================================================================
// Inline rendering → AnnotatedString, with search highlighting + citations
// ===========================================================================

private const val LINK_TAG = "link"
private const val TS_TAG = "ts"
private const val CITE_TAG = "cite"

private fun renderInline(
    nodes: List<OrgNode>,
    settings: OrgRenderSettings,
    searchQuery: SearchQuery?,
): AnnotatedString = runCatching {
    buildAnnotatedString {
        val sb = StringBuilder()
        nodes.forEach { appendInline(it, settings, sb) }
        if (searchQuery != null && sb.isNotEmpty()) {
            for (range in searchQuery.matches(sb.toString())) {
                addStyle(SpanStyle(background = Color(0x66FFEB3B)), range.first, range.last + 1)
            }
        }
    }
}.getOrElse {
    // Defensive: never let an inline-rendering hiccup crash the whole screen.
    AnnotatedString(nodes.joinToString("") { runCatching { it.toPlainText() }.getOrElse { "" } })
}

private fun AnnotatedString.Builder.appendInline(node: OrgNode, settings: OrgRenderSettings, sb: StringBuilder) {
    when (node) {
        is OrgText -> { append(node.text); sb.append(node.text) }
        is OrgMarkup -> {
            val style = when (node.marker) {
                '*' -> SpanStyle(fontWeight = FontWeight.Bold)
                '/' -> SpanStyle(fontStyle = FontStyle.Italic)
                '_' -> SpanStyle(textDecoration = TextDecoration.Underline)
                '+' -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                '=', '~' -> SpanStyle(fontFamily = FontFamily.Monospace)
                else -> null
            }
            if (style != null) withStyle(style) { node.content.forEach { appendInline(it, settings, sb) } }
            else node.content.forEach { appendInline(it, settings, sb) }
        }
        is OrgLink -> {
            // Citations: [cite:@key] come through OrgInline as a link with
            // target "cite:@key" (no protocol). Render as a styled badge.
            val keys = citationKeys(node.target)
            if (keys != null) {
                val display = keys.joinToString(",") { it }
                pushStringAnnotation(CITE_TAG, keys.joinToString(","))
                withStyle(SpanStyle(color = Color(0xFF00695C), fontWeight = FontWeight.Bold)) {
                    append("[$display]")
                }
                pop()
                sb.append("[$display]")
                return
            }
            val display = node.description ?: listOf(OrgText(node.target))
            pushStringAnnotation(LINK_TAG, node.target)
            withStyle(SpanStyle(color = Color(0xFF00695C), textDecoration = TextDecoration.Underline)) {
                display.forEach { appendInline(it, settings, sb) }
            }
            pop()
        }
        is OrgTimestamp -> {
            pushStringAnnotation(TS_TAG, node.raw)
            withStyle(SpanStyle(color = Color(0xFF1565C0))) { append(node.raw) }
            pop()
            sb.append(node.raw)
        }
        is OrgLatex -> {
            withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = Color(0xFF6A1B9A))) { append(node.raw) }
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

/** Dispatch a tap at [offset] to the right callback based on the annotation
 *  sitting under it (link / timestamp / citation); fall back to [fallback]. */
private fun handleInlineClick(
    nodes: List<OrgNode>,
    offset: Int,
    ix: RowInteractions,
    fallback: () -> Unit,
) {
    val annotated = renderInline(nodes, OrgRenderSettings(), null)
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
