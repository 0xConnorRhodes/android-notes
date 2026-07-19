package com.connor.notes.org

import com.connor.notes.data.DataSource

/** Resolve `#+INCLUDE: "path"` keyword lines by loading each referenced file
 *  via [source] and splicing its parsed sections in place. Mirrors the original's
 *  transclusion (a simplified form: it handles plain file includes, not the
 *  `:lines`/`:minlevel`/`:only` export options or radio-target transclusion).
 *  Recursion is capped at [maxDepth] to avoid include cycles. */
suspend fun OrgDocument.resolveTransclusions(
    source: DataSource,
    maxDepth: Int = 4,
    depth: Int = 0,
): OrgDocument {
    if (depth >= maxDepth) return this
    val newSections = mutableListOf<OrgSection>()
    for (section in sections) {
        newSections += section.resolveSectionTransclusions(source, maxDepth, depth)
    }
    if (newSections == sections) return this
    return OrgDocument(newSections, keywords, todoSettings, startup)
}

private suspend fun OrgSection.resolveSectionTransclusions(
    source: DataSource,
    maxDepth: Int,
    depth: Int,
): OrgSection {
    val newBody = mutableListOf<OrgNode>()
    var changed = false
    for (node in body) {
        if (node is OrgKeyword && node.key.equals("INCLUDE", true)) {
            val path = parseIncludePath(node.value)
            if (path != null) {
                val spliced = runCatching { spliceInclude(source, path, headline?.level ?: 1, maxDepth, depth) }
                    .getOrNull()
                if (spliced != null) {
                    newBody += spliced
                    changed = true
                    continue
                }
            }
        }
        newBody += node
    }
    if (!changed) return this
    return OrgSection(headline, newBody)
}

private suspend fun spliceInclude(
    source: DataSource,
    path: String,
    parentLevel: Int,
    maxDepth: Int,
    depth: Int,
): List<OrgNode> {
    val included = source.resolveRelative(path)
    val text = included.content()
    val doc = OrgParser.parse(text)
    val resolved = doc.resolveTransclusions(included, maxDepth, depth + 1)
    // Re-level each top included section to sit under the parent's subtree.
    return resolved.sections.map { section ->
        val delta = (parentLevel + 1) - (section.headline?.level ?: 1)
        shiftSection(section, delta)
    }
}

private fun shiftSection(section: OrgSection, delta: Int): OrgSection {
    val h = section.headline?.copy(level = (section.headline.level + delta).coerceAtLeast(1))
    val newBody = section.body.map { shiftNode(it, delta) }
    return OrgSection(h, newBody)
}

private fun shiftNode(node: OrgNode, delta: Int): OrgNode =
    if (node is OrgSection) shiftSection(node, delta) else node

/** Parse an INCLUDE value like `"./foo.org" :minlevel 2` → `./foo.org`. */
fun parseIncludePath(value: String): String? {
    val trimmed = value.trim()
    val m = Regex("\"([^\"]+)\"|(\\S+)").find(trimmed) ?: return null
    return (m.groupValues[1].ifEmpty { m.groupValues[2] }).takeIf { it.isNotBlank() }
}
