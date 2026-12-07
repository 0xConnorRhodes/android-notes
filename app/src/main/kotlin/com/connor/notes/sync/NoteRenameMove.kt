package com.connor.notes.sync

import com.connor.notes.org.relativeFileTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Rename / move of a note FILE, with cross-note reference updates.
 *
 * A rename changes the file name only (the `.org` extension is fixed by the
 * UI); a move changes the folder only. The note's bytes are never touched —
 * the same content is written to the new path and the old file is deleted.
 *
 * Links and plain-text mentions of the moved note in OTHER notes are rewritten
 * by [execute] before the file itself moves:
 *
 *  - org file links (`[[file:tasks/x.org][label]]`, `[[./x.org]]`, bare relative
 *    `[[x.org]]`) whose target RESOLVES (relative to the linking note's own
 *    folder, Emacs-style) to the old path get their target recomputed as the
 *    correct relative path from that same folder to the new path. Labels and
 *    `::*heading` search suffixes are preserved.
 *  - plain text mentions of the old path (root-relative, e.g. `tasks/x.org`, and
 *    the bare file name when the folder did not change) are replaced with the
 *    new path — but only OUTSIDE link spans, so link labels are never touched.
 *
 * Conflicts block: if the target path already exists — locally or, when a
 * [serverPathExists] probe is provided, on the server — [execute] throws
 * [Blocked] and NOTHING is written anywhere.
 *
 * All writes go through the caller-provided [writeNote] so the move and every
 * link fix ride the app's ordinary write path ([FileDataSource.write] →
 * [CouchSync.pushLocal]); with a null sync engine (e2e opt-out, cold start)
 * the same code degrades to plain local file writes.
 */
object NoteRenameMove {

    /** The rename/move was refused before anything was written. */
    class Blocked(message: String) : Exception(message)

    data class Outcome(
        val oldPath: String,
        val newPath: String,
        /** Other notes whose content was rewritten (relative paths). */
        val updatedNotes: List<String>,
    ) {
        /** True when the folder stayed the same (name-only rename). */
        val sameFolder: Boolean get() = dirOf(oldPath) == dirOf(newPath)
    }

    // ---- pure path helpers -------------------------------------------------

    /** Normalize a root-relative path: collapse `.`/`..`, drop empty segments.
     *  Returns null when the path is empty, absolute, or escapes the root. */
    fun normalize(path: String): String? {
        val trimmed = path.trim().removePrefix("./")
        if (trimmed.isEmpty() || trimmed.startsWith("/")) return null
        val out = ArrayDeque<String>()
        for (seg in trimmed.split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (out.isEmpty()) return null else out.removeLast()
                else -> out.addLast(seg)
            }
        }
        return if (out.isEmpty()) null else out.joinToString("/")
    }

    /** Folder part of a relative path: `"tasks/x.org" → "tasks"`, `"x.org" → ""`. */
    fun dirOf(path: String): String = path.substringBeforeLast('/', "")

    /** File name part of a relative path: `"tasks/x.org" → "x.org"`. */
    fun baseOf(path: String): String = path.substringAfterLast('/')

    /** Resolve a link TARGET the way Emacs/the original app do — relative to the linking
     *  note's own folder, not the notes root. Returns the normalized
     *  root-relative path, or null for absolute/external/escaping targets. */
    fun resolveLink(fromDir: String, target: String): String? {
        val t = target.trim()
        if (t.startsWith("/")) return null
        if (t.contains("://")) return null
        val joined = if (fromDir.isEmpty()) t else "$fromDir/$t"
        return normalize(joined)
    }

    /** Inverse of [resolveLink]: the link target to write into a note living
     *  in [fromDir] so it points at [toPath] (both root-relative). */
    fun linkTarget(fromDir: String, toPath: String): String {
        val from = if (fromDir.isEmpty()) emptyList() else fromDir.split('/')
        val to = toPath.split('/')
        var common = 0
        while (common < from.size && common < to.size && from[common] == to[common]) common++
        val ups = from.size - common
        val down = to.drop(common)
        val parts = List(ups) { ".." } + down
        return parts.joinToString("/").ifEmpty { baseOf(toPath) }
    }

    /** Every folder in the tree spanned by [paths], root first, then each
     *  folder by its full path (intermediate folders included even when no
     *  note lives directly inside them). */
    fun folders(paths: Collection<String>): List<String> {
        val seen = sortedSetOf<String>()
        for (p in paths) {
            var dir = dirOf(p)
            if (dir.isEmpty()) continue
            while (dir.isNotEmpty()) {
                seen.add(dir)
                dir = dirOf(dir)
            }
        }
        return listOf("") + seen.toList()
    }

    // ---- reference rewriting ----------------------------------------------

    // Bracket links with optional label: [[target]] / [[target][label]].
    private val linkRe = Regex("\\[\\[([^\\]\\[]*)\\](\\[([^\\]\\[]*)\\])?\\]")

    /** Rewrite every reference to [oldPath] in one note's [content]. The note
     *  lives at [notePath] (root-relative); [oldPath]/[newPath] too. Returns
     *  null when nothing in this note references the old path. */
    fun rewriteNoteContent(
        content: String,
        notePath: String,
        oldPath: String,
        newPath: String,
    ): String? {
        val noteDir = dirOf(notePath)
        var changed = false

        // Pass 1 — org file links: recompute the target relative to this
        // note's folder. Labels and `::search` suffixes stay untouched.
        val linkRewritten = StringBuilder()
        var last = 0
        for (m in linkRe.findAll(content)) {
            val target = m.groupValues[1]
            // Split a `path::*heading` / `path::#custom-id` search suffix off.
            val sep = target.indexOf("::")
            val pathPart = if (sep >= 0) target.substring(0, sep) else target
            val searchPart = if (sep >= 0) target.substring(sep) else ""
            val classified = relativeFileTarget(pathPart) ?: continue
            if (resolveLink(noteDir, classified) != oldPath) continue
            // Keep the target's original spelling — a `file:`-prefixed link
            // stays prefixed, a bare one stays bare.
            val trimmed = pathPart.trim()
            val prefix = if (trimmed.length >= 5 && trimmed.substring(0, 5).equals("file:", true)) {
                trimmed.substring(0, 5)
            } else ""
            val newTarget = prefix + linkTarget(noteDir, newPath) + searchPart
            linkRewritten.append(content, last, m.range.first)
            linkRewritten.append("[[").append(newTarget).append("]")
            if (m.groupValues[2].isNotEmpty()) linkRewritten.append("[").append(m.groupValues[3]).append("]")
            linkRewritten.append("]")
            last = m.range.last + 1
            changed = true
        }
        val afterLinks =
            if (changed) { linkRewritten.append(content, last, content.length); linkRewritten.toString() }
            else content

        // Pass 2 — plain-text mentions of the old path, outside link spans so
        // labels stay put. Full root-relative path always; the bare file name
        // additionally on a same-folder rename (a bare mention elsewhere in
        // the tree is too ambiguous to rewrite on a move).
        val fullOld = oldPath
        val fullNew = newPath
        val bareOld = baseOf(oldPath)
        val bareNew = baseOf(newPath)
        val sameFolder = dirOf(oldPath) == dirOf(newPath)

        val out = StringBuilder()
        var cursor = 0
        for (m in linkRe.findAll(afterLinks)) {
            val segment = afterLinks.substring(cursor, m.range.first)
            out.append(rewritePlainText(segment, fullOld, fullNew, bareOld, bareNew, sameFolder))
            out.append(m.value)
            cursor = m.range.last + 1
        }
        out.append(rewritePlainText(afterLinks.substring(cursor), fullOld, fullNew, bareOld, bareNew, sameFolder))
        val rewritten = out.toString()
        return rewritten.ifChanged { changed || rewritten != content }
    }

    private inline fun String.ifChanged(cond: () -> Boolean): String? =
        if (cond()) this else null

    /** Replace [fullOld] (always) and [bareOld] (only when [alsoBare]) with
     *  their new forms, leaving mentions that are part of a longer path alone
     *  (`xtasks/x.org` must not match `tasks/x.org`; `dn/tasks/x.org` must not match the
     *  `tasks/x.org` inside it). */
    private fun rewritePlainText(
        segment: String,
        fullOld: String,
        fullNew: String,
        bareOld: String,
        bareNew: String,
        alsoBare: Boolean,
    ): String {
        // Longest first so a full-path hit inside a segment is not partially
        // consumed by its bare-name suffix.
        var result = segment
        result = replacePathMentions(result, fullOld, fullNew)
        if (alsoBare) result = replacePathMentions(result, bareOld, bareNew)
        return result
    }

    private fun replacePathMentions(text: String, old: String, new: String): String {
        if (!text.contains(old)) return text
        val out = StringBuilder()
        var i = 0
        while (true) {
            val hit = text.indexOf(old, i)
            if (hit < 0) { out.append(text, i, text.length); break }
            // A mention embedded in a longer path or word ("dn/tasks/x.org",
            // "zztasks/x.org") is a different path — leave it.
            val prev = if (hit == 0) ' ' else text[hit - 1]
            val boundary = !prev.isLetterOrDigit() &&
                prev != '.' && prev != '/' && prev != '_' && prev != '-'
            out.append(text, i, hit)
            if (boundary) out.append(new) else out.append(old)
            i = hit + old.length
        }
        return out.toString()
    }

    // ---- orchestration -----------------------------------------------------

    /**
     * Move/rename the note at [oldPath] to [newPathRaw] (a bare file name to
     * keep the folder, or a `folder/name.org` path to move).
     *
     * [writeNote] is the app's ordinary note-write path; it is called once for
     * each rewritten note and once for the moved file at its new path.
     * [serverPathExists] (optional) probes the sync server for a live doc at a
     * path; [listNotes] enumerates the store (defaults to the local files).
     *
     * Conflict-checked FIRST: any [Blocked] throw leaves every file byte-for-byte
     * identical.
     */
    suspend fun execute(
        notesDir: File,
        oldPath: String,
        newPathRaw: String,
        writeNote: suspend (path: String, content: String) -> Unit,
        serverPathExists: (suspend (path: String) -> Boolean)? = null,
        listNotes: () -> List<String> = { listOrgFiles(notesDir).map { it.path } },
    ): Outcome = withContext(Dispatchers.IO) {
        val newPath = normalize(newPathRaw)
            ?: throw Blocked("Invalid target path: $newPathRaw")
        if (newPath == oldPath) throw Blocked("The note is already at $oldPath")
        val oldFile = File(notesDir, oldPath)
        if (!oldFile.isFile) throw Blocked("Note not found: $oldPath")

        // Conflict gate — before ANY write. Local target file first, then the
        // server (a doc that exists only server-side would resurrect as a
        // duplicate on the next pull).
        val newFile = File(notesDir, newPath)
        if (newFile.exists()) {
            throw Blocked(
                "A note named ${baseOf(newPath)} already exists in " +
                    (dirOf(newPath).ifEmpty { "the root folder" })
            )
        }
        if (serverPathExists?.invoke(newPath) == true) {
            throw Blocked(
                "A note named ${baseOf(newPath)} already exists in " +
                    (dirOf(newPath).ifEmpty { "the root folder" })
            )
        }

        val content = oldFile.readText()

        // Rewrite references in every OTHER note first (they now point at the
        // new path, which the write below creates).
        val updated = mutableListOf<String>()
        for (note in listNotes()) {
            if (note == oldPath || note == newPath) continue
            val text = runCatching { File(notesDir, note).readText() }.getOrNull() ?: continue
            val rewritten = rewriteNoteContent(text, note, oldPath, newPath) ?: continue
            writeNote(note, rewritten)
            updated.add(note)
        }

        // The move itself: same bytes, new path, via the ordinary write path.
        writeNote(newPath, content)
        oldFile.delete()

        Outcome(oldPath, newPath, updated)
    }
}

/** A [writeNote] implementation backed by the app's normal write path —
 *  [FileDataSource.write] (blank guard, merge-on-write, debounced push when a
 *  sync engine is attached; plain disk write when it is not). */
fun notesWriter(notesDir: File, sync: CouchSync?): suspend (String, String) -> Unit {
    return { path, content ->
        FileDataSource(path, File(notesDir, path), sync, notesDir).write(content)
    }
}
