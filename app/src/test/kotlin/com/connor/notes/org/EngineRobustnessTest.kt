package com.connor.notes.org

import org.junit.Assert.assertTrue
import org.junit.Test

/** Robustness tests for the Org engine along the exact path a "tap a note"
 *  takes: `OrgParser.parse → applyDefaultVisibility → analyze`. The home/list
 *  + document screens depend on these never throwing on real-world notes — a
 *  single uncaught exception here used to crash the app on open. Each corpus
 *  entry is run through the full pipeline and asserted crash-free, with a few
 *  structural spot-checks.
 *
 *  Run on the build machine: `./gradlew :app:test`. */
class EngineRobustnessTest {

    /** Mirror what DocumentViewModel.load + the renderer pre-flight do. */
    private fun openLike(text: String): OrgDocument {
        val doc = OrgParser.parse(text)
        applyDefaultVisibility(doc)
        analyze(doc) // must not throw — the renderer's chips/analysis read this
        // Walk every node (what analyze + flatten do); never throw.
        walk(doc) { /* visit all */ }
        return doc
    }

    @Test
    fun emptyAndTrivialInputsDoNotThrow() {
        listOf("", "   \n  \t\n", "\n\n\n").forEach { openLike(it) }
    }

    @Test
    fun realWorldConstructsDoNotThrow() {
        val corpus = listOf(
            // Headlines: TODO, priority, tags.
            "* TODO [#A] A task    :work:urgent:",
            "* DONE Finished",
            "** nested",
            "*** deeper",
            "******* very deep",
            // Planning + property drawer.
            "* Meeting\nSCHEDULED: <2024-01-02 Tue 10:00>\nDEADLINE: <2024-01-03 Wed>\n:PROPERTIES:\n:ID: abc\n:END:",
            // Lists: ordered/unordered, checkboxes, cookies, description tags.
            "- [ ] one\n- [-] two\n- [X] three [0/0]",
            "1. first\n2. second\n3) third",
            "- term :: definition body",
            "- [ ] parent\n  - [x] child",
            // Blocks.
            "#+BEGIN_SRC python\nprint('hi')\n#+END_SRC",
            "#+BEGIN_EXAMPLE\nraw\n#+END_EXAMPLE",
            "#+BEGIN_QUOTE\na quote\n#+END_QUOTE",
            "#+BEGIN_VERSE\npoem\n#+END_VERSE",
            "#+BEGIN_CENTER\ncentered\n#+END_CENTER",
            "#+BEGIN_COMMENT\ninvisible\n#+END_COMMENT",
            // Table with separator.
            "| a | b |\n|---|---|\n| 1 | 2 |",
            "| only | one | row |",
            // Inline: markup, links, timestamps, latex.
            "*bold* /italic/ _under_ +strike+ =verbatim= ~code~",
            "[[https://example.com][link]] and [[file:./other.org]] and bare https://x.org",
            "[[file:img.png]] image link",
            "<2024-01-02 Tue 09:00>--<2024-01-02 Tue 10:00>",
            "[2024-01-02 Tue] inactive with +1w repeater",
            "inline latex \$x^2\$ and display \$\$\\int x\$\$",
            // Citation-style links (renderer special-cases these).
            "[[cite:@smith2020]] and [cite:see;@jones]",
            // Footnote + fixed-width + comment.
            "[fn:1] a footnote body",
            ": fixed width verbatim line",
            "# a comment line",
            "#+TITLE: Hello\n#+TODO: TODO(t) NEXT(n) | DONE(d)\n#+STARTUP: overview",
            // Rule.
            "-----",
            // Malformed / unclosed emphasis must not crash.
            "*bold without close",
            "[[unclosed link",
            "<2024-01 not a timestamp",
            // Unicode + emoji + very long line.
            "* 中文标题 — café ☕ " + "x".repeat(2000),
            // Trailing whitespace / CRLF.
            "* Headed\r\nbody line\r\n",
        )
        corpus.forEach { openLike(it) }
    }

    @Test
    fun inlineParserIsCrashFreeOnTrickyFragments() {
        val fragments = listOf(
            "", "plain", "*a*", "*a", "[[", "[[x]", "[[x][y]]",
            "https://x.org", "id:abc", "file:./a.org",
            "\$", "\$\$", "\$x\$", "<2024-01-01>", "[2024-01-01]",
            "[cite:@k]", "a=b", "*_*_*_*", "   ",
        )
        fragments.forEach { f ->
            // The renderer re-derives inline annotations from these nodes.
            val nodes = OrgInline.parse(f)
            nodes.forEach { runCatching { it.toPlainText() } }
        }
    }

    @Test
    fun analyzeReflectsDocumentContents() {
        // "NEXT" is only a keyword when the doc declares it: the parser's
        // default sequence is TODO|DONE, so without the #+TODO: line the
        // "** NEXT" headline parses as a plain title (this test asserted
        // NEXT unconditionally before and could never pass).
        val doc = openLike(
            "#+TODO: TODO NEXT | DONE\n" +
                "* TODO [#A] Work on X    :urgent:\n" +
                "** NEXT nested\n" +
                "[[https://img.example.com/a.png]]\n"
        )
        val a = analyze(doc)
        assertTrue("keywords include TODO/NEXT", setOf("TODO", "NEXT").all { it in a.keywords })
        assertTrue("urgent tag present", "urgent" in a.tags)
        assertTrue("priority A present", "A" in a.priorities)
        assertTrue("remote image detected", a.hasRemoteImages)
    }
}
