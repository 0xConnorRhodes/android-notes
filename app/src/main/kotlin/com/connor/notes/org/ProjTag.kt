package com.connor.notes.org

/** Rewrite the phone-capture `proj` heading shorthand into a real org tag.
 *
 *  Connor captures someday projects on the phone by typing the token
 *  `proj` as the first word of a heading title, because typing the
 *  trailing `:proj:` tag on a phone keyboard is cumbersome:
 *
 *  ```
 *  * TODO proj home app garden beds log
 *  ```
 *
 *  On save that must become the canonical org form, so tag searches
 *  (Emacs, the Dev Session Projects space, [hasTag]) find it:
 *
 *  ```
 *  * TODO home app garden beds log :proj:
 *  ```
 *
 *  This is a **text-level, line-based** transform, in the same spirit as
 *  [hasTag]: no AST parse/serialize round trip (the parser is
 *  read-oriented and does not round-trip every construct losslessly).
 *  It is applied at the save choke point (`FileDataSource.write`), never
 *  to the editor buffer while typing, so the caret, the IME composing
 *  span, and the undo stack never see a rewrite.
 *
 *  Grammar — a line is rewritten only when ALL of these hold:
 *  - it is a headline: stars, whitespace, then the title text;
 *  - an optional TODO keyword (`TODO`/`NEXT`/`WAITING`/`SOMEDAY`) comes
 *    first;
 *  - the next token is exactly `proj`, in any case;
 *  - at least one title word follows it (a trailing tag group alone is
 *    not a title, so a half-typed `* TODO proj` is left alone).
 *
 *  The rewrite drops the `proj` token, trims trailing whitespace, and
 *  appends `proj` (lowercase) to the headline's trailing tag group,
 *  creating `:proj:` when there is none and merging into an existing
 *  group (`:work:` → `:work:proj:`). A headline already tagged `proj`
 *  (any case) is never given a second copy.
 *
 *  Never rewritten:
 *  - the full word `project` (ambiguous: "TODO project timeline for the
 *    rollout" is an ordinary task);
 *  - body text, and any line inside a `#+BEGIN_SRC`, `#+BEGIN_EXAMPLE`,
 *    or `#+BEGIN_EXPORT` block;
 *  - non-headline lines of any kind.
 *
 *  The transform is idempotent: normalizing an already-normalized
 *  document returns it unchanged. */
fun normalizeProjPrefix(content: String): String {
    if (content.isEmpty()) return content
    // Fast path: nothing to do unless some line could carry the token.
    // (Keeps the per-keystroke autosave cost at one substring scan for
    // the overwhelming majority of notes.)
    if (!content.contains("proj", ignoreCase = true)) return content

    val lines = content.split('\n')
    var inVerbatimBlock = false
    var changed = false
    val out = ArrayList<String>(lines.size)
    for (line in lines) {
        when {
            inVerbatimBlock -> {
                if (BLOCK_END_RE.containsMatchIn(line)) inVerbatimBlock = false
                out += line
            }
            BLOCK_BEGIN_RE.containsMatchIn(line) -> {
                inVerbatimBlock = true
                out += line
            }
            else -> {
                val rewritten = rewriteProjHeading(line)
                if (rewritten != null) changed = true
                out += rewritten ?: line
            }
        }
    }
    return if (changed) out.joinToString("\n") else content
}

private val BLOCK_BEGIN_RE =
    Regex("^\\s*#\\+BEGIN_(SRC|EXAMPLE|EXPORT)(\\s|:|$)", RegexOption.IGNORE_CASE)
private val BLOCK_END_RE =
    Regex("^\\s*#\\+END_(SRC|EXAMPLE|EXPORT)\\s*$", RegexOption.IGNORE_CASE)
private val HEADLINE_RE = Regex("^(\\*+)(\\s+)(.*)$")
private val TAG_GROUP_RE =
    Regex("(?:^|\\s+):([A-Za-z0-9_@-]+(?::[A-Za-z0-9_@-]+)*):$")

private val TODO_KEYWORDS = setOf("TODO", "NEXT", "WAITING", "SOMEDAY")

/** The rewritten headline, or null when [line] does not match the
 *  shorthand grammar. */
private fun rewriteProjHeading(line: String): String? {
    val hm = HEADLINE_RE.matchEntire(line.trimEnd()) ?: return null
    val stars = hm.groupValues[1]
    val separator = hm.groupValues[2]
    var rest = hm.groupValues[3]

    // Optional TODO keyword, then the proj token. Each must be a whole
    // whitespace-delimited word.
    var keywordPrefix = ""
    val keyword = firstWord(rest)
    if (keyword != null && keyword in TODO_KEYWORDS) {
        keywordPrefix = keyword + " "
        rest = rest.substring(keyword.length).trimStart()
    }
    val token = firstWord(rest) ?: return null
    if (!token.equals("proj", ignoreCase = true)) return null
    var title = rest.substring(token.length).trimStart()
    if (title.isEmpty()) return null // half-typed heading: no title yet

    // Split off an existing trailing tag group, if any.
    var tags: List<String> = emptyList()
    val gm = TAG_GROUP_RE.find(title)
    if (gm != null) {
        tags = gm.groupValues[1].split(':').filter { it.isNotEmpty() }
        title = title.substring(0, gm.range.first).trimEnd()
        if (title.isEmpty()) return null // tags alone are not a title
    }

    val alreadyTagged = tags.any { it.equals("proj", ignoreCase = true) }
    val newTags = if (alreadyTagged) {
        // Canonical lowercase for the proj element, position preserved.
        tags.map { if (it.equals("proj", ignoreCase = true)) "proj" else it }
    } else {
        tags + "proj"
    }
    val tagGroup = newTags.joinToString(":", prefix = " :", postfix = ":")
    return stars + separator + keywordPrefix + title + tagGroup
}

/** The first whitespace-delimited word of [s], or null when [s] is blank. */
private fun firstWord(s: String): String? {
    val t = s.trimStart()
    if (t.isEmpty()) return null
    val end = t.indexOfFirst { it.isWhitespace() }
    return if (end < 0) t else t.substring(0, end)
}
