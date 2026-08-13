package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for the AST mutation + lookup + agenda helpers added on top
 *  of the parser. Run on the build machine with `./gradlew :app:test`. */
class OrgTreeUtilsTest {

    @Test
    fun replaceNodeSwapsAListItemByIdentity() {
        val doc = OrgParser.parse("- [ ] one\n- [ ] two\n")
        val list = doc.sections.firstOrNull()?.body?.filterIsInstance<OrgList>()?.single() ?: error("no list")
        val target = list.items[1]
        val replacement = OrgListItem(target.bullet, target.counter, CheckboxState.done, target.content, target.body, target.tag)
        val newDoc = doc.replaceNode(target, replacement) as OrgDocument
        val newList = newDoc.sections.first().body.filterIsInstance<OrgList>().single()
        assertEquals(CheckboxState.done, newList.items[1].checkbox)
        // Untouched item preserved.
        assertEquals(CheckboxState.off, newList.items[0].checkbox)
    }

    @Test
    fun replaceNodeSwapsAHeadlineKeyword() {
        val doc = OrgParser.parse("* TODO Buy milk\n")
        val section = doc.sections.first()
        val newHeadline = section.headline!!.copy(keyword = "DONE")
        val newSection = OrgSection(newHeadline, section.body)
        val newDoc = doc.replaceNode(section, newSection) as OrgDocument
        assertEquals("DONE", newDoc.sections.first().headline!!.keyword)
    }

    @Test
    fun sectionForTargetResolvesHeadlineAndCustomId() {
        val doc = OrgParser.parse("""
            * First
            ** Child
            :PROPERTIES:
            :CUSTOM_ID: kid
            :END:
            content
            * Second :tag:
        """.trimIndent())
        assertEquals("First", doc.sectionForTarget("*First")?.headline?.toPlainText())
        assertEquals("Child", doc.sectionForTarget("#kid")?.headline?.toPlainText())
        assertEquals("Second", doc.sectionForTarget("*Second")?.headline?.toPlainText())
    }

    @Test
    fun toPlainTextExtractsMarkup() {
        assertEquals("bold and italic", OrgInline.parse("*bold* and /italic/").joinToString("") { it.toPlainText() })
    }

    @Test
    fun expandTimestampSingle() {
        val ts = OrgInline.parseTimestamp("<2024-01-15 Mon>")!!
        val occ = expandTimestamp(ts)
        assertEquals(1, occ.size)
        assertEquals(15, occ[0].get(java.util.Calendar.DAY_OF_MONTH))
    }

    @Test
    fun expandTimestampRepeater() {
        val ts = OrgInline.parseTimestamp("<2024-01-15 Mon +1d>")!!
        // Default `now` anchors a `+` repeater forward; generates future dates.
        val occ = expandTimestamp(ts, limit = 4)
        assertTrue("expected >1 occurrence, got ${occ.size}", occ.size > 1)
        // Each occurrence is one day after the previous.
        for (i in 1 until occ.size) {
            val delta = (occ[i].timeInMillis - occ[i - 1].timeInMillis) / (24 * 3600 * 1000L)
            assertEquals(1L, delta)
        }
    }

    @Test
    fun parseIncludePathHandlesQuotesAndBare() {
        assertEquals("./foo.org", parseIncludePath("\"./foo.org\" :minlevel 2"))
        assertEquals("bar.org", parseIncludePath("bar.org"))
        assertNull(parseIncludePath(""))
    }

    @Test
    fun shouldRefreshNarrowSectionWhenSubtreeChangesNotSiblings() {
        val original = OrgParser.parse("""
            * Keep
            keep body
            * Other
            other body
        """.trimIndent())
        val keep = original.sectionForTarget("*Keep")
        assertNotNull(keep)

        val siblingChanged = OrgParser.parse("""
            * Keep
            keep body
            * Other
            other body CHANGED
        """.trimIndent())
        assertFalse(
            "sibling-only edit must not refresh the narrowed Keep section",
            shouldRefreshNarrowSection(keep, siblingChanged.sectionForTarget("*Keep")),
        )

        val subtreeChanged = OrgParser.parse("""
            * Keep
            keep body CHANGED
            * Other
            other body
        """.trimIndent())
        assertTrue(
            "an edit inside the narrowed subtree must refresh",
            shouldRefreshNarrowSection(keep, subtreeChanged.sectionForTarget("*Keep")),
        )

        val nestedChanged = OrgParser.parse("""
            * Keep
            keep body
            ** Child
            new child
            * Other
            other body
        """.trimIndent())
        assertTrue(
            "a new child under the narrowed heading must refresh",
            shouldRefreshNarrowSection(keep, nestedChanged.sectionForTarget("*Keep")),
        )

        assertFalse(
            "a deleted target keeps the current narrowed view",
            shouldRefreshNarrowSection(keep, original.sectionForTarget("*Missing")),
        )
        assertTrue(
            "a newly-resolved section (no previous) should display",
            shouldRefreshNarrowSection(null, keep),
        )
    }

    @Test
    fun isRegexpSearchClassifies() {
        assertTrue(isRegexpSearch("/foo/"))
        assertFalse(isRegexpSearch("foo"))
        assertEquals("foo", parseRegexpSearch("/foo/"))
        assertTrue(isLineNumberSearch("42"))
        assertFalse(isLineNumberSearch("foo"))
    }
}
