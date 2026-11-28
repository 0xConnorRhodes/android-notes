package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Agenda scan's cheap gate ([OrgParser.mayHaveActiveTodo]) against the
 *  full parser it stands in for. The one property that must never break:
 *  the gate is never false for a document the full parse would list (a
 *  miss silently drops a task). False positives only cost one parse. */
class TodoScanGateTest {

    private fun listed(text: String) = OrgParser.parse(text).todoEntries("n.org", text).isNotEmpty()

    private fun check(text: String, expectGate: Boolean) {
        val full = listed(text)
        if (full) assertTrue("gate must be true when the full parse lists a task", OrgParser.mayHaveActiveTodo(text))
        assertEquals("gate for:\n$text", expectGate, OrgParser.mayHaveActiveTodo(text))
    }

    @Test
    fun plainTodoAndDone() {
        check("* TODO buy milk\n", true)
        check("* DONE bought milk\n", false)
        // The parser matches keywords case-insensitively; so must the gate.
        check("* todo buy milk\n", true)
        check("* Todo buy milk\n", true)
        check("* Plain heading\n", false)
        check("no headlines at all, just text\n", false)
        check("", false)
    }

    @Test
    fun keywordIsTheFirstTokenAfterTheStars() {
        check("* TODO [#A] prioritised\n", true)
        check("* TODO with tags   :home:errand:\n", true)
        check("* TODO\n", true)                      // "(no title)" is still an entry
        // A priority BEFORE the keyword makes the first token "[#A]", which
        // is no keyword — for the parser and the gate alike.
        check("* [#A] TODO prioritised\n", false)
        check("* COMMENT TODO commented out\n", false)
    }

    @Test
    fun customTodoSequences() {
        check("#+TODO: NEXT | CANCELLED\n* NEXT do it\n", true)
        check("#+TODO: NEXT | CANCELLED\n* CANCELLED never mind\n", false)
        // The built-in TODO | DONE is always appended to the file's own
        // sequences, so plain TODO still counts in a file with #+TODO:.
        check("#+TODO: NEXT | CANCELLED\n* TODO plain still counts\n", true)
        check("#+TYP_TODO: WAIT | DONE\n* WAIT waiting\n", true)
        check("#+SEQ_TODO: READ | DONE\n* READ reading\n", true)
    }

    @Test
    fun settingsComeOnlyFromThePrologue() {
        // Comments and blank lines may precede #+TODO: ...
        check("# a comment\n\n#+TODO: NEXT | DONE\n* NEXT do it\n", true)
        // ... but a #+TODO: after the first headline is an ordinary
        // keyword line, not a setting: NEXT is not a keyword here.
        check("* First\n#+TODO: NEXT | DONE\n* NEXT not a keyword\n", false)
        // Nor after any other body content.
        check("Some text\n#+TODO: NEXT | DONE\n* NEXT not a keyword\n", false)
    }

    @Test
    fun onlyColumnZeroStarsAreHeadlines() {
        check("* TODO real\n  * TODO indented, a list bullet\n", true)
        check("- item\n  * TODO indented, a list bullet\n", false)
        check("\\* TODO escaped star is text\n", false)
    }

    @Test
    fun crlfAndLoneCr() {
        check("* TODO crlf\r\nbody\r\n", true)
        check("* DONE crlf\r\n", false)
        check("* TODO lone cr\rbody\r", true)
    }

    @Test
    fun closedActiveTodoIsAnAcceptedFalsePositive() {
        // The full parse filters a CLOSED headline; the gate only promises
        // "can have an entry", so this costs one parse and nothing else.
        check("* TODO closed already\nCLOSED: [2024-01-01 Mon]\n", true)
    }

    @Test
    fun gateAgreesWithTheParserOnEveryHeadlineOfMixedDocuments() {
        val text = """
            #+TITLE: Mixed
            #+TODO: NEXT | DONE CANCELLED

            * NEXT one
            * DONE two
            ** TODO nested three
            * CANCELLED four
            *** todo deeper five
            - a list
              * TODO a bullet, not a headline
            #+BEGIN_EXAMPLE
            * TODO inside a block, not a headline
            #+END_EXAMPLE
        """.trimIndent()
        assertTrue(listed(text))
        assertTrue(OrgParser.mayHaveActiveTodo(text))
        // The gate's keyword settings are the parser's own.
        assertEquals(OrgParser.parse(text).todoSettings, OrgParser.todoSettingsOf(text))
        assertEquals(listOf("NEXT"), OrgParser.todoSettingsOf(text).allTodo.dropLast(1))
        // Every active keyword removed -> nothing to list, gate included.
        // (The example block's `* TODO` line stays: it is a gate false
        // positive by design, so it is not in this document.)
        val doneOnly = text.replace("* NEXT one", "* plain one")
            .replace("** TODO nested three", "** plain nested three")
            .replace("*** todo deeper five", "*** plain deeper five")
            .replace("* CANCELLED four", "* CANCELLED four")
            .replace(("#+BEGIN_EXAMPLE\n* TODO inside a block, not a headline\n#+END_EXAMPLE"), "example block removed")
        assertFalse(listed(doneOnly))
        assertFalse(OrgParser.mayHaveActiveTodo(doneOnly))
    }
}
