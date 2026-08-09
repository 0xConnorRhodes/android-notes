package com.connor.notes.note

import com.connor.notes.NotesApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Task-note convention mirroring Emacs `me/new-task`: a new file under
 *  `$NOTES_DIR/t/<yymmdd>-<hhmmss>.org`, seeded with a level-1 TODO headline
 *  and an empty dash list item. The editor caret starts after `- ` so the
 *  first bullet is ready to type. */
object TaskNote {
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyMMdd-HHmmss")

    /** Seed buffer: H1 with TODO status, then a dash list line. Trailing
     *  spaces after `TODO` and `-` match the Emacs insert so the caret sits
     *  ready for a title / first bullet. */
    const val SEED = "* TODO \n- "

    /** Caret offset after the seed's `- ` (end of [SEED]). */
    val CARET: Int = SEED.length

    fun pathFor(now: LocalDateTime = LocalDateTime.now()): String =
        "t/" + now.format(STAMP) + ".org"

    /** Create a seeded task note on disk and return its relative path. */
    suspend fun create(app: NotesApp): String {
        val path = pathFor()
        val sync = app.sync
        withContext(Dispatchers.IO) {
            if (sync != null) {
                sync.createNote(path, SEED)
            } else {
                val file = File(app.notesDir, path)
                file.parentFile?.mkdirs()
                if (!file.exists()) file.writeText(SEED)
            }
        }
        return path
    }
}
