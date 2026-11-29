package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class OrgClockTest {
    private val start = LocalDateTime.of(2026, 11, 28, 9, 30)

    @Test fun openLineFormat() {
        assertEquals("CLOCK: [2026-11-28 Sat 09:30]", OrgClock.openLine(start))
    }

    @Test fun parseOpenAndClosed() {
        val open = OrgClock.parseClockLine("CLOCK: [2026-11-28 Sat 09:30]")
        assertNotNull(open); assertTrue(open!!.isOpen); assertEquals(start, open.start)
        val closed = OrgClock.parseClockLine("CLOCK: [2026-11-28 Sat 09:30]--[2026-11-28 Sat 10:35] =>  1:05")
        assertNotNull(closed); assertEquals(65, closed!!.durationMinutes())
    }

    @Test fun closedLineFormat() {
        val e = OrgClock.parseClockLine(OrgClock.openLine(start))!!
        assertEquals(
            "CLOCK: [2026-11-28 Sat 09:30]--[2026-11-28 Sat 10:35] =>  1:05",
            OrgClock.closedLine(e, LocalDateTime.of(2026, 11, 28, 10, 35)),
        )
    }

    @Test fun durationFormat() {
        assertEquals("0:05", OrgClock.formatDuration(5))
        assertEquals("1:05", OrgClock.formatDuration(65))
        assertEquals("12:00", OrgClock.formatDuration(720))
        assertEquals("[1:05]", OrgClock.formatElapsed(65))
    }

    @Test fun scanFindsEmacsStyleOpenClock() {
        val text = "#+title: Scratch\n\n* TODO Alpha task\nSCHEDULED: <2026-11-28 Sat>\n:LOGBOOK:\nCLOCK: [2026-11-28 Sat 09:30]\n:END:\n\n* TODO Beta task\n"
        val a = OrgClock.findActive(text, "t/scratch.org")
        assertNotNull(a); assertEquals("Alpha task", a!!.title); assertEquals(start, a.start); assertEquals("t/scratch.org", a.path)
        assertNull(OrgClock.findActive("* TODO X\n:LOGBOOK:\nCLOCK: [2026-11-28 Sat 09:30]--[2026-11-28 Sat 10:00] =>  0:30\n:END:\n", "x.org"))
    }

    @Test fun parserPreservesLogbookAndRoundTrips() {
        val text = "* TODO Alpha task\n:LOGBOOK:\nCLOCK: [2026-11-28 Sat 09:30]\n:END:\nBody line.\n"
        val doc = OrgParser.parse(text)
        val sec = doc.allSections().first { it.headline != null }
        assertEquals(listOf("CLOCK: [2026-11-28 Sat 09:30]"), sec.headline!!.logbook)
        val out = OrgSerializer.serialize(doc)
        assertTrue(out.contains(":LOGBOOK:\nCLOCK: [2026-11-28 Sat 09:30]\n:END:"))
    }

    @Test fun clockInCreatesLogbookAndClockOutCloses() {
        val doc = OrgParser.parse("* TODO Alpha task\nBody.\n")
        val sec = doc.allSections().first { it.headline != null }
        val inH = OrgClock.clockInHeadline(sec.headline!!, start)!!
        assertEquals(listOf("CLOCK: [2026-11-28 Sat 09:30]"), inH.logbook)
        assertNull(OrgClock.clockInHeadline(inH, start))
        val outH = OrgClock.clockOutHeadline(inH, LocalDateTime.of(2026, 11, 28, 10, 35))!!
        assertEquals(listOf("CLOCK: [2026-11-28 Sat 09:30]--[2026-11-28 Sat 10:35] =>  1:05"), outH.logbook)
        val after = doc.replaceNode(sec, OrgSection(outH, sec.body)) as OrgDocument
        assertTrue(OrgSerializer.serialize(after).contains("=>  1:05"))
    }

    @Test fun todayTotal() {
        val doc = OrgParser.parse("* TODO A\n:LOGBOOK:\nCLOCK: [2026-11-28 Sat 08:00]--[2026-11-28 Sat 08:30] =>  0:30\nCLOCK: [2026-11-27 Fri 08:00]--[2026-11-27 Fri 09:00] =>  1:00\n:END:\n")
        val sec = doc.allSections().first { it.headline != null }
        assertEquals(30, OrgClock.sectionTodayTotalMinutes(sec, java.time.LocalDate.of(2026, 11, 28)))
    }
}
