package com.connor.notes.org

import java.util.Calendar
import java.util.GregorianCalendar

// ===========================================================================
// Immutable AST mutation — the "zipper" substitute.
//
// the upstream Flutter package gives the original app an immutable edit API (doc.editNode(n).replace(r)
// .commit()). We don't have one, so this identity-based (===) recursive
// rebuild does the same job: given the [target] node (the exact instance the
// UI is holding) and a [replacement], produce a new tree with that node
// swapped in, rebuilding every ancestor on the path. This unlocks checkbox
// toggling, TODO cycling, narrow edit-back, and undo/redo.
// ===========================================================================

/** Replace [target] (matched by identity) with [replacement] in this tree. */
fun OrgNode.replaceNode(target: OrgNode, replacement: OrgNode): OrgNode {
    if (this === target) return replacement
    val rebuilt = when (this) {
        is OrgDocument -> {
            val newSections = sections.map { it.replaceNode(target, replacement) as OrgSection }
            OrgDocument(newSections, keywords, todoSettings, startup)
        }
        is OrgSection -> {
            val newHeadline = headline?.let { it.replaceNode(target, replacement) as? OrgHeadline } ?: headline
            val newBody = body.map { it.replaceNode(target, replacement) }
            OrgSection(newHeadline, newBody)
        }
        is OrgHeadline -> {
            // Visibility is mutable state; preserve it across title/keyword edits.
            val newTitle = title.map { it.replaceNode(target, replacement) }
            copy(title = newTitle, visibility = visibility)
        }
        is OrgList -> {
            val newItems = items.map { it.replaceNode(target, replacement) as OrgListItem }
            OrgList(newItems, ordered)
        }
        is OrgListItem -> {
            val newContent = content.map { it.replaceNode(target, replacement) }
            val newBody = body.map { it.replaceNode(target, replacement) }
            OrgListItem(bullet, counter, checkbox, newContent, newBody, tag)
        }
        is OrgParagraph -> OrgParagraph(content.map { it.replaceNode(target, replacement) })
        is OrgMarkup -> OrgMarkup(marker, content.map { it.replaceNode(target, replacement) })
        is OrgLink -> {
            val newDesc = description?.map { it.replaceNode(target, replacement) }
            OrgLink(this.target, newDesc, isImage)
        }
        is OrgTable -> OrgTable(rows.map { row ->
            if (row.isSeparator) row else OrgTableRow(row.cells.map { cell -> cell.map { it.replaceNode(target, replacement) } }, false)
        })
        is OrgFootnote -> OrgFootnote(label, body.map { it.replaceNode(target, replacement) })
        else -> this
    }
    // Ancestors are new instances; they still start on the same source line.
    if (rebuilt !== this) rebuilt.sourceLine = sourceLine
    return rebuilt
}

// ===========================================================================
// Path-addressed slots — the narrow editor's splice anchor.
//
// Identity-based replaceNode dies the moment a splice rebuilds the tree, and
// a re-resolved identity ANCHOR DRIFTS once the buffer stops being exactly
// one headline-rooted section (extra top-level headlines, deleted headline):
// merged-away text starts duplicating on every resave. A slot is a stable
// PATH address of the span the editor buffer owns, so every autosave
// rewrites the same span wholesale — Emacs narrow-to-region semantics.
// ===========================================================================

/** Uniform child access for path addressing. */
private fun OrgNode.childList(): List<OrgNode>? = when (this) {
    is OrgDocument -> sections
    is OrgSection -> body
    else -> null
}

/** Identity path of [target] within this document: one child index per hop
 *  from the root, the last addressing [target] inside its parent's children
 *  (documents' children are their sections, sections' their body). Null when
 *  [target] is not in this tree. */
fun OrgDocument.pathTo(target: OrgNode): List<Int>? {
    fun walk(node: OrgNode, acc: List<Int>): List<Int>? {
        if (node === target) return acc
        val children = node.childList() ?: return null
        for ((i, child) in children.withIndex()) {
            walk(child, acc + i)?.let { return it }
        }
        return null
    }
    return walk(this, emptyList())
}

/** Replace the child at [parent]/[index] (a [pathTo]-style parent path plus
 *  index within that parent's children) with [nodes]. Rebuilds only the
 *  ancestors along the path; all other indices — including other slots —
 *  stay valid. Contract: at the document level ([parent] empty) every node
 *  in [nodes] must be an [OrgSection]. Null when the path or index is stale
 *  (the tree was restructured elsewhere). */
fun OrgDocument.replaceSlot(parent: List<Int>, index: Int, nodes: List<OrgNode>): OrgDocument? {
    fun rebuild(node: OrgNode, path: List<Int>): OrgNode? {
        val children = node.childList() ?: return null
        if (path.isEmpty()) {
            if (index !in children.indices) return null
            return when (node) {
                is OrgDocument -> {
                    @Suppress("UNCHECKED_CAST")
                    val sections = replaced(children as List<OrgSection>, index, nodes as List<OrgSection>) ?: return null
                    OrgDocument(sections, node.keywords, node.todoSettings, node.startup)
                        .also { it.sourceLine = node.sourceLine }
                }
                is OrgSection -> OrgSection(node.headline, replaced(children, index, nodes) ?: return null)
                    .also { it.sourceLine = node.sourceLine }
                else -> null
            }
        }
        val i = path.first()
        if (i !in children.indices) return null
        val newChild = rebuild(children[i], path.drop(1)) ?: return null
        val newChildren = children.toMutableList()
        newChildren[i] = newChild
        return when (node) {
            is OrgDocument -> {
                @Suppress("UNCHECKED_CAST")
                OrgDocument(newChildren as List<OrgSection>, node.keywords, node.todoSettings, node.startup)
                    .also { it.sourceLine = node.sourceLine }
            }
            is OrgSection -> OrgSection(node.headline, newChildren).also { it.sourceLine = node.sourceLine }
            else -> null
        }
    }
    return rebuild(this, parent) as? OrgDocument
}

private fun <T> replaced(list: List<T>, index: Int, nodes: List<T>): List<T>? {
    if (index !in list.indices) return null
    val out = list.toMutableList()
    out.removeAt(index)
    out.addAll(index, nodes)
    return out
}

/** The narrow editor's slot: the path address of the span the editor buffer
 *  owns in the parent doc, captured once when editing starts. */
data class NarrowSlot(val parent: List<Int>, val index: Int, val level: Int)

/** A successful splice: the rewritten parent doc plus the section the view
 *  should keep pointing at (the buffer's first headed section, re-leveled),
 *  or null when the buffer owns no headed section — the doc still reflects
 *  the edit either way. */
data class SplicedSection(val doc: OrgDocument, val section: OrgSection?)

/** Splice an edited narrow-editor buffer back into its [slot] — the heart of
 *  the narrow editor's autosave. The buffer REPLACES the slot's span
 *  wholesale: every top-level section in it becomes a sibling at the slot's
 *  depth, a leading headline-less prologue is kept as slot content (parent
 *  body text / a null-headline section at the document level), and a blank
 *  buffer removes the span. Never refused — the editor must never be the
 *  only copy of typed text (2026-09-12 penance-notes loss; see
 *  apps/android/notes/$home_repo/apps/android/learnings/silent-narrow-refusal-data-loss.md). Null
 *  only when the slot no longer resolves. */
fun spliceSectionEdit(doc: OrgDocument, slot: NarrowSlot, editedMarkup: String): SplicedSection? {
    val parsed = OrgParser.parse(editedMarkup).sections.map { shiftSubtreeLevels(it, slot.level) }
    val prologue = parsed.firstOrNull()?.takeIf { it.headline == null }?.body.orEmpty()
    val headed = parsed.filter { it.headline != null }
    val nodes: List<OrgNode> = if (slot.parent.isEmpty()) {
        listOfNotNull(prologue.takeIf { it.isNotEmpty() }?.let { OrgSection(null, it) }) + headed
    } else {
        prologue + headed
    }
    val newDoc = doc.replaceSlot(slot.parent, slot.index, nodes) ?: return null
    return SplicedSection(newDoc, headed.firstOrNull())
}

/** Shift a section's own headline and every descendant's by the delta to
 *  [targetLevel], preserving the subtree's relative structure (a re-leveled
 *  `* X` with a `** Y` child becomes `** X` + `*** Y`). */
private fun shiftSubtreeLevels(section: OrgSection, targetLevel: Int): OrgSection {
    val h = section.headline ?: return section
    val delta = targetLevel - h.level
    if (delta == 0) return section
    fun shift(s: OrgSection): OrgSection = OrgSection(
        s.headline?.let { it.copy(level = it.level + delta) },
        s.body.map { if (it is OrgSection) shift(it) else it },
    )
    return shift(section)
}

/** The plain-text content of a node tree (used by search + agenda title). */
fun OrgNode.toPlainText(): String {
    val sb = StringBuilder()
    appendPlainText(sb)
    return sb.toString()
}

private fun OrgNode.appendPlainText(sb: StringBuilder) {
    when (this) {
        is OrgText -> sb.append(text)
        is OrgMarkup -> content.forEach { it.appendPlainText(sb) }
        is OrgParagraph -> content.forEach { it.appendPlainText(sb) }
        is OrgLink -> {
            val d = description
            if (d != null) d.forEach { it.appendPlainText(sb) } else sb.append(target)
        }
        is OrgHeadline -> title.forEach { it.appendPlainText(sb) }
        is OrgSection -> {
            headline?.appendPlainText(sb)
            body.forEach { it.appendPlainText(sb) }
        }
        is OrgList -> items.forEach { it.appendPlainText(sb) }
        is OrgListItem -> {
            tag?.let { sb.append(it).append(" ") }
            content.forEach { it.appendPlainText(sb) }
            body.forEach { it.appendPlainText(sb) }
        }
        is OrgBlock -> sb.append(body)
        is OrgFixedWidth -> sb.append(text)
        is OrgLatex -> sb.append(raw)
        is OrgFootnote -> body.forEach { it.appendPlainText(sb) }
        is OrgTimestamp -> sb.append(raw)
        else -> {}
    }
}

// ===========================================================================
// Section lookup by Org "search option" target.
//   https://orgmode.org/manual/Search-Options.html
//   *headline  #custom-id  id:uuid  /regexp/  42(line)  named-target
// ===========================================================================

/** The :ID: property (if any) on this headline's drawer. */
val OrgHeadline.id: String?
    get() = propertyDrawer?.properties?.firstOrNull { it.first.equals("ID", true) }?.second

/** The :CUSTOM_ID: property (if any). */
val OrgHeadline.customId: String?
    get() = propertyDrawer?.properties?.firstOrNull { it.first.equals("CUSTOM_ID", true) }?.second

/** The plain-text title of a section's headline. */
val OrgSection.rawTitle: String?
    get() = headline?.toPlainText()

/** Find a section by an Org search-option [target] string. */
fun OrgDocument.sectionForTarget(target: String): OrgSection? {
    val trimmed = target.trim()
    if (trimmed.isEmpty()) return null
    return when {
        trimmed.startsWith("*") -> findByHeadline(trimmed.substring(1).trim())
        trimmed.startsWith("#") -> findByCustomId(trimmed.substring(1).trim())
        trimmed.startsWith("id:", ignoreCase = true) -> findById(trimmed.substring(3).trim())
        isRegexpSearch(trimmed) -> findByRegexp(parseRegexpSearch(trimmed))
        isLineNumberSearch(trimmed) -> null // unsupported
        else -> findByHeadline(trimmed) // last resort: plain headline match
    }
}

fun OrgDocument.sectionWithId(id: String): OrgSection? = findById(id)
fun OrgDocument.sectionWithCustomId(customId: String): OrgSection? = findByCustomId(customId)

private fun OrgDocument.findByHeadline(title: String): OrgSection? =
    allSections().firstOrNull { it.headline?.toPlainText()?.equals(title, true) == true }
        ?: allSections().firstOrNull { it.headline?.toPlainText()?.contains(title, true) == true }

private fun OrgDocument.findByCustomId(customId: String): OrgSection? =
    allSections().firstOrNull { it.headline?.customId?.equals(customId, true) == true }

private fun OrgDocument.findById(id: String): OrgSection? =
    allSections().firstOrNull { it.headline?.id?.equals(id, true) == true }

private fun OrgDocument.findByRegexp(pattern: String): OrgSection? {
    val re = runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull() ?: return null
    return allSections().firstOrNull { s -> s.headline?.toPlainText()?.let { re.containsMatchIn(it) } == true }
}

/** Depth-first list of every section in the document (incl. nested). */
fun OrgDocument.allSections(): List<OrgSection> {
    val out = mutableListOf<OrgSection>()
    fun walk(section: OrgSection) {
        out += section
        section.childrenSections.forEach(::walk)
    }
    sections.forEach(::walk)
    return out
}

fun isRegexpSearch(target: String): Boolean =
    target.startsWith("/") && target.lastIndexOf("/") > 0

fun parseRegexpSearch(target: String): String {
    val first = target.indexOf('/')
    val last = target.lastIndexOf('/')
    return if (first >= 0 && last > first) target.substring(first + 1, last) else target.trimStart('/')
}

fun isLineNumberSearch(target: String): Boolean = target.toIntOrNull() != null

/** A stable string identifying a section for restoration (prefers id/custom-id). */
fun OrgSection.targetString(): String? {
    headline?.id?.let { return "id:$it" }
    headline?.customId?.let { return "#$it" }
    rawTitle?.let { return "*$it" }
    return null
}

/**
 * After a remote file reload, should a narrowed view swap in [newSection]?
 *
 * - Target gone ([newSection] is null) → keep showing the previous subtree.
 * - Target still there but serialized markup is unchanged (the edit was in a
 *   sibling / elsewhere in the file) → keep the current AST so fold state
 *   inside the narrowed view is preserved.
 * - Markup of the narrowed subtree actually changed → refresh.
 */
fun shouldRefreshNarrowSection(currentSection: OrgSection?, newSection: OrgSection?): Boolean {
    if (newSection == null) return false
    if (currentSection == null) return true
    return OrgSerializer.serializeSection(currentSection) != OrgSerializer.serializeSection(newSection)
}

// ===========================================================================
// Timestamp repeater expansion (for agenda scheduling).
//   +Nd  ++Nd  .+Nd   repeaters;  -Nd  --Nd   delays.
// Mirrors the original's expandTimestamp/expandDate in lib/src/agenda.dart.
// ===========================================================================

/** All active (non-range) timestamps relevant to this section's scheduling. */
fun OrgSection.activeTimestamps(): List<OrgTimestamp> {
    val out = mutableListOf<OrgTimestamp>()
    headline?.planning?.let { p ->
        listOfNotNull(p.scheduled, p.deadline).forEach { collectActive(it, out) }
    }
    body.forEach { node -> walk(node) { if (it is OrgTimestamp && it.isActive) out.add(it) } }
    return out
}

private fun collectActive(ts: OrgTimestamp, out: MutableList<OrgTimestamp>) {
    out.add(ts)
    ts.end?.let { collectActive(it, out) }
}

/** Expand a (possibly repeating) timestamp into its concrete occurrence dates,
 *  bounded by [limit]. Handles `+`/`++`/`.+` repeaters and `-`/`--` delays.
 *  Mirrors the original's expandTimestamp/expandDate in lib/src/agenda.dart. */
fun expandTimestamp(timestamp: OrgTimestamp, limit: Int = 64, now: Long = System.currentTimeMillis()): List<java.util.Calendar> {
    val base = toCalendar(timestamp) ?: return emptyList()
    val repeater = timestamp.repeater?.let(::parseModifier)
    val delay = timestamp.warning?.let(::parseModifier)
    if (repeater == null) {
        // Single occurrence, possibly delayed.
        val first = (base.clone() as java.util.Calendar)
        if (delay != null && delay.prefix == '-') {
            first.add(first.fieldOf(delay.unit), -delay.value)
        }
        return listOf(first)
    }
    // Generate occurrences by stepping the repeater. For `++`/`.+` we anchor on
    // now so habit-style repeaters surface their next future occurrence.
    var anchor = base
    if (repeater.prefix == '+' || repeater.prefix == '.') {
        while (anchor.timeInMillis < now) {
            anchor = (anchor.clone() as java.util.Calendar).apply { add(fieldOf(repeater.unit), repeater.value) }
        }
    }
    val out = mutableListOf<java.util.Calendar>()
    var cur = anchor
    val horizon = now + 365L * 24 * 3600 * 1000 // cap at one year ahead
    while (out.size < limit && cur.timeInMillis <= horizon) {
        out += (cur.clone() as java.util.Calendar)
        cur = (cur.clone() as java.util.Calendar).apply { add(fieldOf(repeater.unit), repeater.value) }
    }
    return out
}

private data class Modifier(val prefix: Char, val value: Int, val unit: Char)

private fun parseModifier(s: String): Modifier? {
    // Shapes: "+1w", "++1w", ".+1w", "-1d", "--1d"
    val m = Regex("([.+\\-]?)(\\+|-)?(\\d+)([hdwmy])").matchEntire(s.trim()) ?: return null
    val prefix = m.groupValues[1].ifEmpty { m.groupValues[2] }.firstOrNull() ?: '+'
    val value = m.groupValues[3].toIntOrNull() ?: return null
    val unit = m.groupValues[4].first()
    return Modifier(prefix, value, unit)
}

private fun toCalendar(ts: OrgTimestamp): java.util.Calendar? {
    return GregorianCalendar(ts.year, ts.month - 1, ts.day, ts.hour ?: 0, ts.minute ?: 0)
}

private fun java.util.Calendar.fieldOf(unit: Char): Int = when (unit) {
    'h' -> Calendar.HOUR_OF_DAY
    'd' -> Calendar.DAY_OF_MONTH
    'w' -> Calendar.WEEK_OF_YEAR
    'm' -> Calendar.MONTH
    'y' -> Calendar.YEAR
    else -> Calendar.DAY_OF_MONTH
}
