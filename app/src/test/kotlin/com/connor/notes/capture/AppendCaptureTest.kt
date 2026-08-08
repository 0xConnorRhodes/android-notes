package com.connor.notes.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class AppendCaptureTest {
    @Test fun appendsWithBlankSeparator() {
        assertEquals(
            "* Old\nbody\n\n* New\n  detail",
            appendCaptureSection("* Old\nbody", "* New\n  detail"),
        )
    }

    @Test fun emptyExisting() {
        assertEquals("* New", appendCaptureSection("", "* New"))
    }

    @Test fun seedOnlyIsNoOp() {
        val existing = "* Old"
        assertEquals(existing, appendCaptureSection(existing, "* "))
        assertEquals(existing, appendCaptureSection(existing, "*"))
        assertEquals(existing, appendCaptureSection(existing, ""))
    }

    @Test fun preservesInternalNewlines() {
        assertEquals(
            "* Old\n\n* New\n  line2\n  line3",
            appendCaptureSection("* Old", "* New\n  line2\n  line3"),
        )
    }

    @Test fun trimsOuterWhitespace() {
        assertEquals("* New", appendCaptureSection("", "\n* New\n"))
    }
}
