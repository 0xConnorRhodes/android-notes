package com.connor.notes.ui

import com.connor.notes.ui.document.monthForPagerPage
import com.connor.notes.ui.document.monthGridCells
import com.connor.notes.ui.document.pagerPageForMonth
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonthGridCellsTest {

    @Test
    fun everyMonthHasExactlySixWeeks() {
        var month = YearMonth.of(2025, 1)
        repeat(36) {
            val cells = monthGridCells(month)
            assertEquals("$month", 42, cells.size)
            assertEquals("$month", month.lengthOfMonth(), cells.count { it != null })
            assertEquals("$month", month.atDay(1), cells.first { it != null })
            assertEquals("$month", month.atEndOfMonth(), cells.last { it != null })
            month = month.plusMonths(1)
        }
    }

    @Test
    fun november2026NeedsSixRowsDecember2026Five_contentPaddedToSameGrid() {
        val nov = monthGridCells(YearMonth.of(2026, 11))
        // Nov 1 2026 is a Sunday: 6 leading blanks in a Monday-first grid,
        // day 30 lands in row 6.
        assertEquals(6, nov.indexOfFirst { it != null })
        assertEquals(LocalDate.of(2026, 11, 30), nov[35])
        assertTrue(nov.subList(36, 42).all { it == null })

        val dec = monthGridCells(YearMonth.of(2026, 12))
        // Dec 1 2026 is a Tuesday: 1 leading blank, 31 days end in row 5;
        // row 6 is entirely blank padding.
        assertEquals(1, dec.indexOfFirst { it != null })
        assertEquals(LocalDate.of(2026, 12, 31), dec[31])
        assertTrue(dec.subList(35, 42).all { it == null })
        assertNull(dec[41])
    }

    @Test
    fun pagerPageRoundTrips() {
        for (month in listOf(YearMonth.of(1900, 1), YearMonth.of(2026, 11), YearMonth.of(2026, 12), YearMonth.of(2099, 12))) {
            assertEquals(month, monthForPagerPage(pagerPageForMonth(month)))
        }
        assertEquals(
            pagerPageForMonth(YearMonth.of(2026, 11)) + 1,
            pagerPageForMonth(YearMonth.of(2026, 12)),
        )
    }
}
