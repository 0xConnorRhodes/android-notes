package com.connor.notes.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure-logic tests for shift-tap case cycling on selections
 *  ([Recapitalize.kt]) — the carousel must mirror the keyboard's
 *  RecapitalizeStatus (all lower → capitalize each word → all upper, with
 *  original mixed case only for mixed-case starts). */
class RecapitalizeTest {
    private fun advance(text: String, mode: Int) = advanceRecapitalization(text, mode)

    @Test fun lowerSelectionRotatesLowerToWordsToUpper() {
        // "hello there" detected ALL_LOWER → first tap capitalizes each word
        val (m1, r1) = rotateRecapitalization("hello there")!!
        assertEquals(RECAP_FIRST_WORD_UPPER, m1)
        assertEquals("Hello There", r1)
        // second tap → all upper, third → all lower (skipOriginal: started lower)
        val (m2, r2) = advance("hello there", m1)!!
        assertEquals(RECAP_ALL_UPPER, m2)
        assertEquals("HELLO THERE", r2)
        val (m3, r3) = advance("hello there", m2)!!
        assertEquals(RECAP_ALL_LOWER, m3)
        assertEquals("hello there", r3)
    }

    @Test fun upperSelectionStartsAtLower() {
        // "HELLO" already ALL_UPPER → first tap goes to all lower
        val (m1, r1) = rotateRecapitalization("HELLO")!!
        assertEquals(RECAP_ALL_LOWER, m1)
        assertEquals("hello", r1)
        // second → words, third → back to upper
        assertEquals("Hello", advance("HELLO", m1)!!.second)
        val (m3, r3) = advance("HELLO", RECAP_FIRST_WORD_UPPER)!!
        assertEquals(RECAP_ALL_UPPER, m3)
        assertEquals("HELLO", r3)
    }

    @Test fun mixedCaseCarouselIncludesOriginal() {
        // "hElLo" is original mixed case → carousel includes it before wrapping
        val (m1, r1) = rotateRecapitalization("hElLo")!!
        assertEquals(RECAP_ALL_LOWER, m1)
        assertEquals("hello", r1)
        val (m2, _) = advance("hElLo", m1)!!
        val (m3, _) = advance("hElLo", m2)!!
        assertEquals(RECAP_ALL_UPPER, m3)
        // wrap: past ALL_UPPER, mixed-case starts return to ORIGINAL
        val (m4, r4) = advance("hElLo", m3)!!
        assertEquals(RECAP_ORIGINAL, m4)
        assertEquals("hElLo", r4)
    }

    @Test fun wordsModeCapitalizesAfterSeparatorsAndDowncasesRest() {
        assertEquals("Hello, World! Don't", capitalizeEachWord("HELLO, WORLD! DON'T"))
    }

    @Test fun noChangeSelectionsReturnNull() {
        // digits/punctuation never change → rotation bails
        assertNull(rotateRecapitalization("123 !?"))
        assertNull(advance("123", detectRecapMode("123")))
    }

    @Test fun detectMatchesKeyboardRecapitalizeModeOf() {
        assertEquals(RECAP_ALL_UPPER, detectRecapMode("HELLO"))
        assertEquals(RECAP_ALL_UPPER, detectRecapMode("123 ABC!"))
        assertEquals(RECAP_ALL_LOWER, detectRecapMode("hello"))
        assertEquals(RECAP_FIRST_WORD_UPPER, detectRecapMode("Hello World"))
        assertEquals(RECAP_ORIGINAL, detectRecapMode("hElLo"))
    }
}
