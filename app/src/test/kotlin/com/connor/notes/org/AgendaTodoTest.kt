package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for the TODO-agenda line mapping + entry collection.
 *  Run on the build machine with `./gradlew :app:test`. */
class AgendaTodoTest {

    @Test
    fun headlineLineMapAlignsSectionsWithSourceLines() {
        val text = """
            #+TITLE: Demo

            * Top level
            :PROPERTIES:
            :ID: abc
            :END:
            ** Child A
            body
            ** Child B
            * Second
        """.trimIndent()

        val doc = OrgParser.parse(text)
        val map = headlineLineMap(text, doc)

        // Document-order headlines (depth-first): "Top level"(3), "Child A"(7),
        // "Child B"(9), "Second"(10) — 1-based source lines.
        val lines = doc.allSections().filter { it.headline != null }.map { map[it] }
        // The two blank/keyword lines above mean the first `*` is line 3.
        assertEquals(listOf(3, 7, 9, 10), lines)
    }

    @Test
    fun todoEntriesSkipsDoneAndClosedKeepsActive() {
        val text = """
            * TODO Active one
            * DONE Finished
            * TODO With deadline
            DEADLINE: <2025-01-01 Wed>
            * DONE Closed
            CLOSED: [2024-01-01 Mon]
            * Plain heading (no keyword)
        """.trimIndent()

        val doc = OrgParser.parse(text)
        val entries = doc.todoEntries("t/note.org", text)

        assertEquals(2, entries.size)
        assertEquals("Active one", entries[0].title)
        assertEquals("With deadline", entries[1].title)
        assertEquals("TODO", entries[1].keyword)
        // The active-with-deadline headline is line 3; its DEADLINE parsed.
        assertEquals(3, entries[1].line)
        assertEquals("2025-01-01 Wed", entries[1].deadline?.let { "${it.year}-${"%02d".format(it.month)}-${"%02d".format(it.day)} ${it.dayName}" })
    }

    @Test
    fun todoEntriesRespectsCustomTodoKeywords() {
        val text = """
            #+TODO: NEXT | CANCELED
            * NEXT Do this
            * CANCELED Never mind
        """.trimIndent()

        val doc = OrgParser.parse(text)
        val entries = doc.todoEntries("p.org", text)

        // NEXT is an active state; CANCELED is a done state -> only NEXT shows.
        assertEquals(1, entries.size)
        assertEquals("NEXT", entries[0].keyword)
        assertTrue(doc.todoSettings.isDone("CANCELED"))
    }

    @Test
    fun indentedStarBulletsAreNotHeadlines() {
        val text = """
            * TODO Task
            - list item
              - nested with * not a headline
            * TODO Task two
        """.trimIndent()

        val doc = OrgParser.parse(text)
        val entries = doc.todoEntries("p.org", text)
        // Two headlines, both TODO. The indented "* not a headline" is a list
        // item and must NOT create a spurious entry or shift line numbers.
        assertEquals(2, entries.size)
        assertEquals(listOf(1, 4), entries.map { it.line })
    }
}
