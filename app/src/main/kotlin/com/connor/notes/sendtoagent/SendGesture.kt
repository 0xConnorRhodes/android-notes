package com.connor.notes.sendtoagent

/** Hold time that counts as a long press: opens the text pane while
 *  idle, cancels the recording while recording. */
const val HOLD_TO_TEXT_MS = 600L

/** What releasing the snowflake button does while idle. */
enum class IdleReleaseAction { START_RECORDING, OPEN_TEXT }

/** What releasing the snowflake button does while recording.
 *  [send] is the flag handed to the stop path: SEND enqueues the
 *  clip, CANCEL discards it (temp file deleted, no queue entry). */
enum class RecordingReleaseAction(val send: Boolean) { SEND(true), CANCEL(false) }

fun idleReleaseAction(heldMs: Long): IdleReleaseAction =
    if (heldMs >= HOLD_TO_TEXT_MS) IdleReleaseAction.OPEN_TEXT else IdleReleaseAction.START_RECORDING

fun recordingReleaseAction(heldMs: Long): RecordingReleaseAction =
    if (heldMs >= HOLD_TO_TEXT_MS) RecordingReleaseAction.CANCEL else RecordingReleaseAction.SEND

/** Haptic signals for the gestures. The overlay turns each into
 *  ticks: START and SEND are one tick, CANCEL_ARMED is two ticks. */
enum class SendHapticSignal { START, SEND, CANCEL_ARMED }

/** Signal when an idle release starts a recording. Opening the
 *  text pane gets none. */
fun idleReleaseHaptic(action: IdleReleaseAction): SendHapticSignal? =
    if (action == IdleReleaseAction.START_RECORDING) SendHapticSignal.START else null

/** Signal when a recording release ends the clip. A cancel gets
 *  none on release: its signal already fired at the arm moment
 *  (see [CancelArmTracker]) while the button was still held. */
fun recordingReleaseHaptic(action: RecordingReleaseAction): SendHapticSignal? =
    if (action == RecordingReleaseAction.SEND) SendHapticSignal.SEND else null

/** Fires CANCEL_ARMED exactly once per hold, at the first poll at
 *  or past [HOLD_TO_TEXT_MS]. One tracker per press; the overlay
 *  polls it while the button is held and drops it on release. */
class CancelArmTracker {
    private var fired = false
    fun poll(heldMs: Long): SendHapticSignal? {
        if (fired || heldMs < HOLD_TO_TEXT_MS) return null
        fired = true
        return SendHapticSignal.CANCEL_ARMED
    }
}
