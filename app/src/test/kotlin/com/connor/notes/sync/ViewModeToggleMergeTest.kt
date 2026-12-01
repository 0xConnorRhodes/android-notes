package com.connor.notes.sync

import com.connor.notes.org.OrgDocument
import com.connor.notes.org.OrgListItem
import com.connor.notes.org.OrgList
import com.connor.notes.org.OrgNode
import com.connor.notes.org.OrgParser
import com.connor.notes.org.OrgSection
import com.connor.notes.org.OrgSerializer
import com.connor.notes.org.CheckboxState
import com.connor.notes.org.recalculateListStats
import com.connor.notes.org.replaceNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A checkbox toggled in view mode while another device changed the note. The
 * toggle is saved through [OrgSerializer], which also normalizes the file
 * (keyword upcased, a blank line after every paragraph and at the end). What
 * the 3-way merge then sees depends on the note's starting form, so both are
 * pinned here: they are the behavior the cold-start-cache scenario asserts.
 */
class ViewModeToggleMergeTest {

    private val append = "* Remote append\nREMOTE-APPEND\n"

    /** What DocumentViewModel.toggleCheckbox writes: toggle, recalc, serialize. */
    private fun toggledMarkup(source: String): String {
        val doc = OrgParser.parse(source)
        val item = firstCheckbox(doc) ?: error("no checkbox in fixture")
        val done = OrgListItem(item.bullet, item.counter, CheckboxState.done, item.content, item.body, item.tag)
        return OrgSerializer.serialize(recalculateListStats(doc.replaceNode(item, done) as OrgDocument, done))
    }

    private fun firstCheckbox(node: OrgNode): OrgListItem? {
        if (node is OrgList) return node.items.firstOrNull { it.checkbox != null }
        var found: OrgListItem? = null
        if (node is OrgSection) {
            for (child in node.body) { found = firstCheckbox(child); if (found != null) return found }
        }
        if (node is OrgDocument) {
            for (s in node.sections) { found = firstCheckbox(s); if (found != null) return found }
        }
        return found
    }

    @Test
    fun toggleOnANoteAlreadyInTheAppsFormMergesCleanlyWithARemoteAppend() {
        // The form the app itself writes after any structural edit.
        val base = "#+TITLE: csalpha\n* Alpha\nSYNCED-ALPHA\n\n- [ ] cached todo\n* Tail\nunchanged tail\n\n"
        val ours = toggledMarkup(base)

        val lines = ours.lines().filterIndexed { i, l -> base.lines().getOrNull(i) != l }
        assertEquals("the save changes exactly the checkbox line", listOf("- [X] cached todo"), lines)

        val merged = merge3(base, ours, base + append, MergePolicy.markers)
        assertFalse("no markers: the edits are a world apart", merged.hadConflict)
        assertTrue(merged.content.contains("- [X] cached todo"))
        assertTrue(merged.content.contains("REMOTE-APPEND"))
    }

    @Test
    fun toggleOnACompactNoteOverlapsARemoteAppendAndSurfacesTheConflict() {
        // Never structurally edited on this device: compact, as another
        // client wrote it. The save's trailing blank line lands where the
        // remote append does. Existing conflict behavior, not a loss: both
        // sides end up inside the markers, and the caller snapshots theirs.
        val base = "#+title: cscompact\n* Compact\nCOMPACT-CACHED\n- [ ] compact todo\n"
        val ours = toggledMarkup(base)
        assertTrue("normalization is part of the save", ours.startsWith("#+TITLE: "))

        val merged = merge3(base, ours, base + append, MergePolicy.markers)
        assertTrue(merged.hadConflict)
        val text = merged.content
        assertTrue(text.contains("<<<<<<< (ours)"))
        assertTrue("the edit is inside the markers", text.contains("- [X] compact todo"))
        assertTrue("so is the remote side", text.contains("REMOTE-APPEND"))
        assertFalse("the remote line is not duplicated outside the markers",
            Regex("(?s)<<<<<<< \\(ours\\).*?>>>>>>> \\(theirs\\)").replace(text, "").contains("REMOTE-APPEND"))
    }
}
