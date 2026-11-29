package com.connor.notes.sendtoagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteSendContextTest {

    private val text = "* Title\nline two\nline three\nline four\n"

    @Test
    fun documentContextIsFullScope() {
        val ctx = NoteSendContext.forDocument("a/b.org", "B", text)
        assertEquals("full", ctx.scope)
        assertEquals(text, ctx.noteContent)
        assertEquals("", ctx.contextText)
        assertEquals(null, ctx.cursorLine)
    }

    @Test
    fun narrowContextCarriesSectionAsFocusAndFullNoteAlong() {
        val ctx = NoteSendContext.forNarrow("a/b.org", "", text, "* Title\nline two\n", "Title")
        assertEquals("narrow", ctx.scope)
        assertEquals("* Title\nline two\n", ctx.contextText)
        assertEquals(text, ctx.noteContent)
        assertEquals("Title", ctx.contextHeading)
    }

    @Test
    fun editorSelectionBecomesTheFocus() {
        val start = text.indexOf("line three")
        val ctx = NoteSendContext.forEditor("a/b.org", "B", text, start, start + "line three".length)
        assertEquals("selection", ctx.scope)
        assertEquals("line three", ctx.contextText)
        assertEquals(3, ctx.cursorLine)
    }

    @Test
    fun editorCursorReportsOneBasedLineAndSurroundings() {
        val offset = text.indexOf("line four") + 2
        val ctx = NoteSendContext.forEditor("a/b.org", "B", text, offset, offset)
        assertEquals("editor", ctx.scope)
        assertEquals(4, ctx.cursorLine)
        assertTrue(ctx.contextText.contains("line four"))
        assertTrue(ctx.contextText.contains("line two"))
    }

    @Test
    fun editorSelectionClampsOutOfRangeOffsets() {
        val ctx = NoteSendContext.forEditor("a/b.org", "B", text, -5, 9999)
        assertEquals("selection", ctx.scope)
        assertEquals(text, ctx.contextText)
    }

    @Test
    fun lineNumbersAreOneBased() {
        assertEquals(1, lineNumberForOffset(text, 0))
        assertEquals(2, lineNumberForOffset(text, text.indexOf("line two")))
        assertEquals(5, lineNumberForOffset(text, text.length))
    }
}

class SendQueuePolicyTest {

    @Test
    fun successDeletesSilently() {
        assertEquals(UploadOutcome.SUCCESS, SendQueuePolicy.decide(200, 1))
        assertEquals(UploadOutcome.SUCCESS, SendQueuePolicy.decide(204, 3))
    }

    @Test
    fun clientErrorsArePermanentImmediately() {
        for (code in listOf(400, 401, 413, 422, 499)) {
            assertEquals("code $code", UploadOutcome.PERMANENT_FAILURE, SendQueuePolicy.decide(code, 1))
        }
    }

    @Test
    fun serverAndNetworkErrorsRetryUntilTheCap() {
        for (code in listOf(500, 502, 503, null)) {
            assertEquals("code $code", UploadOutcome.RETRY, SendQueuePolicy.decide(code, 1))
            assertEquals(
                "code $code at cap",
                UploadOutcome.PERMANENT_FAILURE,
                SendQueuePolicy.decide(code, SendQueuePolicy.MAX_ATTEMPTS),
            )
        }
    }

    @Test
    fun redirectsAreNotSuccess() {
        assertEquals(UploadOutcome.RETRY, SendQueuePolicy.decide(302, 1))
    }
}
