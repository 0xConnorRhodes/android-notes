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
    fun startRecordingGetsOneTickAndTextPaneGetsNone() {
        assertEquals(SendHapticSignal.START, idleReleaseHaptic(IdleReleaseAction.START_RECORDING))
        assertEquals(null, idleReleaseHaptic(IdleReleaseAction.OPEN_TEXT))
    }

    @Test
    fun sendGetsOneTickAndCancelReleaseGetsNone() {
        assertEquals(SendHapticSignal.SEND, recordingReleaseHaptic(RecordingReleaseAction.SEND))
        assertEquals(null, recordingReleaseHaptic(RecordingReleaseAction.CANCEL))
    }

    @Test
    fun cancelArmedFiresAtThresholdExactlyOncePerHold() {
        val tracker = CancelArmTracker()
        assertEquals(null, tracker.poll(0L))
        assertEquals(null, tracker.poll(HOLD_TO_TEXT_MS - 1))
        assertEquals(SendHapticSignal.CANCEL_ARMED, tracker.poll(HOLD_TO_TEXT_MS))
        // Still held past the threshold: never again for this hold.
        assertEquals(null, tracker.poll(HOLD_TO_TEXT_MS + 1))
        assertEquals(null, tracker.poll(10_000L))
        // A fresh hold (new tracker) arms again.
        assertEquals(SendHapticSignal.CANCEL_ARMED, CancelArmTracker().poll(HOLD_TO_TEXT_MS + 500))
    }

    @Test
    fun tapWhileIdleStartsRecording() {
        for (held in listOf(0L, 100L, HOLD_TO_TEXT_MS - 1)) {
            assertEquals("held $held", IdleReleaseAction.START_RECORDING, idleReleaseAction(held))
        }
    }
}
