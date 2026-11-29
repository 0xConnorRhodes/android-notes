package com.connor.notes.sendtoagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendGestureTest {

    @Test
    fun longPressWhileRecordingCancelsAndDiscards() {
        // At and past the hold threshold the release is a cancel: the
        // stop path gets send=false, which deletes the temp file and
        // creates no SendStore queue entry (and no failure notice).
        for (held in listOf(HOLD_TO_TEXT_MS, HOLD_TO_TEXT_MS + 1, 1_100L, 10_000L)) {
            val action = recordingReleaseAction(held)
            assertEquals("held $held", RecordingReleaseAction.CANCEL, action)
            assertFalse("held $held must not enqueue", action.send)
        }
    }

    @Test
    fun longPressWhileIdleOpensTextPane() {
        for (held in listOf(HOLD_TO_TEXT_MS, HOLD_TO_TEXT_MS + 1, 1_100L)) {
            assertEquals("held $held", IdleReleaseAction.OPEN_TEXT, idleReleaseAction(held))
        }
    }

    @Test
    fun tapWhileRecordingStillStopsAndSends() {
        for (held in listOf(0L, 100L, HOLD_TO_TEXT_MS - 1)) {
            val action = recordingReleaseAction(held)
            assertEquals("held $held", RecordingReleaseAction.SEND, action)
            assertTrue("held $held must enqueue", action.send)
        }
    }

    @Test
    fun tapWhileIdleStartsRecording() {
        for (held in listOf(0L, 100L, HOLD_TO_TEXT_MS - 1)) {
            assertEquals("held $held", IdleReleaseAction.START_RECORDING, idleReleaseAction(held))
        }
    }
}
