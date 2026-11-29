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
