package com.connor.notes.ui.agenda

import com.connor.notes.org.OrgParser
import com.connor.notes.org.TodoEntry
import com.connor.notes.org.todoEntries
import com.connor.notes.sync.NoteEntry

/** Note folders excluded from the agenda, mirroring Emacs'
 *  `me/collect-org-agenda-files` skip list: `s/` holds saved-article dumps
 *  with no actionable TODOs; `.git/` is the repo metadata. Paths are relative
 *  to the notes vault root (the same relpaths the sync engine stores). */
val AGENDA_SKIP_PREFIXES = listOf("s/", ".git/")

private val AGENDA_ORDER = compareBy<TodoEntry>({ it.keyword.lowercase() })
    .thenBy({ it.sourcePath }).thenBy({ it.line })

/**
 * The Agenda tab's scan: every active TODO headline across the vault, in
 * list order — the Emacs `org-todo-list` set.
 *
 * Two things keep it cheap, both measured on the vault this ships against
 * (~1.8k notes, 2.7 MB; see [OrgParser.mayHaveActiveTodo]):
 *
 *  - **Gate before parse.** A note is fully parsed only when a line scan
 *    says it can hold an active TODO keyword. 79% of the bytes never are.
 *  - **Per-note cache.** A note whose (mtime, size) are unchanged since
 *    the last scan contributes its remembered entries without being read.
 *    Every tab activation, resume and post-edit reload re-scans; with an
 *    unchanged vault that is a directory listing and nothing else.
 *
 * Confined to one scan at a time (AgendaViewModel runs it single-flight),
 * so the cache needs no synchronisation.
 */
class TodoScan {
    /** One scan's outcome. [files] = notes considered after the skip
     *  folders = [cached] + [gated] + [parsed] (+ any that could not be
     *  read). [gated] notes had no active TODO keyword and were never
     *  parsed; [parsed] ones were. */
    class Result(
        val entries: List<TodoEntry>,
        val files: Int,
        val cached: Int,
        val gated: Int,
        val parsed: Int,
    )

    private class Cached(val modified: Long, val size: Long, val entries: List<TodoEntry>)

    private val cache = HashMap<String, Cached>()

    fun scan(notes: List<NoteEntry>): Result {
        val all = ArrayList<TodoEntry>()
        val seen = HashSet<String>(notes.size)
        var files = 0
        var cached = 0
        var gated = 0
        var parsed = 0
        for (note in notes) {
            if (AGENDA_SKIP_PREFIXES.any { note.path.startsWith(it) }) continue
            files++
            seen += note.path
            val hit = cache[note.path]
            if (hit != null && hit.modified == note.modified && hit.size == note.size) {
                all += hit.entries
                cached++
                continue
            }
            val text = try { note.file.readText() } catch (_: Exception) { continue }
            // A note that fails the gate is remembered as empty, so the next
            // scan does not read it again either.
            val entries = try {
                if (OrgParser.mayHaveActiveTodo(text)) {
                    parsed++
                    OrgParser.parse(text).todoEntries(note.path, text)
                } else {
                    gated++
                    emptyList()
                }
            } catch (_: Exception) { continue } // unreadable / unparseable now; retry next scan
            cache[note.path] = Cached(note.modified, note.size, entries)
            all += entries
        }
        // Notes deleted, moved or newly skipped since the last scan.
        cache.keys.retainAll(seen)
        all.sortWith(AGENDA_ORDER)
        return Result(all, files, cached, gated, parsed)
    }
}
