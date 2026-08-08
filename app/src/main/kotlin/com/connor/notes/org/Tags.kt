package com.connor.notes.org

/** True if the org [content] carries [tag].
 *
 *  Checks both document-level `#+FILETAGS:` and per-headline trailing tag
 *  groups (`* headline :tag1:tag2:`).
 *
 *  This is a **text-level** scan rather than a parse through [OrgParser]:
 *  the parser's headline-tag regex rejects `-` (it only allows
 *  `[A-Za-z0-9_@]`), but real-world tags like `mobile-capture` use hyphens.
 *  Scanning raw text is permissive of hyphens, faster (no AST), and catches
 *  everything the parser would plus hyphenated tags. Used by the
 *  mobile-capture target picker. */
fun hasTag(content: String, tag: String): Boolean {
    val t = tag.trim().trim(':')
    if (t.isEmpty()) return false

    // A single org tag token, permissively including `-` (the parser proper
    // forbids it, but capture tags use it).
    val tagChar = "[A-Za-z0-9_@-]"
    val tagGroupRe = Regex("(?:^|\\s):($tagChar+(?::$tagChar+)*):\\s*$")
    val filetagsRe = Regex("^#\\+FILETAGS:\\s*(.*)$", RegexOption.IGNORE_CASE)
    val headlineRe = Regex("^\\*+\\s")

    for (line in content.lineSequence()) {
        // Document-level tags: #+FILETAGS: :a:b:  (value split on ':')
        val fm = filetagsRe.matchEntire(line)
        if (fm != null) {
            val tags = fm.groupValues[1].split(':').map { it.trim() }.filter { it.isNotEmpty() }
            if (tags.any { it.equals(t, ignoreCase = true) }) return true
            continue
        }
        // Headline trailing tag group — only headlines carry tags in org.
        if (!headlineRe.containsMatchIn(line)) continue
        val gm = tagGroupRe.find(line) ?: continue
        val tags = gm.groupValues[1].split(':').filter { it.isNotEmpty() }
        if (tags.any { it.equals(t, ignoreCase = true) }) return true
    }
    return false
}
