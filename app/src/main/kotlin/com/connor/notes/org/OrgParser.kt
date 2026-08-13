package com.connor.notes.org

/**
 * Recursive-descent Org Mode parser.
 *
 * Operates line-by-line at the block level (headlines, blocks, tables,
 * lists, drawers) and runs an inline parser ([OrgInline]) over the
 * paragraph/list-item/headline-title text to resolve markup, links, and
 * timestamps.
 *
 * This is a read-oriented subset of Org Mode faithful enough to render
 * real org notes and to preserve editor edits (see [OrgSerializer]).
 */
object OrgParser {

    private val headlineRe = Regex("^(\\*+)\\s+(.*)$")
    private val tableRowRe = Regex("^\\|.*\\|\\s*$")
    private val tableSepRe = Regex("^\\|[-+|\\s]+\\|?\\s*$")
    private val orderedItemRe = Regex("^(\\s*)(\\d+|[a-zA-Z])([.)])(\\s+)(.*)$")
    private val unorderedItemRe = Regex("^(\\s*)([-+*])(\\s+)(.*)$")
    private val keywordRe = Regex("^#\\+([A-Z0-9_]+):\\s?(.*)$", RegexOption.IGNORE_CASE)
    private val commentRe = Regex("^#(\\s.*)?$")
    private val fixedWidthRe = Regex("^:\\s(.*)$")
    private val ruleRe = Regex("^\\s*-{5,}\\s*$")
    private val planningRe =
        Regex("(SCHEDULED|DEADLINE|CLOSED):\\s*([<\\[])(.*?)[>\\]]")
    /** A line that *starts* with a planning keyword (optional indent). Used so
     *  a sentence that merely mentions `SCHEDULED:` mid-line is not treated as
     *  a planning line, and so a planning line is not joined with the body
     *  paragraph that follows it. */
    private val planningLineStartRe =
        Regex("^\\s*(SCHEDULED|DEADLINE|CLOSED):")
    private val drawerBeginRe = Regex("^\\s*:(PROPERTIES|CLOCK|LOGBOOK|END):\\s*$", RegexOption.IGNORE_CASE)
    private val footnoteDefRe = Regex("^\\[fn:([^]]+)\\]\\s*(.*)$")

    fun parse(text: String): OrgDocument {
        val raw = NativeLineReader.lines(text)
        val keywords = mutableListOf<OrgKeyword>()
        val todoSettingsList = mutableListOf<TodoSequence>()
        val startupTokens = mutableListOf<String>()

        // First pass: collect document-level keywords / settings and figure out
        // where the body begins. Keywords are valid only before the first
        // headline and only if blank-or-keyword separated (we allow them in the
        // prologue run).
        var i = 0
        // Skip leading blank lines.
        while (i < raw.size && raw[i].isBlank()) i++

        while (i < raw.size) {
            val line = raw[i]
            val m = keywordRe.matchEntire(line)
            if (m != null) {
                val key = m.groupValues[1].uppercase()
                val value = m.groupValues[2].trim()
                keywords += OrgKeyword(key, value)
                when (key) {
                    "TODO", "TYP_TODO" -> parseTodoLine(value)?.let { todoSettingsList += it }
                    "SEQ_TODO" -> parseTodoLine(value)?.let { todoSettingsList += it }
                    "STARTUP" -> startupTokens += value.split(Regex("\\s+")).filter { it.isNotBlank() }
                }
                i++
                continue
            }
            // Comments and blank lines in the prologue are allowed but do not
            // terminate keyword parsing; the first headline does.
            if (headlineRe.containsMatchIn(line) || commentRe.matches(line) || line.isBlank()) {
                if (headlineRe.containsMatchIn(line)) break
                i++
                continue
            }
            // Any other content ends the keyword prologue.
            break
        }

        val todoSettings = if (todoSettingsList.isEmpty()) TodoSettings.default
        else TodoSettings(todoSettingsList + TodoSettings.default.sequences.distinctBy { it.keywords })
        val startup = StartupOptions.parse(startupTokens)

        // Body from where we stopped.
        val bodyLines = raw.subList(i, raw.size)
        val sections = parseSections(bodyLines, todoSettings, startup)

        return OrgDocument(sections, keywords, todoSettings, startup)
    }

    // --- Section / headline parsing ---------------------------------------

    private fun parseSections(
        lines: List<String>,
        todo: TodoSettings,
        startup: StartupOptions,
    ): List<OrgSection> {
        val result = mutableListOf<OrgSection>()
        val ctx = ParseContext(lines, todo, startup)
        // Prologue: everything before the first headline becomes a single
        // null-headline section. parseBodyUntilHeadline never recurses into
        // headlines, so the first `* ` terminates it cleanly.
        val prologue = ctx.parseBodyUntilHeadline()
        if (prologue.isNotEmpty()) result += OrgSection(null, prologue)
        while (ctx.hasNext()) {
            val s = ctx.parseHeadlineSection(parentLevel = 0) ?: break
            result += s
        }
        return result
    }

    private class ParseContext(
        val lines: List<String>,
        val todo: TodoSettings,
        val startup: StartupOptions,
    ) {
        var i = 0
        fun hasNext(): Boolean = i < lines.size
        fun peek(): String? = lines.getOrNull(i)
        fun next(): String = lines[i++]

        /** Parse the document prologue: body nodes up to (not including) the
         *  first headline. Never recurses into headlines. */
        fun parseBodyUntilHeadline(): List<OrgNode> {
            return parseBody(stopLevel = Int.MAX_VALUE, stopAtAnyHeadline = true)
        }

        /** Parse one headline section (current line must be a headline at a
         *  level strictly greater than [parentLevel]) plus its nested
         *  sub-sections. Returns null if not positioned at a suitable headline. */
        fun parseHeadlineSection(parentLevel: Int): OrgSection? {
            while (hasNext() && peek()!!.isBlank()) next()
            val first = peek() ?: return null
            val hm = headlineRe.matchEntire(first) ?: return null
            val level = hm.groupValues[1].length
            if (level <= parentLevel) return null
            val headline = parseHeadlineLine(hm)
            next()
            // Consume a single blank line after the headline (org convention).
            if (hasNext() && peek()!!.isBlank()) next()
            // Body: collect nodes until a headline of level <= thisLevel.
            var body = parseBody(stopLevel = level)
            val (h2, body2) = liftPlanningAndDrawer(headline, body)
            return OrgSection(h2, body2)
        }

        /** Parse body nodes until a headline at level <= [stopLevel].
         *  When [stopAtAnyHeadline] is true (the document prologue), stop at
         *  the first headline regardless of level and never recurse into one. */
        private fun parseBody(stopLevel: Int, stopAtAnyHeadline: Boolean = false): List<OrgNode> {
            val nodes = mutableListOf<OrgNode>()
            val para = mutableListOf<String>()

            fun flushPara() {
                if (para.isNotEmpty()) {
                    nodes += OrgParagraph(OrgInline.parse(para.joinToString("\n")))
                    para.clear()
                }
            }

            while (hasNext()) {
                val line = peek()!!
                val hm = headlineRe.matchEntire(line)
                if (hm != null) {
                    if (stopAtAnyHeadline || hm.groupValues[1].length <= stopLevel) break
                    // Nested headline → recurse into a child section.
                    flushPara()
                    val childLevel = hm.groupValues[1].length
                    val child = parseHeadlineSection(parentLevel = stopLevel)
                    if (child != null) nodes += child
                    continue
                }
                // Blank line ends a paragraph (but we keep parsing).
                if (line.isBlank()) {
                    flushPara()
                    next()
                    continue
                }
                // Block elements:
                val block = tryParseBlock(line)
                if (block != null) {
                    flushPara()
                    nodes += block
                    continue
                }
                val table = tryParseTable(line)
                if (table != null) {
                    flushPara()
                    nodes += table
                    continue
                }
                if (ruleRe.matches(line)) {
                    flushPara()
                    nodes += OrgRule
                    next()
                    continue
                }
                if (keywordRe.matches(line)) {
                    flushPara()
                    val km = keywordRe.matchEntire(line)!!
                    nodes += OrgKeyword(km.groupValues[1].uppercase(), km.groupValues[2].trim())
                    next()
                    continue
                }
                if (commentRe.matches(line)) {
                    flushPara()
                    nodes += OrgComment(line.removePrefix("#"))
                    next()
                    continue
                }
                if (fixedWidthRe.matches(line)) {
                    flushPara()
                    val fm = fixedWidthRe.matchEntire(line)!!
                    nodes += OrgFixedWidth(fm.groupValues[1])
                    next()
                    continue
                }
                val drawer = tryParseDrawer(line)
                if (drawer != null) {
                    flushPara()
                    nodes += drawer
                    continue
                }
                val footnote = tryParseFootnote(line)
                if (footnote != null) {
                    flushPara()
                    nodes += footnote
                    continue
                }
                val list = tryParseList(line)
                if (list != null) {
                    flushPara()
                    nodes += list
                    continue
                }
                // Planning lines (SCHEDULED/DEADLINE/CLOSED) are block-level
                // in org: they sit immediately under the headline and must
                // not be joined with the following body paragraph. If they
                // were, liftPlanningAndDrawer would consume the whole
                // paragraph — timestamps *and* the task description.
                if (planningLineStartRe.containsMatchIn(line) && planningRe.containsMatchIn(line)) {
                    flushPara()
                    nodes += OrgParagraph(OrgInline.parse(line))
                    next()
                    continue
                }
                // Default: accumulate paragraph text.
                para += line
                next()
            }
            flushPara()
            return nodes
        }

        // --- Headline line ------------------------------------------------

        private fun parseHeadlineLine(m: MatchResult): OrgHeadline {
            val stars = m.groupValues[1]
            val level = stars.length
            val rest = m.groupValues[2]
            // Tags: trailing :tag1:tag2: (each tag alnum/_/@, no spaces).
            val (body, tags) = splitTags(rest)
            // Leading TODO keyword.
            val tokens = body.trim().split(Regex("\\s+"), limit = 2)
            var kw: String? = null
            var priority: String? = null
            var titleStr = body.trim()
            val first = tokens.getOrNull(0)
            if (first != null && todo.isValid(first)) {
                kw = first
                titleStr = tokens.getOrNull(1) ?: ""
            }
            // Priority [#A]
            val pm = Regex("^\\[#([A-Z0-9@!])\\]\\s?(.*)").matchEntire(titleStr.trim())
            if (pm != null) {
                priority = pm.groupValues[1]
                titleStr = pm.groupValues[2]
            }
            val commented = titleStr.trim().startsWith("COMMENT ")
            val title = OrgInline.parse(titleStr)
            return OrgHeadline(
                level = level,
                keyword = kw,
                priority = priority,
                title = title,
                tags = tags,
                commented = commented,
            )
        }

        private fun splitTags(rest: String): Pair<String, List<String>> {
            val m = Regex("\\s+:([A-Za-z0-9_@]+(?::[A-Za-z0-9_@]+)*):\\s*$").find(rest)
                ?: return rest to emptyList()
            val tags = m.groupValues[1].split(':').filter { it.isNotBlank() }
            return rest.substring(0, m.range.first).trimEnd() to tags
        }

        // --- Blocks -------------------------------------------------------

        private fun tryParseBlock(firstLine: String): OrgBlock? {
            val begin = Regex("^\\s*#\\+BEGIN_([A-Z0-9_]*)(?::(\\S+))?\\s?(.*)$", RegexOption.IGNORE_CASE)
                .matchEntire(firstLine) ?: return null
            val blockType = begin.groupValues[1].lowercase()
            val lang = begin.groupValues[2]
            val rest = begin.groupValues[3]
            val params = if (lang.isNotBlank()) "$lang $rest".trim() else rest.trim()
            next() // consume begin
            val body = StringBuilder()
            val endRe = Regex("^\\s*#\\+END_${Regex.escape(blockType.uppercase())}\\s*$", RegexOption.IGNORE_CASE)
            // fallback: any #+END_
            val endReAny = Regex("^\\s*#\\+END_[A-Z0-9_]*\\s*$", RegexOption.IGNORE_CASE)
            while (hasNext()) {
                val l = peek()!!
                if (endRe.matches(l) || endReAny.matches(l)) {
                    next()
                    break
                }
                if (body.isNotEmpty()) body.append('\n')
                body.append(l)
                next()
            }
            return OrgBlock(blockType.ifEmpty { "src" }, params, body.toString())
        }

        // --- Tables -------------------------------------------------------

        private fun tryParseTable(firstLine: String): OrgTable? {
            if (!tableRowRe.matches(firstLine)) return null
            val rows = mutableListOf<OrgTableRow>()
            while (hasNext()) {
                val line = peek()!!
                if (!tableRowRe.matches(line)) break
                if (tableSepRe.matches(line)) {
                    rows += OrgTableRow(emptyList(), isSeparator = true)
                } else {
                    val inner = line.trim().trim('|').trim()
                    val cells = inner.split(Regex("(?<!\\\\)\\|")).map { cell ->
                        OrgInline.parse(cell.trim())
                    }
                    rows += OrgTableRow(cells)
                }
                next()
            }
            return OrgTable(rows)
        }

        // --- Lists --------------------------------------------------------

        private fun tryParseList(firstLine: String): OrgList? {
            val ordered = orderedItemRe.matchEntire(firstLine)
            val unordered = unorderedItemRe.matchEntire(firstLine)
            if (ordered == null && unordered == null) return null
            // Reject the ambiguous `* ` bullet inside the body if it could be a
            // headline — but headlineRe is checked first in parseBody, so any
            // `* ` reaching here with leading indentation is a list.
            val isOrdered = ordered != null
            val baseIndent = (if (isOrdered) ordered!! else unordered!!).groupValues[1].length
            val items = mutableListOf<OrgListItem>()
            while (hasNext()) {
                val line = peek()!!
                // A headline ("* Foo") always ends the list. `*` is also a valid
                // org list bullet, so without this guard unorderedItemRe below
                // would swallow a level-1 headline following a list item (e.g.
                // "- \n\n* Daily Log" eats the Daily Log heading as a bullet).
                if (headlineRe.matches(line)) break
                if (line.isBlank()) {
                    // Peek ahead: if next non-blank is still a list item at any
                    // indent, this blank is within the list; else end list.
                    val saved = i
                    next()
                    var sawListAhead = false
                    while (hasNext() && peek()!!.isBlank()) next()
                    val ahead = peek()
                    if (ahead != null && !headlineRe.matches(ahead) &&
                        (orderedItemRe.matches(ahead) || unorderedItemRe.matches(ahead))) {
                        sawListAhead = true
                    }
                    i = saved + 1
                    if (!sawListAhead) break
                    continue
                }
                val o = orderedItemRe.matchEntire(line)
                val u = unorderedItemRe.matchEntire(line)
                val m = o ?: u ?: break
                val indent = m.groupValues[1].length
                if (indent < baseIndent) break
                // Only items at exactly baseIndent are "top-level" for this list;
                // deeper-indented items become this item's body.
                if (indent > baseIndent) break
                next()
                val bullet = if (o != null) m.groupValues[2] + m.groupValues[3] else m.groupValues[2]
                val counter = if (o != null) m.groupValues[2] else null
                val afterBullet = m.groupValues[if (o != null) 5 else 4]
                val (checkbox, rest) = parseCheckbox(afterBullet)
                val (tag, contentStr) = splitDescriptionTag(rest)
                val firstLineContent = OrgInline.parse(contentStr)
                // Gather indented body lines (indent > baseIndent) as the item body.
                val bodyLines = mutableListOf<String>()
                while (hasNext()) {
                    val bl = peek()!!
                    if (bl.isBlank()) {
                        bodyLines += bl
                        next()
                        continue
                    }
                    val ind = leadingSpaces(bl)
                    if (ind > baseIndent) {
                        bodyLines += bl
                        next()
                    } else break
                }
                // Trim trailing blanks.
                while (bodyLines.isNotEmpty() && bodyLines.last().isBlank()) bodyLines.removeAt(bodyLines.size - 1)
                val bodyNodes = parseSubBody(bodyLines.map { it.substring(minOf(it.length, baseIndent + 2)) })
                items += OrgListItem(
                    bullet = bullet,
                    counter = counter,
                    checkbox = checkbox,
                    content = firstLineContent,
                    body = bodyNodes,
                    tag = tag,
                )
            }
            return OrgList(items, ordered = isOrdered)
        }

        private fun parseSubBody(lines: List<String>): List<OrgNode> {
            // Parse the de-indented item body with a fresh block-level parser,
            // collecting paragraphs, nested lists, blocks, and tables.
            if (lines.all { it.isBlank() }) return emptyList()
            val sub = ParseContext(lines, todo, startup)
            return sub.parseBody(stopLevel = Int.MAX_VALUE)
        }

        private fun leadingSpaces(s: String): Int {
            var c = 0
            while (c < s.length && s[c] == ' ') c++
            return c
        }

        private fun parseCheckbox(s: String): Pair<CheckboxState?, String> {
            val m = Regex("^\\[([ Xx-])]\\s?(.*)").matchEntire(s.trimStart())
                ?: return null to s
            val state = when (m.groupValues[1]) {
                " ", "" -> CheckboxState.off
                "-", "\\" -> CheckboxState.started
                "X", "x" -> CheckboxState.done
                else -> null
            }
            return state to m.groupValues[2]
        }

        private fun splitDescriptionTag(s: String): Pair<String?, String> {
            val m = Regex("^(.*?)\\s::\\s(.*)$").matchEntire(s)
                ?: return null to s
            return m.groupValues[1] to m.groupValues[2]
        }

        // --- Drawers ------------------------------------------------------

        private fun tryParseDrawer(firstLine: String): OrgPropertyDrawer? {
            val m = drawerBeginRe.matchEntire(firstLine) ?: return null
            if (!m.groupValues[1].equals("PROPERTIES", ignoreCase = true)) {
                // CLOCK/LOGBOOK drawers: consume until :END: and drop (not rendered).
                next()
                while (hasNext()) {
                    val l = next()
                    if (Regex("^\\s*:END:\\s*$", RegexOption.IGNORE_CASE).matches(l)) break
                }
                return OrgPropertyDrawer(emptyList())
            }
            next()
            val props = mutableListOf<Pair<String, String>>()
            while (hasNext()) {
                val l = next()
                if (Regex("^\\s*:END:\\s*$", RegexOption.IGNORE_CASE).matches(l)) break
                val pm = Regex("^\\s*:(\\S+):\\s?(.*)$").matchEntire(l)
                if (pm != null) props += pm.groupValues[1] to pm.groupValues[2].trim()
            }
            return OrgPropertyDrawer(props)
        }

        // --- Footnotes ----------------------------------------------------

        private fun tryParseFootnote(firstLine: String): OrgFootnote? {
            val m = footnoteDefRe.matchEntire(firstLine) ?: return null
            val label = m.groupValues[1]
            val firstContent = m.groupValues[2]
            val bodyLines = mutableListOf(firstContent)
            next()
            // Continuation: indented lines belong to the footnote.
            while (hasNext()) {
                val l = peek()!!
                if (l.isBlank() || l.startsWith(" ") || l.startsWith("\t")) {
                    if (l.isBlank()) {
                        // Could be end; peek ahead.
                        val saved = i
                        next()
                        val ahead = peek()
                        if (ahead != null && (ahead.startsWith(" ") || ahead.startsWith("\t"))) {
                            bodyLines += l
                            continue
                        }
                        i = saved
                        break
                    }
                    bodyLines += l
                    next()
                } else break
            }
            return OrgFootnote(label, listOf(OrgParagraph(OrgInline.parse(bodyLines.joinToString("\n").trim()))))
        }
    }

    // --- Planning + property drawer lifting --------------------------------

    private fun liftPlanningAndDrawer(
        headline: OrgHeadline,
        body: List<OrgNode>,
    ): Pair<OrgHeadline, List<OrgNode>> {
        var scheduled: OrgTimestamp? = null
        var deadline: OrgTimestamp? = null
        var closed: OrgTimestamp? = null
        var propertyDrawer: OrgPropertyDrawer? = null
        val remaining = mutableListOf<OrgNode>()

        // Org convention: planning lines, then the property drawer, then
        // body. Stay in this "leading" zone until we hit real content so
        // consecutive planning paragraphs (SCHEDULED on one line, DEADLINE
        // on the next) are all lifted rather than the second becoming body.
        var lifting = true
        for (node in body) {
            // A planning line is a body paragraph whose *leading* lines match
            // SCHEDULED/DEADLINE/CLOSED + a bracketed timestamp. The inline
            // parser splits the timestamp into its own node, so we rebuild the
            // paragraph's plain text ([OrgNode.toPlainText]) to test against
            // [planningRe] rather than requiring a single OrgText node.
            //
            // Only the leading planning lines are consumed. Anything after
            // them in the same paragraph (the usual case: no blank line
            // between `SCHEDULED: <…>` and the task description) stays in
            // the body — otherwise the description vanishes from the view.
            if (lifting && node is OrgParagraph) {
                val (planningText, restText) = splitLeadingPlanning(node.toPlainText())
                if (planningText != null) {
                    for (pm in planningRe.findAll(planningText)) {
                        val which = pm.groupValues[1]
                        val open = pm.groupValues[2]
                        val close = if (open == "<") ">" else "]"
                        val ts = OrgInline.parseTimestamp(open + pm.groupValues[3] + close)
                        when (which) {
                            "SCHEDULED" -> scheduled = ts
                            "DEADLINE" -> deadline = ts
                            "CLOSED" -> closed = ts
                        }
                    }
                    if (restText != null) {
                        remaining += OrgParagraph(OrgInline.parse(restText))
                        lifting = false
                    }
                    continue
                }
            }
            if (lifting && node is OrgPropertyDrawer && propertyDrawer == null) {
                propertyDrawer = node
                continue
            }
            lifting = false
            remaining += node
        }
        val planning = if (scheduled != null || deadline != null || closed != null)
            OrgPlanning(scheduled, deadline, closed) else null
        val newHeadline = headline.copy(planning = planning, propertyDrawer = propertyDrawer)
        return newHeadline to remaining
    }

    /** Split a paragraph into leading planning lines and any leftover body.
     *  Returns `(planningText, restText)` — either side may be null. A line
     *  counts as planning only if it *starts* with a planning keyword and
     *  contains a bracketed timestamp (so "the case was CLOSED: <…>" mid-
     *  sentence is not lifted). */
    private fun splitLeadingPlanning(text: String): Pair<String?, String?> {
        val lines = text.split('\n')
        val planning = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (!planningLineStartRe.containsMatchIn(line) || !planningRe.containsMatchIn(line)) break
            planning += line
            i++
        }
        if (planning.isEmpty()) return null to null
        val rest = lines.drop(i).joinToString("\n").trimStart { it == '\n' || it == '\r' }
        return planning.joinToString("\n") to rest.takeIf { it.isNotBlank() }
    }

    // --- #+TODO line parsing ----------------------------------------------

    private fun parseTodoLine(value: String): TodoSequence? {
        val (before, after) = value.split("|").let {
            (it.getOrNull(0) ?: value) to (it.getOrNull(1) ?: "")
        }
        val todo = before.split(Regex("\\s+")).filter { it.isNotBlank() }
        val done = after.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (todo.isEmpty() && done.isEmpty()) return null
        return TodoSequence(todo, done)
    }
}
