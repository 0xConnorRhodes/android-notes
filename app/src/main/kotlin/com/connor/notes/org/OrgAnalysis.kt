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

/** Apply #+STARTUP visibility defaults to a freshly parsed document. */
fun applyDefaultVisibility(doc: OrgDocument) {
    val defaultState = when {
        doc.startup.showAll || doc.startup.showEverything -> Visibility.content
        doc.startup.content -> Visibility.content
        doc.startup.overview -> Visibility.folded
        else -> Visibility.children
    }
    fun apply(section: OrgSection) {
        val h = section.headline ?: return
        if (h.visibility == Visibility.unchanged) h.visibility = defaultState
        section.childrenSections.forEach(::apply)
    }
    doc.sections.forEach(::apply)
}
