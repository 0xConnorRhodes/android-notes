package com.connor.notes.org

/**
 * The Org Mode AST.
 *
 * This mirrors the node hierarchy of upstream `the upstream Flutter package`
 * (github.com/amake/the upstream Flutter package) — the Dart package the Flutter the original app uses
 * for parsing and rendering. There is no Kotlin/Compose equivalent, so this
 * is a from-scratch recursive-descent parser plus a Compose renderer.
 *
 * The AST is intentionally a faithful (read-oriented) subset of Org Mode:
 * headlines, sections, paragraphs, markup (bold/italic/underline/strike/verbatim/code),
 * links, timestamps, lists (ordered/unordered, checkboxes), source/example/quote/center/verse
 * blocks, tables, horizontal rules, keyword lines, property drawers, planning lines,
 * comments, fixed-width lines, and footnote definitions. Enough to render real org
 * notes readably and to round-trip editor edits.
 */
sealed class OrgNode {
    /** All child nodes (for traversal, visibility, stats). */
    open val children: List<OrgNode> get() = emptyList()

    /**
     * 0-based source line where this node begins, assigned by [OrgParser].
     * `-1` when unknown (a node built outside the parser). Not serialized;
     * rebuilt ancestors copy it so a checkbox/TODO edit doesn't forget where
     * the block sat in the file. Used to keep edit/view scroll aligned.
     */
    var sourceLine: Int = -1
}

/** Root document. */
class OrgDocument(
    val sections: List<OrgSection>,
    /** #+KEYWORD: value lines (in-order, including #+TITLE etc.). */
    val keywords: List<OrgKeyword> = emptyList(),
    /** Parsed `#+TODO:` / `#+TYP_TODO:` settings, folded into [todoSettings]. */
    val todoSettings: TodoSettings = TodoSettings.default,
    /** Parsed `#+STARTUP:` options. */
    val startup: StartupOptions = StartupOptions(),
    /** Headline levels begin at 1. Inline-task depth is deeper. */
) : OrgNode() {
    override val children: List<OrgNode> get() = sections
    /** Convenience: all headlines, depth-first. */
    val headlines: List<OrgHeadline> get() = sections.flatMap { it.allHeadlines }
    /** First #+TITLE: value, else nil. */
    val title: String?
        get() = keywords.firstOrNull { it.key.equals("TITLE", ignoreCase = true) }?.value
}

/** A section = optional headline + its body. The root sections of a document
 *  have headline==null (the prologue before the first `* `). */
class OrgSection(
    val headline: OrgHeadline?,
    /** Body content between this headline's title and the next sibling headline. */
    val body: List<OrgNode>,
) : OrgNode() {
    /** Child sections nested under this one (depth-1 subheadings). */
    val childrenSections: List<OrgSection>
        get() = body.filterIsInstance<OrgSection>()

    val allHeadlines: List<OrgHeadline>
        get() = listOfNotNull(headline) + childrenSections.flatMap { it.allHeadlines }
    override val children: List<OrgNode>
        get() = listOfNotNull(headline) + body
}

/** `* TODO Headline title    :tag1:tag2:` */
data class OrgHeadline(
    val level: Int,
    val keyword: String? = null,
    val priority: String? = null,
    val title: List<OrgNode>, // inline nodes (text, markup, links, …)
    val tags: List<String> = emptyList(),
    var visibility: Visibility = Visibility.unchanged,
    /** `ARCHIVE` / `COMMENT` folded keyword state etc. */
    val commented: Boolean = false,
    /** Planning line (SCHEDULED/DEADLINE/CLOSED) directly under the headline, if any. */
    val planning: OrgPlanning? = null,
    /** Property drawer, if present. */
    val propertyDrawer: OrgPropertyDrawer? = null,
    /** LOGBOOK drawer CLOCK lines (raw, in file order), if present. */
    val logbook: List<String>? = null,
) : OrgNode() {
    override val children: List<OrgNode>
        get() = title + listOfNotNull(planning, propertyDrawer)
}

/** Visibility (fold) state of a headline. Mirrors the upstream Flutter package's
 *  `OrgVisibilityState` (lib/src/folding.dart), which is what the Flutter
 *  the original's `the upstream Flutter package` package uses to drive folding:
 *  - [folded]   — only this headline (org "overview")
 *  - [contents] — this headline + all descendant headlines (no body text)
 *  - [children] — headline + body + direct child sections
 *  - [subtree]  — headline + body + entire subtree expanded
 *  - [hidden]   — not shown at all (sparse-tree filtering)
 *  - [unchanged] — sentinel for "not yet initialized" by applyDefaultVisibility. */
enum class Visibility { folded, contents, children, subtree, hidden, unchanged }

/** `[2024-01-02 Wed]` and ranges/repeats/active-ness. */
data class OrgTimestamp(
    val isActive: Boolean,
    val year: Int, val month: Int, val day: Int,
    val dayName: String? = null,
    val hour: Int? = null, val minute: Int? = null,
    val end: OrgTimestamp? = null,
    val repeater: String? = null,
    val warning: String? = null,
    val raw: String,
) : OrgNode()

/** A SCHEDULED/DEADLINE/CLOSED line. */
data class OrgPlanning(
    val scheduled: OrgTimestamp? = null,
    val deadline: OrgTimestamp? = null,
    val closed: OrgTimestamp? = null,
) : OrgNode()

/** A property drawer `:PROPERTIES: ... :END:`. */
class OrgPropertyDrawer(val properties: List<Pair<String, String>>) : OrgNode()

/** A `:LOGBOOK:` drawer: raw lines (CLOCK entries) between :LOGBOOK: and :END:. */
class OrgLogbook(val lines: List<String>) : OrgNode()

/** A paragraph of inline content. */
class OrgParagraph(val content: List<OrgNode>) : OrgNode() {
    override val children get() = content
}

/** Plain text run. */
class OrgText(val text: String) : OrgNode()

/** `*bold*`, `/italic/`, `_underline_`, `=verbatim=`, `~code~`, `+strike+`. */
class OrgMarkup(val marker: Char, val content: List<OrgNode>) : OrgNode() {
    override val children get() = content
}

/** `[[target][description]]` or `[[target]]`. target may be a URL, `file:…`,
 *  `id:…`, a `#custom-id`, a `(* Headline)` fuzzy link, or bare. */
class OrgLink(
    val target: String,
    val description: List<OrgNode>?, // null => render the target itself
    val isImage: Boolean = false, // heuristic: file ending in image ext, or http(s) image
) : OrgNode()

/** Horizontal rule: a line of 5+ dashes. A class (not a singleton) so each
 *  rule can carry its own [sourceLine]. */
class OrgRule : OrgNode()

/** Keyword line `#+KEY: value`. */
class OrgKeyword(val key: String, val value: String) : OrgNode()

/** A line beginning with `# ` (a comment). */
class OrgComment(val text: String) : OrgNode()

/** A line beginning with `: ` (fixed-width / verbatim). */
class OrgFixedWidth(val text: String) : OrgNode()

/** Greater / lesser blocks: src, example, quote, center, verse, export, comment, … */
class OrgBlock(
    val blockType: String, // lower-case: "src", "example", "quote", …
    val parameters: String, // language for src, switches etc.
    val body: String, // raw body text (preserved verbatim)
) : OrgNode()

/** An org table. [rows] are the data rows; separators are the lines of `|-`. */
class OrgTable(val rows: List<OrgTableRow>) : OrgNode()
class OrgTableRow(val cells: List<List<OrgNode>>, val isSeparator: Boolean = false) : OrgNode()

/** A list (bullet `-`/`+`/`*` or `1.`/`1)`). */
class OrgList(val items: List<OrgListItem>, val ordered: Boolean) : OrgNode() {
    override val children get() = items
}

/** One list item. [content] is the first line; [body] are indented child nodes. */
class OrgListItem(
    val bullet: String,
    val counter: String?, // for ordered: "1", "a", etc.
    val checkbox: CheckboxState?, // [ ] / [-] / [X] / none
    val content: List<OrgNode>,
    val body: List<OrgNode>,
    val tag: String?, // for description lists `term :: rest`
) : OrgNode() {
    override val children get() = content + body
}

enum class CheckboxState { off, started, done }

/** A footnote definition `[fn:name] body…`. */
class OrgFootnote(val label: String, val body: List<OrgNode>) : OrgNode()

/** Latex fragment `$...$` / `$$...$$` / `\(…\)` — rendered as verbatim text. */
class OrgLatex(val raw: String, val display: Boolean) : OrgNode()

// ---------------------------------------------------------------------------
// TODO keyword settings (from #+TODO: / #+TYP_TODO: lines)
// ---------------------------------------------------------------------------

/** A todo-sequence: states before `|` are "needs action", after are "done". */
data class TodoSequence(
    val keywords: List<String>,
    val doneKeywords: List<String>,
) {
    fun isDone(kw: String) = doneKeywords.any { it.equals(kw, ignoreCase = true) }
    fun isTodo(kw: String) = keywords.any { it.equals(kw, ignoreCase = true) }
    fun isValid(kw: String) = isTodo(kw) || isDone(kw)
}

data class TodoSettings(val sequences: List<TodoSequence>) {
    val allTodo: List<String> get() = sequences.flatMap { it.keywords }
    val allDone: List<String> get() = sequences.flatMap { it.doneKeywords }
    fun isValid(kw: String): Boolean = sequences.any { it.isValid(kw) }
    fun isDone(kw: String): Boolean = sequences.any { it.isDone(kw) }
    fun isTodo(kw: String): Boolean = sequences.any { it.isTodo(kw) }

    /** Cycle a keyword forward. null => no keyword yet. */
    fun cycle(kw: String?): String? {
        val todo = allTodo
        val done = allDone
        if (kw == null) return todo.firstOrNull()
        val ti = todo.indexOfFirst { it.equals(kw, true) }
        if (ti >= 0) return if (ti + 1 < todo.size) todo[ti + 1] else done.firstOrNull()
        if (done.any { it.equals(kw, true) }) return null // cycle back to nothing
        return todo.firstOrNull()
    }

    companion object {
        val default = TodoSettings(listOf(TodoSequence(listOf("TODO"), listOf("DONE"))))
    }
}

// ---------------------------------------------------------------------------
// #+STARTUP options
// ---------------------------------------------------------------------------

data class StartupOptions(
    val overview: Boolean = false,
    val content: Boolean = false,
    val showAll: Boolean = false,
    val showEverything: Boolean = false,
    val hideBlocks: Boolean = false,
    val noHideDrawers: Boolean = false,
    val hideStars: Boolean = false,
    val entitiesPretty: Boolean = false,
    val num: Boolean = true,
) {
    companion object {
        fun parse(tokens: List<String>): StartupOptions {
            val o = StartupOptions()
            var s = o
            for (t in tokens) {
                when (t.lowercase()) {
                    "overview" -> s = s.copy(overview = true)
                    "content" -> s = s.copy(content = true)
                    "showall" -> s = s.copy(showAll = true)
                    "showeverything" -> s = s.copy(showEverything = true)
                    "hideblocks" -> s = s.copy(hideBlocks = true)
                    "nohidedrawers" -> s = s.copy(noHideDrawers = true)
                    "hidestars" -> s = s.copy(hideStars = true)
                    "entitiespretty" -> s = s.copy(entitiesPretty = true)
                    "entitiesplain" -> s = s.copy(entitiesPretty = false)
                    "num" -> s = s.copy(num = true)
                    "nonum" -> s = s.copy(num = false)
                }
            }
            return s
        }
    }
}
