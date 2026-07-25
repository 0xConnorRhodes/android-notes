package com.connor.notes.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure-logic tests for list-continuation on Enter in the editor. The Compose
 *  `TextFieldValue` wiring ([continueList]) is private; this covers the
 *  matching / marker logic it delegates to. */
class ListContinuationTest {
    @Test fun continuesUnorderedDash() {
        val c = listContinuationFor("- item 1") as ListContinuation.Continue
        assertEquals("- ", c.prefix)
    }

    @Test fun continuesIndentation() {
        val c = listContinuationFor("  - item 2") as ListContinuation.Continue
        assertEquals("  - ", c.prefix)
    }

    @Test fun continuesDeepIndentation() {
        val c = listContinuationFor("    - nested") as ListContinuation.Continue
        assertEquals("    - ", c.prefix)
    }

    @Test fun continuesPlusBullet() {
        val c = listContinuationFor("+ x") as ListContinuation.Continue
        assertEquals("+ ", c.prefix)
    }

    @Test fun incrementsOrderedDot() {
        assertEquals("2. ", (listContinuationFor("1. first") as ListContinuation.Continue).prefix)
        assertEquals("11. ", (listContinuationFor("10. tenth") as ListContinuation.Continue).prefix)
    }

    @Test fun incrementsOrderedParen() {
        assertEquals("4) ", (listContinuationFor("3) third") as ListContinuation.Continue).prefix)
    }

    @Test fun exitsEmptyBullet() {
        val c = listContinuationFor("- ") as ListContinuation.Exit
        assertEquals("", c.keepIndent)
    }

    @Test fun exitsEmptyBulletKeepsIndent() {
        val c = listContinuationFor("  - ") as ListContinuation.Exit
        assertEquals("  ", c.keepIndent)
    }

    @Test fun ignoresPlainNonList() {
        assertNull(listContinuationFor("just text"))
        assertNull(listContinuationFor(""))
        assertNull(listContinuationFor("   ")) // whitespace only
    }

    @Test fun headlineStarIsNotABullet() {
        // `*` is an org headline, not a list marker — must not continue.
        assertNull(listContinuationFor("* headline"))
        assertNull(listContinuationFor("** TODO something"))
    }

    @Test fun loneMarkerWithoutSpaceIsNotAList() {
        assertNull(listContinuationFor("-"))
        assertNull(listContinuationFor("-foo"))
    }
}
