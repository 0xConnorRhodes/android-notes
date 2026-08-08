package com.connor.notes.org

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagsTest {
    @Test fun headlineTrailingTag() {
        assertTrue(hasTag("* Inbox :mobile-capture:", "mobile-capture"))
    }

    @Test fun headlineMultipleTags() {
        assertTrue(hasTag("* Foo :work:mobile-capture:inbox:", "mobile-capture"))
    }

    @Test fun filetagsDocumentTag() {
        assertTrue(hasTag("#+FILETAGS: :mobile-capture:picks:\n* Foo", "mobile-capture"))
    }

    @Test fun nestedHeadlineTag() {
        assertTrue(hasTag("* Top\n** Inbox :mobile-capture:", "mobile-capture"))
    }

    @Test fun noTagPresent() {
        assertFalse(hasTag("* Inbox :work:\n** Sub :inbox:", "mobile-capture"))
    }

    @Test fun caseInsensitive() {
        assertTrue(hasTag("* Foo :Mobile-Capture:", "mobile-capture"))
        assertTrue(hasTag("* Foo :mobile-capture:", "MOBILE-CAPTURE"))
    }

    @Test fun hyphenatedTagRejectedByParserButDetectedByScan() {
        // The parser's tag regex forbids '-', but hasTag scans text and must
        // still find hyphenated tags.
        assertTrue(hasTag("* Picks :mobile-capture:", "mobile-capture"))
    }

    @Test fun trailingColonInTextIsNotATag() {
        // "something:" with no leading space-colon is not a tag group.
        assertFalse(hasTag("* Note: something:", "something"))
    }

    @Test fun emptyContent() {
        assertFalse(hasTag("", "mobile-capture"))
    }

    @Test fun emptyTagIsFalse() {
        assertFalse(hasTag("* Foo :mobile-capture:", ""))
    }
}
