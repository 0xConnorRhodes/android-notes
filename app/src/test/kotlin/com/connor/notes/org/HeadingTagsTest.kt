package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class HeadingTagsTest {

    private val worked = "*** data types :python:\nbody text here\n*** other :data_types:strings:\n"

    @Test fun collectAllTagsInOrderNoDuplicates() {
        assertEquals(listOf("python", "data_types", "strings"), HeadingTags.collectTags(worked))
        assertEquals(listOf("a", "b"), HeadingTags.collectTags("* x :a:b:\n* y :b:a:c:\n".replace(":c:", ":")))
        assertEquals(emptyList<String>(), HeadingTags.collectTags("* x\nplain :notatag:\n"))
        assertEquals(listOf("mobile-capture"), HeadingTags.collectTags("* x :mobile-capture:\n"))
    }

    @Test fun collectLeg1SeedExact() {
        val content = "* donor :data_types:strings:\n*** data types :python:\nbody text here"
        assertEquals(listOf("data_types", "strings", "python"), HeadingTags.collectTags(content))
    }

    @Test fun targetFromBodyAndHeadingLine() {
        val bodyCursor = worked.indexOf("body text") + 3
        assertEquals(listOf("python"), HeadingTags.targetHeading(worked, bodyCursor)?.tags)
        val onHeading = worked.indexOf("data types") + 2
        assertEquals(listOf("python"), HeadingTags.targetHeading(worked, onHeading)?.tags)
        val secondBody = worked.length - 1
        assertEquals(listOf("data_types", "strings"), HeadingTags.targetHeading(worked, secondBody)?.tags)
    }

    @Test fun targetBeforeFirstHeadingIsNull() {
        val content = "preamble\n* head :a:\nbody\n"
        assertNull(HeadingTags.targetHeading(content, 3))
        assertNull(HeadingTags.applyTags(content, 3, listOf("b")))
    }

    @Test fun workedExampleBodyCursor() {
        val cursor = worked.indexOf("body text") + 4
        val applied = HeadingTags.applyTags(worked, cursor, listOf("data_types", "strings", "newtag"))!!
        assertEquals(
            "*** data types :python:data_types:strings:newtag:\nbody text here\n*** other :data_types:strings:\n",
            applied.text,
        )
        // Cursor stays on the same body character.
        assertEquals(worked[cursor], applied.text[applied.cursor])
        assertEquals(cursor + ":data_types:strings:newtag".length, applied.cursor)
    }

    @Test fun workedExampleUntaggedHeading() {
        val content = "*** sorting algorithms"
        val applied = HeadingTags.applyTags(content, content.length, listOf("loops"))!!
        assertEquals("*** sorting algorithms :loops:", applied.text)
    }

    @Test fun appendsInCheckOrderPreservingExistingOrder() {
        val content = "* h :b:a:\nx\n"
        val applied = HeadingTags.applyTags(content, 12, listOf("z", "y"))!!
        assertEquals("* h :b:a:z:y:\nx\n", applied.text)
    }

    @Test fun noDuplicatesAgainstHeadingOrWithinSelection() {
        val content = "* h :python:\nx\n"
        assertNull(HeadingTags.applyTags(content, 12, listOf("python", "PYTHON")))
        val applied = HeadingTags.applyTags(content, 12, listOf("python", "new", "new"))!!
        assertEquals("* h :python:new:\nx\n", applied.text)
        assertEquals(1, applied.text.split(":python:").size - 1)
    }

    @Test fun headingCursorDoesNotMove() {
        val content = "*** sorting algorithms"
        val applied = HeadingTags.applyTags(content, 5, listOf("loops"))!!
        assertEquals(5, applied.cursor)
    }

    @Test fun fuzzySeparatorInsensitive() {
        assertTrue(HeadingTags.tagFuzzyMatches("data", "data_types"))
        assertTrue(HeadingTags.tagFuzzyMatches("datatypes", "data_types"))
        assertTrue(HeadingTags.tagFuzzyMatches("data_types", "data_types"))
        assertTrue(HeadingTags.tagFuzzyMatches("dtyp", "data_types"))
        assertTrue(HeadingTags.tagFuzzyMatches("", "anything"))
        assertFalse(HeadingTags.tagFuzzyMatches("xyz", "data_types"))
        assertFalse(HeadingTags.tagFuzzyMatches("stringsx", "strings"))
    }

    @Test fun normalizeTagRules() {
        assertEquals("newtag", HeadingTags.normalizeTag("  newtag "))
        assertEquals("my_tag", HeadingTags.normalizeTag("my tag"))
        assertEquals("a-b", HeadingTags.normalizeTag(":a-b:"))
        assertNull(HeadingTags.normalizeTag(""))
        assertNull(HeadingTags.normalizeTag("a:b"))
        assertNull(HeadingTags.normalizeTag("a/b"))
    }
}
