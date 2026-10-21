package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Test

/** Source-line anchors that keep edit mode and view mode on the same text. */
class SourceAnchorTest {

    @Test
    fun parserRecordsBlockStartLines() {
        val text = """
            #+TITLE: T

            intro alpha
            intro beta

            * Head
            body one
            body two

            - item
            - item two

            -----
        """.trimIndent()
        val doc = OrgParser.parse(text)
        val lines = NativeLineReader.lines(text)

        val intro = doc.sections.first().body.filterIsInstance<OrgParagraph>().first()
        assertEquals(lines.indexOfFirst { it == "intro alpha" }, intro.sourceLine)

        val head = doc.allSections().first { it.headline != null }
        assertEquals(lines.indexOfFirst { it.startsWith("* Head") }, head.sourceLine)

        val body = head.body.filterIsInstance<OrgParagraph>().first()
        assertEquals(lines.indexOfFirst { it == "body one" }, body.sourceLine)

        val list = head.body.filterIsInstance<OrgList>().first()
        assertEquals(lines.indexOfFirst { it == "- item" }, list.sourceLine)

        val rule = head.body.filterIsInstance<OrgRule>().first()
        assertEquals(lines.indexOfFirst { it.startsWith("-----") }, rule.sourceLine)
    }

    @Test
    fun replaceNodeKeepsAncestorSourceLine() {
        val text = "* Head\n- [ ] box\n"
        val doc = OrgParser.parse(text)
        val section = doc.allSections().first { it.headline != null }
        val list = section.body.filterIsInstance<OrgList>().first()
        val item = list.items.first()
        val toggled = OrgListItem(
            bullet = item.bullet,
            counter = item.counter,
            checkbox = CheckboxState.done,
            content = item.content,
            body = item.body,
            tag = item.tag,
        )
        val next = doc.replaceNode(item, toggled) as OrgDocument
        val nextSection = next.allSections().first { it.headline != null }
        val nextList = nextSection.body.filterIsInstance<OrgList>().first()
        assertEquals(section.sourceLine, nextSection.sourceLine)
        assertEquals(list.sourceLine, nextList.sourceLine)
    }

    @Test
    fun charOffsetAndSourceLineRoundTrip() {
        val text = "a\nbb\nccc\n"
        assertEquals(0, sourceLineAtChar(text, 0))
        assertEquals(0, charOffsetOfSourceLine(text, 0))
        assertEquals(1, sourceLineAtChar(text, charOffsetOfSourceLine(text, 1)))
        assertEquals(2, sourceLineAtChar(text, charOffsetOfSourceLine(text, 2)))
        assertEquals(text.length, charOffsetOfSourceLine(text, 99))
    }

    @Test
    fun viewportLineUsesOffsetInsideATallRow() {
        // One row spanning source lines 10..20, scrolled halfway through.
        val lines = listOf(10, 20)
        assertEquals(10, sourceLineAtViewport(lines, 0, offsetPx = 0, sizePx = 200))
        assertEquals(15, sourceLineAtViewport(lines, 0, offsetPx = 100, sizePx = 200))
    }

    @Test
    fun scrollTargetLandsOnTheRowContainingTheLine() {
        val lines = listOf(0, 4, 10, -1, 40)
        assertEquals(SourceScrollTarget(0, 0f), scrollTargetForLine(lines, 0))
        val mid = scrollTargetForLine(lines, 7)
        assertEquals(1, mid.itemIndex)
        // line 7 is halfway from 4 to 10.
        assertEquals(0.5f, mid.fraction)
        // Unknown row (-1) is skipped; line 40 is the last known row.
        assertEquals(4, scrollTargetForLine(lines, 40).itemIndex)
        assertEquals(4, scrollTargetForLine(lines, 80).itemIndex)
    }
}
