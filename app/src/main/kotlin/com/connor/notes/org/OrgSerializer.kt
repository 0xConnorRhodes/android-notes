package com.connor.notes.org

/** Serialize an [OrgDocument] (or any node tree) back to Org-mode markup.
 *  Used to persist edits: the document page mutates the AST in place and
 *  serializes on save. */
object OrgSerializer {

    fun serialize(doc: OrgDocument): String {
        val sb = StringBuilder()
        for (kw in doc.keywords) {
            sb.append("#+").append(kw.key).append(": ").append(kw.value).append('\n')
        }
        for (seq in doc.todoSettings.sequences) {
            if (seq == TodoSettings.default.sequences.first()) continue // implicit default
            val parts = seq.keywords + (if (seq.doneKeywords.isNotEmpty()) listOf("|") + seq.doneKeywords else emptyList())
            sb.append("#+TODO: ").append(parts.joinToString(" ")).append('\n')
        }
        for (s in doc.sections) sb.append(serializeSection(s))
        // Ensure trailing newline if document had one (org convention).
        if (sb.isNotEmpty() && !sb.endsWith('\n')) sb.append('\n')
        return sb.toString()
    }

    fun serializeSection(section: OrgSection): String {
        val sb = StringBuilder()
        section.headline?.let { sb.append(serializeHeadline(it)).append('\n') }
        // The parser lifts :PROPERTIES: drawers off the body onto the headline
        // (OrgHeadline.propertyDrawer), so they must be re-emitted from there —
        // otherwise every whole-document save silently dropped them (surfaced
        // by the refile work, which moves headline-attached metadata).
        section.headline?.propertyDrawer?.let { sb.append(serializeNode(it)) }
        section.headline?.logbook?.let { lines ->
            sb.append(":LOGBOOK:\n")
            for (l in lines) sb.append(l).append('\n')
            sb.append(":END:\n")
        }
        for (node in section.body) sb.append(serializeNode(node))
        return sb.toString()
    }

    fun serializeHeadline(h: OrgHeadline): String {
        val sb = StringBuilder()
        sb.append("*".repeat(h.level)).append(' ')
        if (h.keyword != null) sb.append(h.keyword).append(' ')
        if (h.priority != null) sb.append("[#").append(h.priority).append("] ")
        if (h.commented) sb.append("COMMENT ")
        h.title.forEach { sb.append(serializeInline(it)) }
        if (h.tags.isNotEmpty()) {
            sb.append("  :").append(h.tags.joinToString(":")).append(':')
        }
        return sb.toString().trimEnd()
    }

    fun serializeNode(node: OrgNode): String = when (node) {
        is OrgParagraph -> node.content.joinToString("") { serializeInline(it) } + "\n\n"
        is OrgText -> node.text
        is OrgRule -> "-----\n\n"
        is OrgComment -> "#" + node.text + "\n"
        is OrgFixedWidth -> ": " + node.text + "\n"
        is OrgKeyword -> "#+" + node.key + ": " + node.value + "\n"
        is OrgSection -> serializeSection(node)
        is OrgBlock -> {
            val lang = node.parameters.substringBefore(' ').trim()
            val beginParams = if (lang.isNotBlank()) ":" + lang else ""
            val rest = node.parameters.substringAfter(' ').trim()
            val beginLine = "#+BEGIN_" + node.blockType.uppercase() + beginParams +
                if (rest.isNotBlank()) " $rest" else ""
            beginLine + "\n" + node.body + "\n#+END_" + node.blockType.uppercase() + "\n\n"
        }
        is OrgTable -> {
            node.rows.joinToString("") { row ->
                if (row.isSeparator) "|---+---|\n"
                else "| " + row.cells.joinToString(" | ") { c ->
                    c.joinToString("") { serializeInline(it) }
                } + " |\n"
            } + "\n"
        }
        is OrgList -> {
            node.items.joinToString("") { serializeListItem(it, node.ordered) }
        }
        is OrgListItem -> serializeListItem(node, ordered = false)
        is OrgFootnote -> "[fn:" + node.label + "] " +
            node.body.joinToString("") { serializeNode(it) } + "\n\n"
        is OrgLogbook -> {
            if (node.lines.isEmpty()) "" else ":LOGBOOK:\n" + node.lines.joinToString("") { it + "\n" } + ":END:\n"
        }
        is OrgPropertyDrawer -> {
            if (node.properties.isEmpty()) ""
            else ":PROPERTIES:\n" + node.properties.joinToString("") { (k, v) ->
                ":$k: $v\n"
            } + ":END:\n"
        }
        is OrgPlanning -> {
            val parts = mutableListOf<String>()
            node.scheduled?.let { parts += "SCHEDULED: " + it.raw }
            node.deadline?.let { parts += "DEADLINE: " + it.raw }
            node.closed?.let { parts += "CLOSED: " + it.raw }
            if (parts.isEmpty()) "" else parts.joinToString("  ") + "\n"
        }
        else -> ""
    }

    private fun serializeListItem(item: OrgListItem, ordered: Boolean): String {
        val sb = StringBuilder()
        val bullet = if (ordered) (item.counter ?: "1") + "." else "-"
        sb.append(bullet).append(' ')
        if (item.checkbox != null) {
            sb.append(when (item.checkbox) {
                CheckboxState.off -> "[ ] "
                CheckboxState.started -> "[-] "
                CheckboxState.done -> "[X] "
            })
        }
        if (item.tag != null) {
            sb.append(item.tag).append(" :: ")
        }
        item.content.forEach { sb.append(serializeInline(it)) }
        sb.append('\n')
        for (child in item.body) {
            sb.append("  ").append(serializeNode(child).replace("\n", "\n  ").trimEnd('\n')).append('\n')
        }
        return sb.toString()
    }

    fun serializeInline(node: OrgNode): String = when (node) {
        is OrgText -> node.text
        is OrgMarkup -> {
            node.marker.toString() + node.content.joinToString("") { serializeInline(it) } + node.marker
        }
        is OrgLink -> {
            val desc = node.description?.joinToString("") { serializeInline(it) }
            if (desc != null) "[[" + node.target + "][" + desc + "]]"
            else "[[" + node.target + "]]"
        }
        is OrgTimestamp -> node.raw
        is OrgLatex -> node.raw
        else -> ""
    }
}
