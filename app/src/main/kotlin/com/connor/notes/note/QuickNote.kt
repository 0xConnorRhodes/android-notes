package com.connor.notes.note

import com.connor.notes.NotesApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Quick-note convention mirroring Emacs `me/new-quick-note` (SPC m m):
 *  `$NOTES_DIR/q/<yymmdd>-<hhmmss>.org`, created empty, no name prompt. */
object QuickNote {
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyMMdd-HHmmss")

    fun pathFor(now: LocalDateTime = LocalDateTime.now()): String =
        "q/" + now.format(STAMP) + ".org"

    /** Create an empty quick note on disk and return its relative path. */
    suspend fun create(app: NotesApp): String {
        val path = pathFor()
        val sync = app.sync
        withContext(Dispatchers.IO) {
            if (sync != null) {
                sync.createNote(path)
            } else {
                val file = File(app.notesDir, path)
                file.parentFile?.mkdirs()
                if (!file.exists()) file.writeText("")
            }
        }
        return path
    }
}
