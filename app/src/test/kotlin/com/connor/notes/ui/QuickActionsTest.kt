package com.connor.notes.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickActionsTest {

    @Test
    fun parseActionPrefersExtraOverData() {
        assertEquals(
            QuickActions.ACTION_DAILY,
            QuickActions.parseAction("daily", "the original app://quick/capture"),
        )
    }

    @Test
    fun parseActionFallsBackToDataUri() {
        assertEquals(
            QuickActions.ACTION_DAILY,
            QuickActions.parseAction(null, "the original app://quick/daily"),
        )
        assertEquals(
            QuickActions.ACTION_QUICK,
            QuickActions.parseAction("", "the original app://quick/quick?x=1"),
        )
    }

    @Test
    fun parseActionIgnoresUnrelatedUris() {
        assertNull(QuickActions.parseAction(null, "https://example.com/daily.org"))
        assertNull(QuickActions.parseAction(null, "the original app://other/daily"))
        assertNull(QuickActions.parseAction(null, null))
    }

    @Test
    fun navRequestMapsEveryShortcut() {
        assertEquals(NavRequest.OpenDaily, QuickActions.navRequestFor("daily"))
        assertEquals(NavRequest.Capture, QuickActions.navRequestFor("capture"))
        assertEquals(NavRequest.NewNote, QuickActions.navRequestFor("new"))
        assertEquals(NavRequest.QuickNote, QuickActions.navRequestFor("quick"))
        assertEquals(NavRequest.NewTask, QuickActions.navRequestFor("task"))
        assertNull(QuickActions.navRequestFor("nope"))
        assertNull(QuickActions.navRequestFor(null))
    }
}
