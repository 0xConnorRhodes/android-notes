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
    private val drawerBeginRe = Regex("^\\s*:(PROPERTIES|CLOCK|LOGBOOK|END):\\s*$", RegexOption.IGNORE_CASE)
    private val footnoteDefRe = Regex("^\\[fn:([^]]+)\\]\\s*(.*)$")
    private val whitespaceRe = Regex("\\s+")

    /** The keyword prologue of a document: `#+KEYWORD:` lines before the
     *  first headline, with their parsed settings and the line the body
     *  starts on. */
    private class Prologue(
        val keywords: List<OrgKeyword>,
        val todoSequences: List<TodoSequence>,
        val startupTokens: List<String>,
        /** 0-based index of the first body line (== lines.size when the
         *  document is all prologue). */
        val bodyStart: Int,
    )

    fun parse(text: String): OrgDocument {
        val raw = NativeLineReader.lines(text)
        val prologue = parsePrologue(raw)
        val todoSettings = todoSettingsFrom(prologue.todoSequences)
        val startup = StartupOptions.parse(prologue.startupTokens)

        // Body from where the prologue stopped. [i] is the 0-based line the
        // body starts on; ParseContext adds it so sourceLine is a file line,
        // not an index into the body slice.
        val i = prologue.bodyStart
        val bodyLines = raw.subList(i, raw.size)
        val sections = parseSections(bodyLines, todoSettings, startup, lineBase = i)

        return OrgDocument(sections, prologue.keywords, todoSettings, startup)
    }

    /** The TODO settings a document's prologue declares — exactly the ones
     *  [parse] folds into [OrgDocument.todoSettings]: the file's `#+TODO:`
     *  sequences, then the built-in TODO | DONE. */
    fun todoSettingsOf(text: String): TodoSettings =
        todoSettingsFrom(parsePrologue(NativeLineReader.lines(text)).todoSequences)

    private fun todoSettingsFrom(sequences: List<TodoSequence>): TodoSettings =
        if (sequences.isEmpty()) TodoSettings.default
        else TodoSettings(sequences + TodoSettings.default.sequences.distinctBy { it.keywords })

    /** Cheap gate for TODO scans: true when some column-0 headline starts
     *  with an active (not-done) keyword under this document's own TODO
     *  settings, i.e. when a full [parse] can have a
     *  [OrgDocument.todoEntries] entry. A line scan; no AST.
     *
     *  Never false for a document that does have such a headline — a miss
     *  would silently drop a task — so it follows [parse]'s headline rule
     *  exactly: the keyword is the first token after the stars, matched
     *  case-insensitively against the file's own `#+TODO:` sequences plus
     *  the default. May be true when [parse] then filters the headline out
     *  (a CLOSED planning line): one wasted parse, never a wrong list.
     *
     *  Why it exists: on the vault this app ships against, 79% of the bytes
     *  are notes with no active TODO headline at all, and full parsing was
     *  98% of the Agenda tab's scan time. */
    fun mayHaveActiveTodo(text: String): Boolean {
        val lines = NativeLineReader.lines(text)
        var settings: TodoSettings? = null
        for (line in lines) {
            if (line.isEmpty() || line[0] != '*') continue
            val rest = headlineRe.matchEntire(line)?.groupValues?.get(2) ?: continue
            // Same first-token rule as parseHeadlineLine (tags sit at the
            // end and never change the first token).
            val first = rest.trim().split(whitespaceRe, limit = 2).getOrNull(0) ?: continue
            val s = settings ?: todoSettingsOf(text).also { settings = it }
            if (s.isTodo(first) && !s.isDone(first)) return true
        }
        return false
    }

    // First pass: collect document-level keywords / settings and figure out
    // where the body begins. Keywords are valid only before the first
    // headline and only if blank-or-keyword separated (we allow them in the
    // prologue run).
    private fun parsePrologue(raw: List<String>): Prologue {
        val keywords = mutableListOf<OrgKeyword>()
        val todoSettingsList = mutableListOf<TodoSequence>()
        val startupTokens = mutableListOf<String>()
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
                    "STARTUP" -> startupTokens += value.split(whitespaceRe).filter { it.isNotBlank() }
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
        return Prologue(keywords, todoSettingsList, startupTokens, i)
    }

    // --- Section / headline parsing ---------------------------------------

    private fun parseSections(
        lines: List<String>,
        todo: TodoSettings,
        startup: StartupOptions,
        lineBase: Int,
    ): List<OrgSection> {
        val result = mutableListOf<OrgSection>()
        val ctx = ParseContext(lines, todo, startup, lineBase)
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
        /** 0-based file line that [lines] index 0 corresponds to. */
        val lineBase: Int,
    ) {
        var i = 0
        fun hasNext(): Boolean = i < lines.size
        fun peek(): String? = lines.getOrNull(i)
        fun next(): String = lines[i++]
        /** 0-based file line of the line [peek] would return. */
        fun here(): Int = lineBase + i
        fun <T : OrgNode> T.at(line: Int): T = apply { sourceLine = line }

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
            val start = here()
            val headline = parseHeadlineLine(hm)
            next()
            // Consume a single blank line after the headline (org convention).
            if (hasNext() && peek()!!.isBlank()) next()
            // Body: collect nodes until a headline of level <= thisLevel.
            var body = parseBody(stopLevel = level)
            val (h2, body2) = liftPlanningAndDrawer(headline, body)
            return OrgSection(h2, body2).at(start)
        }

        /** Parse body nodes until a headline at level <= [stopLevel].
         *  When [stopAtAnyHeadline] is true (the document prologue), stop at
         *  the first headline regardless of level and never recurse into one. */
        private fun parseBody(stopLevel: Int, stopAtAnyHeadline: Boolean = false): List<OrgNode> {
            val nodes = mutableListOf<OrgNode>()
            val para = mutableListOf<String>()
            var paraStart = -1

            fun flushPara() {
                if (para.isNotEmpty()) {
                    nodes += OrgParagraph(OrgInline.parse(para.joinToString("\n"))).at(paraStart)
                    para.clear()
                    paraStart = -1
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
                    nodes += OrgRule().at(here())
                    next()
                    continue
                }
                if (keywordRe.matches(line)) {
                    flushPara()
                    val km = keywordRe.matchEntire(line)!!
                    nodes += OrgKeyword(km.groupValues[1].uppercase(), km.groupValues[2].trim()).at(here())
                    next()
                    continue
                }
                if (commentRe.matches(line)) {
                    flushPara()
                    nodes += OrgComment(line.removePrefix("#")).at(here())
                    next()
                    continue
                }
                if (fixedWidthRe.matches(line)) {
                    flushPara()
                    val fm = fixedWidthRe.matchEntire(line)!!
                    nodes += OrgFixedWidth(fm.groupValues[1]).at(here())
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
                // Default: accumulate paragraph text.
                if (paraStart < 0) paraStart = here()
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
            val start = here()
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
            return OrgBlock(blockType.ifEmpty { "src" }, params, body.toString()).at(start)
        }

        // --- Tables -------------------------------------------------------

        private fun tryParseTable(firstLine: String): OrgTable? {
            if (!tableRowRe.matches(firstLine)) return null
            val start = here()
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
            return OrgTable(rows).at(start)
        }

        // --- Lists --------------------------------------------------------

        private fun tryParseList(firstLine: String): OrgList? {
            val ordered = orderedItemRe.matchEntire(firstLine)
            val unordered = unorderedItemRe.matchEntire(firstLine)
            if (ordered == null && unordered == null) return null
            val start = here()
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
            return OrgList(items, ordered = isOrdered).at(start)
        }

        private fun parseSubBody(lines: List<String>): List<OrgNode> {
            // Parse the de-indented item body with a fresh block-level parser,
            // collecting paragraphs, nested lists, blocks, and tables.
            if (lines.all { it.isBlank() }) return emptyList()
            val sub = ParseContext(lines, todo, startup, lineBase = 0)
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

        private fun tryParseDrawer(firstLine: String): OrgNode? {
            val m = drawerBeginRe.matchEntire(firstLine) ?: return null
            val start = here()
            if (m.groupValues[1].equals("LOGBOOK", ignoreCase = true) || m.groupValues[1].equals("CLOCK", ignoreCase = true)) {
                next()
                val lines = mutableListOf<String>()
                while (hasNext()) {
                    val l = next()
                    if (Regex("^\\s*:END:\\s*$", RegexOption.IGNORE_CASE).matches(l)) break
                    lines += l.trim()
                }
                return OrgLogbook(lines).at(start)
            }
            if (!m.groupValues[1].equals("PROPERTIES", ignoreCase = true)) {
                next()
                while (hasNext()) {
                    val l = next()
                    if (Regex("^\\s*:END:\\s*$", RegexOption.IGNORE_CASE).matches(l)) break
                }
                return OrgPropertyDrawer(emptyList()).at(start)
            }
            next()
            val props = mutableListOf<Pair<String, String>>()
            while (hasNext()) {
                val l = next()
                if (Regex("^\\s*:END:\\s*$", RegexOption.IGNORE_CASE).matches(l)) break
                val pm = Regex("^\\s*:(\\S+):\\s?(.*)$").matchEntire(l)
                if (pm != null) props += pm.groupValues[1] to pm.groupValues[2].trim()
            }
            return OrgPropertyDrawer(props).at(start)
        }

        // --- Footnotes ----------------------------------------------------

        private fun tryParseFootnote(firstLine: String): OrgFootnote? {
            val m = footnoteDefRe.matchEntire(firstLine) ?: return null
            val start = here()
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
            return OrgFootnote(label, listOf(OrgParagraph(OrgInline.parse(bodyLines.joinToString("\n").trim())))).at(start)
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
        var logbook: List<String>? = null
        val remaining = mutableListOf<OrgNode>()

        for (node in body) {
            // Copy SCHEDULED/DEADLINE/CLOSED timestamps onto the headline for
            // agenda/notifications. Do not remove the paragraph from the body:
            // the headline is exactly one source line, and everything after
            // that newline must still render below it.
            if (node is OrgParagraph && scheduled == null && deadline == null && closed == null && propertyDrawer == null) {
                val text = node.toPlainText()
                if (planningRe.containsMatchIn(text)) {
                    for (pm in planningRe.findAll(text)) {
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
                }
            }
            if (node is OrgPropertyDrawer && propertyDrawer == null) {
                propertyDrawer = node
                continue
            }
            if (node is OrgLogbook && logbook == null) {
                logbook = node.lines
                continue
            }
            remaining += node
        }
        val planning = if (scheduled != null || deadline != null || closed != null)
            OrgPlanning(scheduled, deadline, closed) else null
        val newHeadline = headline.copy(planning = planning, propertyDrawer = propertyDrawer, logbook = logbook)
        return newHeadline to remaining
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
