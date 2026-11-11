package com.connor.notes.org

import org.junit.Assert.assertEquals
import org.junit.Test

class ProjTagTest {

    @Test fun basicTodoCase() {
        assertEquals(
            "* TODO home app garden beds log :proj:\n",
            normalizeProjPrefix("* TODO proj home app garden beds log\n"),
        )
    }

    @Test fun uppercaseProj() {
        assertEquals(
            "* TODO home app garden beds log :proj:\n",
            normalizeProjPrefix("* TODO PROJ home app garden beds log\n"),
        )
    }

    @Test fun mixedCaseProj() {
        assertEquals(
            "* TODO some title :proj:\n",
            normalizeProjPrefix("* TODO Proj some title\n"),
        )
    }

    @Test fun noTodoHeading() {
        assertEquals(
            "** podcast queue script :proj:\n",
            normalizeProjPrefix("** example podcast queue script\n"),
        )
    }

    @Test fun otherTodoKeywords() {
        assertEquals(
            "* SOMEDAY later thing :proj:\n",
            normalizeProjPrefix("* SOMEDAY proj later thing\n"),
        )
        assertEquals(
            "* NEXT queued thing :proj:\n",
            normalizeProjPrefix("* NEXT proj queued thing\n"),
        )
        assertEquals(
            "* WAITING blocked thing :proj:\n",
            normalizeProjPrefix("* WAITING proj blocked thing\n"),
        )
    }

    @Test fun existingTagGroupMerges() {
        assertEquals(
            "* TODO some title :work:proj:\n",
            normalizeProjPrefix("* TODO proj some title :work:\n"),
        )
    }

    @Test fun alreadyTaggedNoDuplicate() {
        assertEquals(
            "* TODO some title :proj:\n",
            normalizeProjPrefix("* TODO proj some title :proj:\n"),
        )
        // A proj tag in any case is canonicalized to lowercase, not duplicated.
        assertEquals(
            "* TODO some title :work:proj:\n",
            normalizeProjPrefix("* TODO proj some title :work:PROJ:\n"),
        )
    }

    @Test fun fullyTaggedHeadingUntouched() {
        val input = "* TODO Bitwarden integration for Muse :proj:\n"
        assertEquals(input, normalizeProjPrefix(input))
    }

    @Test fun projectFullWordUntouched() {
        val input = "* TODO keep build secrets from the z store\n" +
            "* TODO project timeline for the rollout\n"
        assertEquals(input, normalizeProjPrefix(input))
    }

    @Test fun bodyTextUntouched() {
        val input = "* TODO a normal task\n" +
            "proj is the first word of this body line\n" +
            "- proj in a list item\n" +
            "Some prose about a proj heading\n"
        assertEquals(input, normalizeProjPrefix(input))
    }

    @Test fun incompleteHeadingUntouched() {
        assertEquals("* TODO proj\n", normalizeProjPrefix("* TODO proj\n"))
        assertEquals("* TODO proj \n", normalizeProjPrefix("* TODO proj \n"))
        assertEquals("* proj\n", normalizeProjPrefix("* proj\n"))
        // A trailing tag group alone is not a title.
        assertEquals("* TODO proj :work:\n", normalizeProjPrefix("* TODO proj :work:\n"))
    }

    @Test fun srcBlockContentsUntouched() {
        val input = "#+BEGIN_SRC org\n" +
            "* TODO proj example heading inside src\n" +
            "#+END_SRC\n" +
            "* TODO proj real heading\n"
        val expected = "#+BEGIN_SRC org\n" +
            "* TODO proj example heading inside src\n" +
            "#+END_SRC\n" +
            "* TODO real heading :proj:\n"
        assertEquals(expected, normalizeProjPrefix(input))
    }

    @Test fun exampleAndExportBlockContentsUntouched() {
        val input = "#+BEGIN_EXAMPLE\n" +
            "* TODO proj inside example\n" +
            "#+END_EXAMPLE\n" +
            "#+begin_export html\n" +
            "* TODO proj inside export\n" +
            "#+end_export\n" +
            "* TODO proj outside :proj:\n"
        val expected = "#+BEGIN_EXAMPLE\n" +
            "* TODO proj inside example\n" +
            "#+END_EXAMPLE\n" +
            "#+begin_export html\n" +
            "* TODO proj inside export\n" +
            "#+end_export\n" +
            "* TODO outside :proj:\n"
        assertEquals(expected, normalizeProjPrefix(input))
    }

    @Test fun multipleHeadingsInOneFile() {
        val input = "* TODO proj first project\n" +
            "body text\n" +
            "** TODO proj second project :home:\n" +
            "* DONE proj closed project\n" +
            "* TODO an ordinary task\n"
        val expected = "* TODO first project :proj:\n" +
            "body text\n" +
            "** TODO second project :home:proj:\n" +
            // DONE is not in the shorthand keyword set, so proj here is a
            // title word and the heading is left as typed.
            "* DONE proj closed project\n" +
            "* TODO an ordinary task\n"
        assertEquals(expected, normalizeProjPrefix(input))
    }

    @Test fun trailingWhitespaceTrimmed() {
        assertEquals(
            "* TODO some title :proj:\n",
            normalizeProjPrefix("* TODO proj some title   \n"),
        )
    }

    @Test fun projSubstringWordsUntouched() {
        // Only the exact token counts, never a word merely starting with it.
        val input = "* TODO projectx thing\n* TODO projection mapping\n"
        assertEquals(input, normalizeProjPrefix(input))
    }

    @Test fun idempotent() {
        val input = "* TODO proj home app garden beds log\n" +
            "* TODO proj tagged :work:\n" +
            "** proj nested\n" +
            "body proj line\n"
        val once = normalizeProjPrefix(input)
        assertEquals(once, normalizeProjPrefix(once))
    }

    @Test fun emptyAndUnrelatedUnchanged() {
        assertEquals("", normalizeProjPrefix(""))
        val input = "* TODO buy milk\nNo projects here.\n"
        assertEquals(input, normalizeProjPrefix(input))
    }
}
