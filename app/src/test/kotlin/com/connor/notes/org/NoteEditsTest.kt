package com.connor.notes.org

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections

/** Several Agenda taps in quick succession, each against the task list as it
 *  was BEFORE the previous tap's re-scan: every tap applies to its own task,
 *  exactly once, and nothing else in the note changes. This is the
 *  2026-11-28 failure (taps ignored, or a different task cycled, right after
 *  marking one done) driven on the JVM instead of the emulator. */
class NoteEditsTest {

    @get:Rule val tmp = TemporaryFolder()

    /** A note the serializer rewrites on its first edit (blank lines between
     *  sections, a lower-case #+title), so every task below the first edit
     *  moves. */
    private val note = """
        #+title: tap after done

        * TODO Alpha task
        body

        * Plain heading

        *** DONE buy milk
        *** TODO buy milk

        * TODO Gamma task

        * TODO Delta task
    """.trimIndent()

    /** `stars title` for every headline, keyword dropped: what must not change. */
    private fun headlines(text: String): List<String> = NativeLineReader.lines(text)
        .filter { Regex("^\\*+ ").containsMatchIn(it) }
        .map { it.replace(Regex("^(\\*+) (TODO|NEXT|DONE) "), "$1 ") }

    /** `stars keyword title` for every headline with a keyword. */
    private fun states(text: String): List<String> = NativeLineReader.lines(text)
        .filter { Regex("^\\*+ (TODO|NEXT|DONE) ").containsMatchIn(it) }

    private fun cycled(doc: OrgDocument, section: OrgSection): OrgDocument {
        val headline = section.headline!!.withCycledTodo(doc.todoSettings)
        val edited = doc.replaceNode(section, OrgSection(headline, section.body)) as OrgDocument
        return recalculateHeadlineStats(edited, headline)
    }

    /** Fire [taps] with no wait between them; each reads, edits and writes
     *  [file] the way AgendaViewModel.editNote does. */
    private suspend fun tapAll(file: File, taps: List<TodoEntry>): List<NoteEdits.Outcome> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val edits = NoteEdits(scope)
        val outcomes = Collections.synchronizedList(ArrayList<NoteEdits.Outcome>())
        taps.map { e ->
            edits.submit(
                read = { file.readText() },
                write = { file.writeText(it) },
                edit = { doc -> doc.findSection(e.ref)?.let { cycled(doc, it) } },
                onOutcome = { outcomes += it },
            )
        }.joinAll()
        return outcomes.toList()
    }

    @Test
    fun tapsInQuickSuccessionEachChangeExactlyTheirOwnTask() = runBlocking {
        val file = File(tmp.root, "dn/x.org").apply { parentFile!!.mkdirs(); writeText(note) }
        val stale = OrgParser.parse(note).todoEntries("dn/x.org", note) // the list, scanned once
        assertEquals(listOf("Alpha task", "buy milk", "Gamma task", "Delta task"), stale.map { it.title })

        val outcomes = tapAll(file, listOf(stale[2], stale[0], stale[3], stale[1]))

        val after = file.readText()
        assertEquals(4, outcomes.size)
        assertTrue(outcomes.all { it is NoteEdits.Outcome.Edited })
        assertEquals(headlines(note), headlines(after))            // no heading lost, added or retitled
        assertEquals(
            listOf("* DONE Alpha task", "*** DONE buy milk", "*** DONE buy milk", "* DONE Gamma task", "* DONE Delta task"),
            states(after),
        )
        assertEquals(0, OrgParser.parse(after).todoEntries("dn/x.org", after).size)
        // The serializer's rewrite really did move the later tasks.
        assertTrue(NativeLineReader.lines(after).size < NativeLineReader.lines(note).size)
    }

    @Test
    fun theSameTaskTappedTwiceCyclesTwice() = runBlocking {
        val file = File(tmp.root, "dn/x.org").apply { parentFile!!.mkdirs(); writeText(note) }
        val stale = OrgParser.parse(note).todoEntries("dn/x.org", note)
        val outcomes = tapAll(file, listOf(stale[2], stale[2])) // TODO -> DONE -> no keyword

        assertEquals(2, outcomes.count { it is NoteEdits.Outcome.Edited })
        val after = file.readText()
        assertEquals("* Gamma task", headlines(after).single { it.contains("Gamma") })
        assertTrue(states(after).none { it.contains("Gamma") })
    }

    @Test
    fun aTaskThatIsGoneIsReportedNotWritten() = runBlocking {
        val file = File(tmp.root, "dn/x.org").apply { parentFile!!.mkdirs(); writeText(note) }
        val stale = OrgParser.parse(note).todoEntries("dn/x.org", note)
        file.writeText(note.replace("* TODO Delta task", "* TODO Delta task renamed"))
        val outcomes = tapAll(file, listOf(stale[3], stale[0]))

        assertEquals(1, outcomes.count { it is NoteEdits.Outcome.Nothing })
        assertEquals(1, outcomes.count { it is NoteEdits.Outcome.Edited })
        val after = file.readText()
        assertTrue(after.contains("* TODO Delta task renamed"))
        assertTrue(after.contains("* DONE Alpha task"))
    }
}
