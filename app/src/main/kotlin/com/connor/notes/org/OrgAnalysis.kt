package com.connor.notes.org

/** Document analysis + statistics, mirroring the original's `statistics.dart`.
 *  Drives the "X/Y" cookie recalculation after toggling a checkbox or
 *  cycling a TODO. */

data class DocumentAnalysis(
    val keywords: List<String>,
    val tags: List<String>,
    val priorities: List<String>,
    val hasRelativeLinks: Boolean,
    val hasRemoteImages: Boolean,
    val hasEncryptedContent: Boolean,
    val hasAgendaEntries: Boolean,
)

fun analyze(doc: OrgDocument): DocumentAnalysis {
    val keywords = mutableSetOf<String>()
    val tags = mutableSetOf<String>()
    val priorities = mutableSetOf<String>()
    var relative = false
    var remote = false

    doc.headlines.forEach { h ->
        h.keyword?.let { keywords += it }
        tags += h.tags
        h.priority?.let { priorities += it }
    }
    walk(doc) { node ->
        when (node) {
            is OrgLink -> {
                val t = node.target
                if (t.startsWith("http://", true) || t.startsWith("https://", true)) {
                    if (node.isImage) remote = true
                } else if (t.startsWith("file:") || t.startsWith("./") || t.startsWith("../") ||
                    (!t.contains(':') && !t.startsWith("#") && !t.startsWith("("))
                ) {
                    relative = true
                }
            }
            else -> {}
        }
    }
    return DocumentAnalysis(
        keywords = (keywords + doc.todoSettings.allTodo + doc.todoSettings.allDone).distinct(),
        tags = tags.sorted(),
        priorities = priorities.sorted(),
        hasRelativeLinks = relative,
        hasRemoteImages = remote,
        hasEncryptedContent = false,
        hasAgendaEntries = doc.headlines.any { it.planning != null },
    )
}

/** Depth-first traversal of all nodes. */
fun walk(node: OrgNode, visit: (OrgNode) -> Unit) {
    visit(node)
    node.children.forEach { walk(it, visit) }
}

// ---------------------------------------------------------------------------
// Checkbox / cookie statistics (matches the original's recalculateListStats /
// recalculateHeadlineStats). Cookies are [/], [%], or [N/M] strings embedded
// in a headline title or list item.
// ---------------------------------------------------------------------------

private val cookieRe = Regex("\\[(\\d*)(/|%)(\\d*)\\]")

/** Toggle a checkbox and return the new state. */
fun OrgListItem.toggleCheckbox(): CheckboxState = when (checkbox) {
    null, CheckboxState.off -> CheckboxState.done
    CheckboxState.started -> CheckboxState.done
    CheckboxState.done -> CheckboxState.off
}

/** Recompute [N/M] / [%] cookies in [headline]'s title from its section's
 *  direct checkbox children. Rebuilds the title via [replaceNode]. */
fun recalculateHeadlineStats(doc: OrgDocument, headline: OrgHeadline): OrgDocument {
    val section = findSectionForHeadline(doc, headline) ?: return doc
    val (done, total) = countCheckboxes(section.body)
    return updateHeadlineCookie(doc, headline, done, total)
}

/** Recompute headline cookies for the section that owns [toggledItem],
 *  after a checkbox toggle. Counts every checkbox in that section's body
 *  (recursing into nested lists, stopping at sub-sections) — matching the original's
 *  `recalculateListStats`. Also updates a `[/]`/`[%]`/`[N/M]` cookie sitting
 *  in the nearest enclosing list item's text, if any. */
fun recalculateListStats(doc: OrgDocument, toggledItem: OrgListItem): OrgDocument {
    var result = doc
    // 1. Headline cookie for the owning section.
    val section = findSectionContaining(doc, toggledItem)
    if (section != null && section.headline != null) {
        val (done, total) = countCheckboxes(section.body)
        result = updateHeadlineCookie(result, section.headline!!, done, total)
    }
    // 2. Nearest enclosing list item cookie (nested checklists), best-effort.
    val enclosingItem = findEnclosingListItem(doc, toggledItem)
    if (enclosingItem != null) {
        val list = findListContaining(result, enclosingItem)
        if (list != null) {
            val (done, total) = countListDirect(list)
            result = updateListItemCookie(result, enclosingItem, done, total)
        }
    }
    return result
}

private fun findSectionForHeadline(doc: OrgDocument, target: OrgHeadline): OrgSection? =
    doc.allSections().firstOrNull { it.headline === target }

private fun findSectionContaining(doc: OrgDocument, needle: OrgNode): OrgSection? =
    doc.allSections().firstOrNull { s ->
        s.body.any { containsNode(it, needle) }
    }

private fun findListContaining(doc: OrgDocument, item: OrgListItem): OrgList? {
    var found: OrgList? = null
    walk(doc) { node ->
        if (node is OrgList && node.items.any { it === item } && found == null) found = node
    }
    return found
}

private fun findEnclosingListItem(doc: OrgDocument, needle: OrgListItem): OrgListItem? {
    var found: OrgListItem? = null
    walk(doc) { node ->
        if (node is OrgListItem && node.body.any { containsNode(it, needle) } && found == null) {
            found = node
        }
    }
    return found
}

fun containsNode(haystack: OrgNode, needle: OrgNode): Boolean {
    if (haystack === needle) return true
    return haystack.children.any { containsNode(it, needle) }
}

/** Count checkbox items across [nodes], recursing into nested lists and list
 *  item bodies, but not into sub-sections. */
private fun countCheckboxes(nodes: List<OrgNode>): Pair<Int, Int> {
    var done = 0
    var total = 0
    for (node in nodes) {
        when (node) {
            is OrgList -> {
                val (d, t) = countListDirect(node)
                done += d; total += t
            }
            is OrgListItem -> {
                if (node.checkbox != null) {
                    total++
                    if (node.checkbox == CheckboxState.done) done++
                }
                val (d, t) = countCheckboxes(node.body)
                done += d; total += t
            }
            else -> {}
        }
    }
    return done to total
}

private fun countListDirect(list: OrgList): Pair<Int, Int> {
    var done = 0
    var total = 0
    for (item in list.items) {
        if (item.checkbox != null) {
            total++
            if (item.checkbox == CheckboxState.done) done++
        }
    }
    return done to total
}

private fun updateHeadlineCookie(
    doc: OrgDocument,
    headline: OrgHeadline,
    done: Int,
    total: Int,
): OrgDocument {
    if (headline.title.none { it is OrgText && cookieRe.containsMatchIn(it.text) }) return doc
    val newTitle = headline.title.map { node ->
        if (node is OrgText) OrgText(node.text.replaceCookie(done, total)) else node
    }
    return doc.replaceNode(headline, headline.copy(title = newTitle)) as OrgDocument
}

private fun updateListItemCookie(
    doc: OrgDocument,
    item: OrgListItem,
    done: Int,
    total: Int,
): OrgDocument {
    if (item.content.none { it is OrgText && cookieRe.containsMatchIn(it.text) }) return doc
    val newContent = item.content.map { node ->
        if (node is OrgText) OrgText(node.text.replaceCookie(done, total)) else node
    }
    return doc.replaceNode(item, OrgListItem(item.bullet, item.counter, item.checkbox, newContent, item.body, item.tag)) as OrgDocument
}

private fun String.replaceCookie(done: Int, total: Int): String =
    this.replace(cookieRe) { m ->
        when (m.groupValues[2]) {
            "/" -> "[$done/$total]"
            "%" -> {
                val pct = if (total == 0) 0 else (done * 100 / total)
                "[$pct%]"
            }
            else -> m.value
        }
    }

/** Replace a node's TODO keyword (cycling) and return a new headline. */
fun OrgHeadline.withCycledTodo(settings: TodoSettings): OrgHeadline {
    val next = settings.cycle(keyword)
    return copy(keyword = next)
}

/** Apply #+STARTUP visibility defaults to a freshly parsed document.
 *
 *  Matches the upstream Flutter package's `OrgSettings.startupFolded` mapping
 *  (lib/src/settings.dart) and its default of `folded` (overview):
 *  - `overview`         -> folded
 *  - `content`          -> contents   (all headlines, no body)
 *  - `showall`/`showeverything` -> subtree
 *  - (no #+STARTUP)     -> folded      (the upstream Flutter package's `_kDefaultVisibilityState`)
 *
 *  Headlines tagged ARCHIVE default to folded regardless (the upstream Flutter package folds
 *  archives on init). */
fun applyDefaultVisibility(doc: OrgDocument) {
    val defaultState = when {
        doc.startup.showAll || doc.startup.showEverything -> Visibility.subtree
        doc.startup.content -> Visibility.contents
        doc.startup.overview -> Visibility.folded
        else -> Visibility.folded
    }
    fun apply(section: OrgSection) {
        val h = section.headline ?: return
        if (h.visibility == Visibility.unchanged) {
            val isArchive = h.tags.any { it.equals("ARCHIVE", ignoreCase = false) }
            h.visibility = if (isArchive) Visibility.folded else defaultState
        }
        section.childrenSections.forEach(::apply)
    }
    doc.sections.forEach(::apply)
}

/** The `:VISIBILITY:` property value in this headline's drawer, if any. */
val OrgHeadline.visibilityProperty: String?
    get() = propertyDrawer?.properties?.firstOrNull { it.first.equals("VISIBILITY", true) }?.second?.trim()

/** True when the drawer carries `:VISIBILITY: folded`. */
fun OrgHeadline.hasFoldedVisibilityProperty(): Boolean =
    visibilityProperty.equals("folded", ignoreCase = true)

/** Force every headline in the document fully expanded (subtree), regardless of
 *  `#+STARTUP` or archive state, except a headline whose PROPERTIES drawer
 *  carries `:VISIBILITY: folded`: that heading starts folded. The property
 *  sets only this initial state; it is never written back. */
fun expandAll(doc: OrgDocument) {
    doc.allSections().forEach { s ->
        s.headline?.let {
            it.visibility = if (it.hasFoldedVisibilityProperty()) Visibility.folded else Visibility.subtree
        }
    }
}

/** [OrgParser.parse] plus the app's open-time visibility defaults: everything
 *  expanded except `:VISIBILITY: folded` headings: the document every reader
 *  of a note starts from. */
fun parseExpanded(text: String): OrgDocument =
    OrgParser.parse(text).also { applyDefaultVisibility(it); expandAll(it) }

/** Copy each headline's fold state from [old] to the freshly parsed [fresh],
 *  by headline id. Used on in-place refreshes (a sync reload landing while a
 *  note is open, an editor return) so a manual fold/unfold stays final for
 *  as long as the note stays open and `:VISIBILITY:` does not re-assert.
 *  Headlines only in [fresh] keep their initial state. */
fun carryFoldState(old: OrgDocument, fresh: OrgDocument) {
    val before = HashMap<HeadlineId, Visibility>()
    for ((s, id) in old.headlineIds()) s.headline?.let { before[id] = it.visibility }
    for ((s, id) in fresh.headlineIds()) before[id]?.let { s.headline?.visibility = it }
}

// ---------------------------------------------------------------------------
// Visibility cycling. Global toolbar cycle still mirrors the upstream Flutter package's
// `folding.dart` / `_cycleVisibility`. Per-headline taps (`cycleVisibilityOf`)
// are content-aware (see $home_repo/apps/android/learnings/context-aware-headline-fold-taps.md) rather
// than a fixed folded→children→subtree cycle.
// ---------------------------------------------------------------------------

/** A section is "empty" (for cycling purposes) if it has neither body content
 *  nor child sections — mirrors the upstream Flutter package `OrgSection.isEmpty`. */
val OrgSection.isEmpty: Boolean
    get() = childrenSections.isEmpty() && body.none { it !is OrgSection }

/** Global cycle: folded -> contents -> subtree -> folded.
 *  (`children` also collapses to `folded`; `hidden` is sticky for sparse trees.) */
fun Visibility.cycleGlobal(): Visibility = when (this) {
    Visibility.folded -> Visibility.contents
    Visibility.contents -> Visibility.subtree
    Visibility.subtree, Visibility.children -> Visibility.folded
    Visibility.hidden -> Visibility.hidden
    Visibility.unchanged -> Visibility.contents
}

/** State to apply to a section's descendants when the section itself cycles.
 *  Mirrors `OrgVisibilityState.subtreeState`. */
fun Visibility.subtreeState(): Visibility = when (this) {
    Visibility.folded, Visibility.contents, Visibility.children -> Visibility.folded
    Visibility.subtree -> Visibility.subtree
    Visibility.hidden, Visibility.unchanged -> this
}

/**
 * True when every body and nested headline under this section is already
 * visible — i.e. expanding further to [Visibility.subtree] would reveal
 * nothing new. Empty folded leaves count as unfolded (they have nothing to
 * show). Used so headline taps are content-aware instead of blindly cycling
 * folded → children → subtree.
 */
fun OrgSection.isFullyUnfolded(): Boolean {
    val h = headline
    if (h != null) {
        when (h.visibility) {
            Visibility.folded, Visibility.hidden -> return isEmpty
            Visibility.contents -> {
                // `contents` shows descendant headlines but hides all bodies.
                if (body.any { it !is OrgSection }) return false
            }
            Visibility.children, Visibility.subtree, Visibility.unchanged -> { /* body visible */ }
        }
    }
    return childrenSections.all { it.isFullyUnfolded() }
}

private fun OrgHeadline.isArchiveTag(): Boolean =
    tags.any { it.equals("ARCHIVE", ignoreCase = false) }

/** Cycle the visibility of EVERY section in the document (the toolbar action).
 *  Mirrors the upstream Flutter package `OrgController.cycleVisibility()`: if all non-archive
 *  sections share one state, advance to the next global state; otherwise jump
 *  to folded (overview). Archive sections that are folded stay folded. */
fun OrgDocument.cycleVisibilityGlobal(to: Visibility? = null) {
    val participating = allSections().filterNot { it.headline?.isArchiveTag() == true }
    val states = participating.mapNotNull { it.headline?.visibility }.toSet()
    val current = if (states.size == 1) states.single() else null
    var next = to ?: current?.cycleGlobal() ?: Visibility.folded
    if (next == current) return
    allSections().forEach { s ->
        val h = s.headline ?: return@forEach
        if (h.isArchiveTag() && h.visibility == Visibility.folded) return@forEach
        h.visibility = next
    }
}

/**
 * Headline-tap visibility: content-aware, not a fixed 3-step cycle.
 *
 * - Fully folded → unfold one level ([Visibility.children]; empty sections
 *   go straight to [Visibility.subtree] since children would be a no-op).
 * - Not yet fully unfolded (partial / deeper content still hidden) → expand
 *   the whole subtree.
 * - Already fully unfolded (nothing left to reveal) → fold.
 *
 * Descendants are set to the matching [subtreeState] as before.
 */
fun OrgDocument.cycleVisibilityOf(section: OrgSection) {
    val h = section.headline ?: return
    android.util.Log.d("NarrowFoldDbg", "cycleVisibilityOf '${h.toPlainText()}' ${h.visibility} sec=${section.hashCode()}")
    if (h.visibility == Visibility.hidden) return
    val newVis = when {
        h.visibility == Visibility.folded || h.visibility == Visibility.unchanged ->
            if (section.isEmpty) Visibility.subtree else Visibility.children
        section.isFullyUnfolded() -> Visibility.folded
        else -> Visibility.subtree
    }
    val descendantState = newVis.subtreeState()
    section.childrenSections.forEach { sub -> setSubtreeVisibility(sub, descendantState) }
    h.visibility = newVis
}

private fun setSubtreeVisibility(section: OrgSection, state: Visibility) {
    val h = section.headline
    if (h != null) {
        if (!(h.isArchiveTag() && h.visibility == Visibility.folded)) h.visibility = state
    }
    section.childrenSections.forEach { setSubtreeVisibility(it, state) }
}
