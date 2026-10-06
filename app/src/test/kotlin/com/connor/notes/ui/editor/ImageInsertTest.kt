package com.connor.notes.ui.editor

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

/** [insertImageLink]: an uploaded S2 image lands as `[[url]]` on its own
 *  line, with the caret right after the link. */
class ImageInsertTest {
    private val url = "https://files.example.com/260216-abc123.0123456789abcdef0123456789abcdef.png"

    private fun tv(text: String, caret: Int = text.length) =
        TextFieldValue(text, TextRange(caret.coerceIn(0, text.length), caret.coerceIn(0, text.length)))

    @Test fun emptyBuffer() {
        val out = insertImageLink(tv(""), url)
        assertEquals("[[$url]]", out.text)
        assertEquals(url.length + 4, out.selection.start)
    }

    @Test fun midLineGetsPadded() {
        val out = insertImageLink(tv("hello world"), url)
        assertEquals("hello world\n[[$url]]", out.text)
    }

    @Test fun lineStartNeedsNoLeadingNewline() {
        val out = insertImageLink(tv("hello\nworld", caret = 6), url)
        assertEquals("hello\n[[$url]]\nworld", out.text)
    }

    @Test fun selectionIsReplaced() {
        val out = insertImageLink(TextFieldValue("keep [old] keep", TextRange(5, 10)), url)
        assertEquals("keep \n[[$url]]\n keep", out.text)
    }

    @Test fun atEndOfBufferNoTrailingNewline() {
        val out = insertImageLink(tv("hello\n"), url)
        assertEquals("hello\n[[$url]]", out.text)
    }
}
