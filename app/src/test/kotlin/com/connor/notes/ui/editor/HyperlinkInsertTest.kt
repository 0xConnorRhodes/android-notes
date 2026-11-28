package com.connor.notes.ui.editor

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

/** [insertHyperlink] / [hyperlinkPrefillUrl]: the globe toolbar button. */
class HyperlinkInsertTest {
    private fun tv(text: String, caret: Int = text.length) =
        TextFieldValue(text, TextRange(caret.coerceIn(0, text.length), caret.coerceIn(0, text.length)))

    @Test fun urlAndDescription() {
        val out = insertHyperlink(tv("see "), "https://example.com", "Example")
        assertEquals("see [[https://example.com][Example]]", out.text)
        assertEquals(out.text.length, out.selection.start)
        assertEquals(out.selection.start, out.selection.end)
    }

    @Test fun emptyDescriptionInsertsBareLink() {
        val out = insertHyperlink(tv(""), "https://example.com", "")
        assertEquals("[[https://example.com]]", out.text)
        assertEquals(out.text.length, out.selection.start)
    }

    @Test fun blankUrlIsNoOp() {
        val input = tv("keep")
        assertEquals(input, insertHyperlink(input, "  ", "Example"))
    }

    @Test fun selectionIsReplacedAndBecomesDescriptionViaPrefill() {
        val input = TextFieldValue("visit Example now", TextRange(6, 13))
        assertEquals("Example", selectedText(input))
        val out = insertHyperlink(input, "https://example.com", selectedText(input))
        assertEquals("visit [[https://example.com][Example]] now", out.text)
        assertEquals(6 + "[[https://example.com][Example]]".length, out.selection.start)
    }

    @Test fun clipboardPrefillOnlyForUrlLookingText() {
        assertEquals("https://example.com/x", hyperlinkPrefillUrl(" https://example.com/x "))
        assertEquals("http://a.b", hyperlinkPrefillUrl("http://a.b"))
        assertEquals("www.example.com", hyperlinkPrefillUrl("www.example.com"))
        assertEquals("", hyperlinkPrefillUrl("not a url"))
        assertEquals("", hyperlinkPrefillUrl("https://nodot"))
        assertEquals("", hyperlinkPrefillUrl("plain text"))
        assertEquals("", hyperlinkPrefillUrl(null))
        assertEquals("", hyperlinkPrefillUrl(""))
    }

    @Test fun defaultOrderPlacesHyperlinkBesideLink() {
        val order = com.connor.notes.data.ToolbarButton.entries
        val link = order.indexOf(com.connor.notes.data.ToolbarButton.Link)
        assertEquals(link + 1, order.indexOf(com.connor.notes.data.ToolbarButton.Hyperlink))
    }
}
