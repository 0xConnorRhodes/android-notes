package com.connor.notes.org

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Whole-note edits, one at a time. The Agenda's cycle / schedule / refile
 * each re-read the note, change one heading and serialize the WHOLE document
 * back ([OrgSerializer]), so two of them a few ms apart used to both read the
 * pre-edit text and the second write reverted the first (2026-11-28). Here
 * every edit runs under one lock: it reads the note as it is on disk NOW,
 * hands the parsed document to the caller's change, and writes the result
 * before the next edit starts. Nothing between the read and the write can
 * interleave, so each change builds on the previous one.
 */
class NoteEdits(private val scope: CoroutineScope) {

    sealed class Outcome {
        /** [doc] was serialized to [text] and handed to the write. */
        class Edited(val doc: OrgDocument, val text: String) : Outcome()
        /** The change found nothing to write (the heading was not there). */
        object Nothing : Outcome()
        class Failed(val error: Exception) : Outcome()
    }

    private val lock = Mutex()

    /** Queue one edit of a note. [read] and [write] are the note's storage
     *  (a [com.connor.notes.sync.FileDataSource], a file); the document is
     *  parsed with default visibility applied and everything expanded.
     *  [prepare] sees the fresh document before the change (the Agenda copies
     *  fold state into it); [edit] returns the changed document or null for
     *  nothing to do. [onOutcome] runs once the outcome is known — before
     *  the write for [Outcome.Edited]. The returned job completes after the
     *  write. */
    fun submit(
        read: suspend () -> String,
        write: suspend (String) -> Unit,
        edit: (OrgDocument) -> OrgDocument?,
        prepare: (OrgDocument) -> Unit = {},
        onOutcome: (Outcome) -> Unit,
    ): Job = scope.launch {
        lock.withLock {
            try {
                val fresh = withContext(Dispatchers.Default) { parseExpanded(read()) }
                prepare(fresh)
                val next = withContext(Dispatchers.Default) { edit(fresh) }
                if (next == null) {
                    onOutcome(Outcome.Nothing)
                    return@withLock
                }
                val text = withContext(Dispatchers.Default) { OrgSerializer.serialize(next) }
                onOutcome(Outcome.Edited(next, text))
                write(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onOutcome(Outcome.Failed(e))
            }
        }
    }
}
