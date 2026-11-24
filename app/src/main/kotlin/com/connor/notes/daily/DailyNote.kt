package com.connor.notes.daily

import com.connor.notes.NotesApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The daily-note convention, mirroring the desktop: notes live at
 *  `dn/<yymmdd>.org` (stamp = `%y%m%d`, e.g. `240103` for 2024-12-01), rendered
 *  from the desktop's daily-note
 *  template by the desktop cron and then propagated to CouchDB by
 *  the desktop sync daemon. The desktop only *opens* them; it never creates.
 *
 *  The phone has no such cron — it is a pure sync consumer — so the launcher
 *  "Daily Note" shortcut opens today's note and, if it has not synced yet,
 *  seeds a templated placeholder so the shortcut is never a dead end. The
 *  placeholder is byte-for-byte what the server would have written, so the
 *  next sync pull of the real note is a no-op overwrite (identical hash); only
 *  a user edit before that first pull can push the placeholder as a new doc. */
object DailyNote {
    /** `%y%m%d` stamp, matching the desktop template's stamp. */
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyMMdd")

    /** `%Y-%m-%d %A` title date, matching the `{{date}}` substitution. */
    private val TITLE: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd EEEE", Locale.getDefault())

    /** Today's relative path under the synced notes dir, e.g. `dn/240103.org`. */
    fun pathFor(date: LocalDate = LocalDate.now()): String =
        "dn/" + date.format(STAMP) + ".org"

    /** Ensure today's daily note exists on disk and return its relative path.
     *  If the file is already present (synced), this is a no-op. Otherwise it
     *  writes the template rendered for today, so the document view loads
     *  cleanly; the next sync pull overwrites it with the server's copy. */
    suspend fun ensureToday(app: NotesApp): String {
        val path = pathFor()
        val sync = app.sync
        val file = (sync?.localFile(path)) ?: File(app.notesDir, path)
        if (!file.exists()) {
            // Best-effort: pull pending server changes first so today's note
            // (the cron writes it ahead of time) materializes locally and we
            // don't seed a placeholder that would race the server doc on push.
            // The push-side by_path lookup is the load-bearing guard; this only
            // shrinks how often it is needed. Ignore failure (offline) — the
            // placeholder + by_path adoption still keep things consistent.
            runCatching { sync?.pullOnce() }
            if (!file.exists()) {
                withContext(Dispatchers.IO) {
                    file.parentFile?.mkdirs()
                    if (!file.exists()) file.writeText(render(LocalDate.now()))
                }
                com.connor.notes.telemetry.Telemetry.event("daily_note_created", mapOf("path" to path))
                com.connor.notes.notifications.AgendaAlarms.refreshSoon()
            }
        }
        return path
    }

    /** Render the daily-note template for [date], matching
     *  `daily-note-template.org` byte-for-byte (trailing bullet spaces and
     *  final newline included) so a phone-seeded placeholder hashes identically
     *  to the server's cron-created note. */
    private fun render(date: LocalDate): String = buildString {
        append("#+title: ").append(date.format(TITLE)).append("\n")
        append("\n")
        val y = date.minusDays(1).format(STAMP)
        val t = date.plusDays(1).format(STAMP)
        append("[[file:").append(y).append(".org][Yesterday]] | ")
        append("[[file:").append(t).append(".org][Tomorrow]]\n")
        append("\n")
        append("* Thoughts\n")
        append("** I'm grateful for\n")
        append("- \n")
        append("\n")
        append("* Today I *get* to\n")
        append("** meetings\n")
        append("- \n")
        append("\n")
        append("** target tasks\n")
        append("- [ ] \n")
        append("\n")
        append("** I could also\n")
        append("- [ ] \n")
        append("\n")
        append("* Daily Log\n")
        append("** Today I accomplished\n")
        append("- \n")
        append("\n")
        append("** Today was great because\n")
        append("- \n")
    }
}
