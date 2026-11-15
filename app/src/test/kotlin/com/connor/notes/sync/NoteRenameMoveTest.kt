package com.connor.notes.sync

import com.connor.notes.org.OrgParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Rename/move engine: the op behind both entry points (long-press in the
 * files list, the open note's overflow menu — the UI just picks paths and
 * calls the same [NoteRenameMove.execute], so these tests cover the shared
 * behavior; the UI flows are covered by scripts/android-e2e/notes/
 * rename-move.sh).
 *
 * Covers the briefed test list:
 *  - rename: file name only, contents/title bytes untouched
 *  - move to a folder in another part of the tree
 *  - link updates in both forms: a daily note linking down into t/ (from dn/)
 *    and a same-folder link
 *  - plain text mention update
 *  - conflict block leaving BOTH files byte-identical and no rewrites
 *    anywhere
 */
class NoteRenameMoveTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ---- helpers -----------------------------------------------------------

    private fun seed(vararg files: Pair<String, String>) {
        for ((rel, content) in files) {
            val f = File(tmp.root, rel)
            f.parentFile?.mkdirs()
            f.writeText(content)
        }
    }

    private fun read(rel: String): String =
        File(tmp.root, rel).let { if (it.isFile) it.readText() else "<missing>" }

    /** The in-memory writer records every write so a conflict can assert that
     *  NOTHING was written anywhere, not just that files are unchanged. */
    private val written = mutableListOf<String>()

    private fun writer(): suspend (String, String) -> Unit = { path, content ->
        written.add(path)
        val f = File(tmp.root, path)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    private fun notePaths(): List<String> =
        listOrgFiles(tmp.root).map { it.path }

    // ---- pure path helpers -------------------------------------------------

    @Test
    fun normalizeCollapsesDotsAndRejectsEscapes() {
        assertEquals("t/x.org", NoteRenameMove.normalize("dn/../t/x.org"))
        assertEquals("t/x.org", NoteRenameMove.normalize("./t/./x.org"))
        assertEquals("t/x.org", NoteRenameMove.normalize("t//x.org"))
        assertNull(NoteRenameMove.normalize(""))
        assertNull(NoteRenameMove.normalize("/abs/x.org"))
        assertNull(NoteRenameMove.normalize("../x.org"))
        assertNull(NoteRenameMove.normalize("t/../../x.org"))
    }

    @Test
    fun resolveLinkIsRelativeToTheLinkingNoteFolder() {
        // A daily note in dn/ linking down into t/ — `../t/...`, not `t/...`.
        assertEquals("t/x.org", NoteRenameMove.resolveLink("dn", "../t/x.org"))
        assertEquals("t/x.org", NoteRenameMove.resolveLink("t", "x.org"))
        assertEquals("t/x.org", NoteRenameMove.resolveLink("", "t/x.org"))
        assertEquals("t/x.org", NoteRenameMove.resolveLink("dn/sub", "../../t/x.org"))
        assertNull(NoteRenameMove.resolveLink("t", "http://example.com/x.org"))
        assertNull(NoteRenameMove.resolveLink("t", "/etc/x.org"))
        assertNull(NoteRenameMove.resolveLink("t", "../../x.org"))
    }

    @Test
    fun linkTargetIsResolveLinkInverse() {
        assertEquals("../t/x.org", NoteRenameMove.linkTarget("dn", "t/x.org"))
        assertEquals("x.org", NoteRenameMove.linkTarget("t", "t/x.org"))
        assertEquals("t/x.org", NoteRenameMove.linkTarget("", "t/x.org"))
        assertEquals("../../q/x.org", NoteRenameMove.linkTarget("dn/sub", "q/x.org"))
        // Round trip.
        for (from in listOf("", "dn", "t", "resources/css")) {
            for (to in listOf("x.org", "t/x.org", "resources/css/y.org")) {
                assertEquals(to, NoteRenameMove.resolveLink(from, NoteRenameMove.linkTarget(from, to)))
            }
        }
    }

    @Test
    fun foldersListsEveryFolderByFullPathRootFirst() {
        val folders = NoteRenameMove.folders(
            listOf("dn/a.org", "t/x.org", "resources/css/y.org", "root.org", "recipes/cake.org")
        )
        assertEquals(listOf("", "dn", "recipes", "resources", "resources/css", "t"), folders)
    }

    // ---- rename ------------------------------------------------------------

    @Test
    fun renameChangesFileNameOnlyAndRewritesBothLinkFormsPlusBareMention() = runBlocking {
        seed(
            "dn/240101-daily.org" to
                "#+title: Daily\n" +
                "See [[file:../t/zz-target.org][the target note]] first. Plain mention of t/zz-target.org too.\n",
            "t/zz-target.org" to "#+title: Target note\n* ZZ-TARGET HEAD\nbody stays\n",
            "t/zz-sibling.org" to
                "#+title: Sibling\n" +
                "Same folder link [[file:zz-target.org]] and bare mention zz-target.org here.\n",
        )
        val before = read("t/zz-target.org")

        val outcome = NoteRenameMove.execute(
            notesDir = tmp.root,
            oldPath = "t/zz-target.org",
            newPathRaw = "t/zz-renamed.org",
            writeNote = writer(),
        )

        // Name-only rename: same folder, new base.
        assertEquals("t/zz-renamed.org", outcome.newPath)
        assertTrue(outcome.sameFolder)
        assertFalse(File(tmp.root, "t/zz-target.org").exists())
        assertTrue(File(tmp.root, "t/zz-renamed.org").isFile)
        // Contents byte-identical — title and body never touched.
        assertEquals(before, read("t/zz-renamed.org"))

        // Daily note (dn/): the down-into-t link recomputes, label unchanged.
        val daily = read("dn/240101-daily.org")
        assertTrue(daily.contains("[[file:../t/zz-renamed.org][the target note]]"))
        assertFalse(daily.contains("zz-target.org"))
        // Plain text mention (root-relative) follows the rename.
        assertTrue(daily.contains("Plain mention of t/zz-renamed.org too."))

        // Same-folder link recomputes as a bare relative target.
        val sibling = read("t/zz-sibling.org")
        assertTrue(sibling.contains("[[file:zz-renamed.org]]"))
        // Bare-text mention of the old name (same folder) updates too.
        assertTrue(sibling.contains("bare mention zz-renamed.org here"))

        assertEquals(setOf("dn/240101-daily.org", "t/zz-sibling.org"), outcome.updatedNotes.toSet())
    }

    @Test
    fun renameDialogStylePathKeepsExtensionFixed() = runBlocking {
        // The UI appends .org outside the editable field and always qualifies
        // with the note's folder (a bare path would mean the root folder).
        seed("t/one.org" to "content")
        val outcome = NoteRenameMove.execute(
            notesDir = tmp.root, oldPath = "t/one.org", newPathRaw = "t/two.org",
            writeNote = writer(),
        )
        assertEquals("t/two.org", outcome.newPath)
        assertTrue(File(tmp.root, "t/two.org").isFile)
    }

    // ---- move --------------------------------------------------------------

    @Test
    fun moveToAnotherPartOfTheTreeRewritesBothLinkFormsAndPlainMention() = runBlocking {
        seed(
            "dn/240101-daily.org" to
                "#+title: Daily\n" +
                "Down link [[file:../t/zz-target.org][the target note]] and text t/zz-target.org.\n",
            "t/zz-target.org" to "#+title: Target note\n* ZZ-TARGET HEAD\n",
            "t/zz-sibling.org" to "#+title: Sibling\nLink [[file:zz-target.org]] here.\n",
            "q/mentioner.org" to "#+title: Mentioner\nRead t/zz-target.org for details.\n",
        )

        val outcome = NoteRenameMove.execute(
            notesDir = tmp.root,
            oldPath = "t/zz-target.org",
            newPathRaw = "q/zz-target.org",
            writeNote = writer(),
        )

        // The file moved; contents untouched.
        assertFalse(File(tmp.root, "t/zz-target.org").exists())
        assertTrue(File(tmp.root, "q/zz-target.org").isFile)
        assertEquals("#+title: Target note\n* ZZ-TARGET HEAD\n", read("q/zz-target.org"))
        assertFalse(outcome.sameFolder)

        // dn/ daily → q/: `../q/zz-target.org`, label unchanged.
        val daily = read("dn/240101-daily.org")
        assertTrue(daily.contains("[[file:../q/zz-target.org][the target note]]"))
        assertTrue(daily.contains("and text q/zz-target.org."))

        // Same-folder sibling link → now a cross-folder up-level target.
        assertTrue(read("t/zz-sibling.org").contains("[[file:../q/zz-target.org]]"))

        // Plain text mention in q/ (same folder as the destination).
        assertEquals(
            "#+title: Mentioner\nRead q/zz-target.org for details.\n",
            read("q/mentioner.org"),
        )

        assertEquals(setOf("dn/240101-daily.org", "t/zz-sibling.org", "q/mentioner.org"), outcome.updatedNotes.toSet())
    }

    @Test
    fun moveKeepsBareTextMentionsUntouchedWhileRewritingBareLinks() = runBlocking {
        // A bare mention ("zz-target.org") in ANOTHER folder is ambiguous on a
        // move — left alone; the same-folder LINK still recomputes.
        seed(
            "t/zz-target.org" to "content\n",
            "t/zz-sibling.org" to "Link [[file:zz-target.org]] and bare zz-target.org mention.\n",
            "q/other.org" to "bare zz-target.org mention elsewhere\n",
        )
        NoteRenameMove.execute(
            notesDir = tmp.root, oldPath = "t/zz-target.org", newPathRaw = "q/zz-target.org",
            writeNote = writer(),
        )
        val sibling = read("t/zz-sibling.org")
        assertTrue(sibling.contains("[[file:../q/zz-target.org]]"))
        assertTrue(sibling.contains("bare zz-target.org mention"))
        assertTrue(read("q/other.org").contains("bare zz-target.org mention"))
    }

    @Test
    fun linkSearchSuffixAndLabelSurviveARewrite() = runBlocking {
        seed(
            "dn/daily.org" to "See [[file:../t/zz-target.org::*zz head][label stays]] and [[file:../t/zz-target.org]].\n",
            "t/zz-target.org" to "content\n",
        )
        NoteRenameMove.execute(
            notesDir = tmp.root, oldPath = "t/zz-target.org", newPathRaw = "t/zz-renamed.org",
            writeNote = writer(),
        )
        val daily = read("dn/daily.org")
        assertTrue(daily.contains("[[file:../t/zz-renamed.org::*zz head][label stays]]"))
        assertTrue(daily.contains("[[file:../t/zz-renamed.org]]"))
    }

    @Test
    fun longerPathMentionsAndLookalikeNamesAreNotCorrupted() = runBlocking {
        seed(
            "t/zz-target.org" to "content\n",
            "t/lookalike.org" to "keep zzz-target.org and dn/t/zz-target.org and zz-target.org.bak forms\n",
        )
        NoteRenameMove.execute(
            notesDir = tmp.root, oldPath = "t/zz-target.org", newPathRaw = "t/zz-renamed.org",
            writeNote = writer(),
        )
        // "zzz-target.org" embeds the old name after a letter → untouched;
        // "dn/t/zz-target.org" is a different path with '/' before it → untouched;
        // "zz-target.org.bak" continues after .org but starts on a boundary → updated.
        assertEquals(
            "keep zzz-target.org and dn/t/zz-target.org and zz-renamed.org.bak forms\n",
            read("t/lookalike.org"),
        )
    }

    @Test
    fun renameGoesThroughTheRealWritePath() = runBlocking {
        // notesWriter is the app's no-sync write path (FileDataSource.write):
        // the same entry the editor uses. Prove it works on plain files.
        seed(
            "t/a.org" to "#+title: A\n",
            "t/b.org" to "[[file:a.org]]\n",
        )
        NoteRenameMove.execute(
            notesDir = tmp.root, oldPath = "t/a.org", newPathRaw = "t/c.org",
            writeNote = notesWriter(tmp.root, sync = null),
        )
        assertEquals("[[file:c.org]]\n", read("t/b.org"))
        assertEquals("#+title: A\n", read("t/c.org"))
        assertFalse(File(tmp.root, "t/a.org").exists())
    }

    @Test
    fun movedNoteStillParsesAndRenders() = runBlocking {
        seed("t/x.org" to "#+title: X\n* head\npara\n")
        NoteRenameMove.execute(
            notesDir = tmp.root, oldPath = "t/x.org", newPathRaw = "q/y.org",
            writeNote = writer(),
        )
        val doc = OrgParser.parse(read("q/y.org"))
        assertEquals("X", doc.title)
    }

    // ---- conflicts ---------------------------------------------------------

    @Test
    fun renameToExistingNameIsBlockedAndNothingChanges() = runBlocking {
        val target = "#+title: Target\n* ZZ-TARGET HEAD\n"
        val conflict = "existing content\n"
        seed(
            "t/zz-target.org" to target,
            "t/zz-conflict.org" to conflict,
            "dn/daily.org" to "[[file:../t/zz-target.org][link]]\n",
        )
        written.clear()

        val err = runCatching {
            NoteRenameMove.execute(
                notesDir = tmp.root, oldPath = "t/zz-target.org", newPathRaw = "t/zz-conflict.org",
                writeNote = writer(),
            )
        }.exceptionOrNull()

        assertNotNull("expected Blocked", err)
        assertTrue(err is NoteRenameMove.Blocked)
        assertTrue(err!!.message!!.contains("already exists"))
        // Both files byte-identical.
        assertEquals(target, read("t/zz-target.org"))
        assertEquals(conflict, read("t/zz-conflict.org"))
        // No note was written anywhere (no link rewrites, no partial move).
        assertTrue(written.isEmpty())
        assertTrue(read("dn/daily.org").contains("[[file:../t/zz-target.org][link]]"))
    }

    @Test
    fun moveOntoExistingFileInOtherFolderIsBlockedAndNothingChanges() = runBlocking {
        val target = "target content\n"
        seed(
            "t/zz-target.org" to target,
            "q/zz-target.org" to "occupied\n",
            "t/zz-sibling.org" to "[[file:zz-target.org]]\n",
        )
        written.clear()

        val err = runCatching {
            NoteRenameMove.execute(
                notesDir = tmp.root, oldPath = "t/zz-target.org", newPathRaw = "q/zz-target.org",
                writeNote = writer(),
            )
        }.exceptionOrNull()

        assertTrue(err is NoteRenameMove.Blocked)
        assertEquals(target, read("t/zz-target.org"))
        assertEquals("occupied\n", read("q/zz-target.org"))
        assertTrue(written.isEmpty())
        assertTrue(read("t/zz-sibling.org").contains("[[file:zz-target.org]]"))
    }

    @Test
    fun serverSideConflictBlocksEvenWithoutALocalFile() = runBlocking {
        seed("t/zz-target.org" to "content\n")
        val err = runCatching {
            NoteRenameMove.execute(
                notesDir = tmp.root, oldPath = "t/zz-target.org", newPathRaw = "q/zz-target.org",
                writeNote = writer(),
                serverPathExists = { it == "q/zz-target.org" },
            )
        }.exceptionOrNull()
        assertTrue(err is NoteRenameMove.Blocked)
        assertTrue(read("t/zz-target.org") == "content\n")
        assertFalse(File(tmp.root, "q/zz-target.org").exists())
    }

    @Test
    fun samePathAndMissingSourceAreRefused() = runBlocking {
        seed("t/x.org" to "content\n")
        assertTrue(
            runCatching {
                NoteRenameMove.execute(tmp.root, "t/x.org", "t/x.org", writer())
            }.exceptionOrNull() is NoteRenameMove.Blocked
        )
        assertTrue(
            runCatching {
                NoteRenameMove.execute(tmp.root, "t/gone.org", "t/y.org", writer())
            }.exceptionOrNull() is NoteRenameMove.Blocked
        )
    }
}
