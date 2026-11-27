package com.connor.notes.ui.editor

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The IME echo-revert guard state machine ([EchoRevertGuard] +
 *  [shouldArmEchoGuard] + [echoSelectionOnly]).
 *
 *  Regression target: Notes v106, 2026-11-26, "weekly groceries.org".
 *  The old guard armed on every accepted keystroke and stayed armed
 *  while rejecting, so Gboard re-committing its stale mirror every
 *  ~170 ms produced nine `ime_echo_revert_rejected` events (len 37 x4
 *  at ms_after 308/482/659/826, len 106, len 126/127 x4) and the user's
 *  keystrokes never landed. The dictation case the guard was built for
 *  (the dictation driver ACTION_SET_TEXT, then a SetSelection echo of the
 *  pre-edit buffer) must still be rejected. */
class EchoRevertGuardTest {

    private fun tv(text: String, caret: Int = text.length) =
        TextFieldValue(text, TextRange(caret, caret))

    // ---- shouldArmEchoGuard: the typing path never arms -----------------

    @Test
    fun `single character typing does not arm`() {
        val old = tv("abc", 3)
        val incoming = tv("abcd", 4)
        assertFalse(shouldArmEchoGuard(old, incoming, incoming))
    }

    @Test
    fun `single character backspace does not arm`() {
        val old = tv("abcd", 4)
        val incoming = tv("abc", 3)
        assertFalse(shouldArmEchoGuard(old, incoming, incoming))
    }

    @Test
    fun `plain enter on a non-list line does not arm`() {
        val old = tv("abc", 3)
        val incoming = tv("abc\n", 4)
        assertFalse(shouldArmEchoGuard(old, incoming, incoming))
    }

    @Test
    fun `continueList rewrite does not arm`() {
        // Enter at the end of a bullet: the IME sent "- milk\n", the
        // editor feeds back "- milk\n- " — a different value, which is
        // already the resync. Arming on this rewrite was the v106 desync.
        val old = tv("- milk", 6)
        val incoming = tv("- milk\n", 7)
        val effective = tv("- milk\n- ", 9)
        assertFalse(shouldArmEchoGuard(old, incoming, effective))
    }

    @Test
    fun `hand typing sequence never rejects`() {
        // Simulate the v106 shape at the state-machine level: type a
        // sentence character by character, disarming after each accepted
        // keystroke exactly as onType does, and after every keystroke let
        // a stale mirror re-commit the pre-keystroke buffer. No event may
        // be classified REJECT or SUPPRESS, because nothing ever armed.
        val guard = EchoRevertGuard()
        var buffer = ""
        var now = 0L
        for (ch in "weekly groceries and rice") {
            val old = tv(buffer, buffer.length)
            val incoming = tv(buffer + ch, buffer.length + 1)
            now += 120
            assertEquals(
                EchoRevertGuard.Decision.PROCEED,
                guard.onIncoming(incoming.text, now),
            )
            if (shouldArmEchoGuard(old, incoming, incoming)) {
                guard.arm(old.text, now)
            } else {
                guard.disarm()
            }
            buffer = incoming.text
            // The stale mirror re-commits the pre-keystroke text 170 ms on.
            assertEquals(
                EchoRevertGuard.Decision.PROCEED,
                guard.onIncoming(old.text, now + 170),
            )
        }
    }

    // ---- shouldArmEchoGuard: the dictation path arms --------------------

    @Test
    fun `multi character commit at the tail arms`() {
        val old = tv("shopping list\n", 14)
        val incoming = tv("shopping list\nweekly groceries", 30)
        assertTrue(shouldArmEchoGuard(old, incoming, incoming))
    }

    @Test
    fun `short two character dictation at the tail arms`() {
        val old = tv("abc", 3)
        val incoming = tv("abchi", 5)
        assertTrue(shouldArmEchoGuard(old, incoming, incoming))
    }

    @Test
    fun `splice re-anchored dictation arms`() {
        // Mid-buffer ACTION_SET_TEXT: spliceCaretFix re-anchors the
        // end-of-buffer caret, so effective.selection differs from the
        // reported one. That transport signature arms even though the
        // text rewrite is a plain splice.
        val oldText = "hello world\n- TODO buy milk\nmore text"
        val caret = "hello world\n- TODO ".length
        val old = TextFieldValue(oldText, TextRange(caret, caret))
        val newText = oldText.substring(0, caret) + "eggs" + oldText.substring(caret)
        val incoming = TextFieldValue(newText, TextRange(newText.length, newText.length))
        val fixed = spliceCaretFix(oldText, caret, caret, newText, incoming.selection)
        val effective = TextFieldValue(newText, fixed!!)
        assertTrue(shouldArmEchoGuard(old, incoming, effective))
    }

    // ---- EchoRevertGuard: reject once, then latch -----------------------

    @Test
    fun `dictation echo is rejected once inside the window`() {
        val guard = EchoRevertGuard()
        guard.arm("before dictation", nowMs = 1_000)
        assertEquals(
            EchoRevertGuard.Decision.REJECT,
            guard.onIncoming("before dictation", nowMs = 1_050),
        )
        assertEquals(50L, guard.lastRejectMsAfter(1_050))
    }

    @Test
    fun `repeating echo is suppressed, never proceeds, inside the window`() {
        // The v106 burst shape: the same stale buffer every ~170 ms.
        val guard = EchoRevertGuard()
        guard.arm("x".repeat(37), nowMs = 0)
        assertEquals(EchoRevertGuard.Decision.REJECT, guard.onIncoming("x".repeat(37), 308))
        for (t in listOf(482L, 659L, 826L, 999L)) {
            assertEquals(
                EchoRevertGuard.Decision.SUPPRESS,
                guard.onIncoming("x".repeat(37), t),
            )
        }
    }

    @Test
    fun `echo after the window is a legitimate edit again`() {
        val guard = EchoRevertGuard()
        guard.arm("before", nowMs = 0)
        assertEquals(EchoRevertGuard.Decision.REJECT, guard.onIncoming("before", 300))
        assertEquals(EchoRevertGuard.Decision.SUPPRESS, guard.onIncoming("before", 900))
        assertEquals(EchoRevertGuard.Decision.PROCEED, guard.onIncoming("before", 1_001))
    }

    @Test
    fun `unarmed guard proceeds for any text`() {
        val guard = EchoRevertGuard()
        assertEquals(EchoRevertGuard.Decision.PROCEED, guard.onIncoming("anything", 0))
    }

    @Test
    fun `different text proceeds and keeps the arm for the real echo`() {
        val guard = EchoRevertGuard()
        guard.arm("before", nowMs = 0)
        assertEquals(EchoRevertGuard.Decision.PROCEED, guard.onIncoming("unrelated edit", 100))
        assertEquals(EchoRevertGuard.Decision.REJECT, guard.onIncoming("before", 200))
    }

    @Test
    fun `disarm clears both the arm and the latch`() {
        val guard = EchoRevertGuard()
        guard.arm("before", nowMs = 0)
        assertEquals(EchoRevertGuard.Decision.REJECT, guard.onIncoming("before", 100))
        guard.disarm()
        assertEquals(EchoRevertGuard.Decision.PROCEED, guard.onIncoming("before", 200))
    }

    @Test
    fun `a new arm replaces a latched echo`() {
        val guard = EchoRevertGuard()
        guard.arm("one", nowMs = 0)
        assertEquals(EchoRevertGuard.Decision.REJECT, guard.onIncoming("one", 100))
        guard.arm("two", nowMs = 200)
        assertEquals(EchoRevertGuard.Decision.PROCEED, guard.onIncoming("one", 300))
        assertEquals(EchoRevertGuard.Decision.REJECT, guard.onIncoming("two", 300))
    }

    // ---- echoSelectionOnly ----------------------------------------------

    @Test
    fun `echo handling keeps the applied text and takes the echo caret`() {
        val current = tv("before plus dictated words", 12)
        val echo = TextFieldValue("before", TextRange(4, 4))
        val out = echoSelectionOnly(current, echo)
        assertEquals("before plus dictated words", out.text)
        assertEquals(TextRange(4, 4), out.selection)
    }

    @Test
    fun `echo caret beyond the kept text is coerced, not crashed`() {
        val current = tv("short", 5)
        val echo = TextFieldValue("a much longer stale buffer", TextRange(20, 26))
        val out = echoSelectionOnly(current, echo)
        assertEquals(TextRange(5, 5), out.selection)
    }
}
