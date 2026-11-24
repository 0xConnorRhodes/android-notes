package com.connor.notes.sync

import com.connor.notes.data.DataSource
import com.connor.notes.data.WritableDataSource
import com.connor.notes.org.normalizeProjPrefix
import com.connor.notes.telemetry.Telemetry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

/**
 * [DataSource] backed by a real [File] inside the CouchDB-synced notes
 * directory, mirroring the original's `file_data_source.dart`.
 *
 * Writes flow: editor → [write] → write the file → [CouchSync.pushLocal].
 * The sync engine owns the round-trip to CouchDB, the rev/conflict handling,
 * and re-materializing the file on remote change.
 */
class FileDataSource(
    val relativePath: String,
    val file: File,
    /** The CouchDB engine, or null on cold start before [CouchSync.create]
     *  finishes. Reads/writes still hit [file]; assign this once the engine
     *  attaches so subsequent writes push and ancestor restore works. */
    var sync: CouchSync?,
    val rootDir: File? = null,
) : DataSource, WritableDataSource {

    /** The file content at the moment of our most recent read or write — the
     *  3-way merge base for [write]. `null` until the first [content] read, so
     *  a write with no prior read degrades to a plain overwrite (today's
     *  behavior) instead of merging against an unknown base.
     *
     *  [content] only *seeds* this on the first read. Subsequent reads (view-
     *  mode auto-reload) return the new disk bytes but leave this at the last
     *  write, on purpose: NarrowViewModel relies on a stale base so a later
     *  checkbox write still 3-way-merges sibling pulls. Document view, which
     *  replaces its whole AST on reload, must call [adoptDisk] so the next
     *  serialize does not merge against an hour-old ancestor. */
    private var knownDisk: String? = null

    override val name: String get() = relativePath.substringAfterLast('/')
    override val id: String get() = "couch-synced:$relativePath"
    /** Persisted URI shape, kept distinct from real/SAF file URIs so recent
     *  files dedupe by relative path within the sync root. */
    val uri: String get() = id

    override suspend fun content(): String = withContext(Dispatchers.IO) {
        val text = if (!file.exists()) ""
                   else try { file.readText() }
                   catch (e: Exception) { String(file.readBytes(), Charsets.UTF_8) }
        // Self-heal an emptied local cache. The local file can be wiped to
        // empty while the server still holds the real note — a no-Save-button
        // editor closing with a load-race empty buffer flushed "" via the
        // viewmodel save path, and CouchSync.pushOne refused the empty *push*
        // so the server kept the content but the local file stayed empty.
        // Because the sync state's _rev already matched the server leaf, no
        // remote change ever arrived to re-materialize it, so the phone was
        // stuck showing an empty note — and any edit the user then made would
        // have been pushed over the server's good copy (true data loss).
        //
        // `ancestor` is the exact content of the rev we claim to hold, so
        // restoring it re-establishes the invariant (local file == synced rev)
        // and lets the user's next edit build on the real note. This is the
        // authoritative recovery — without it, an emptied note never heals.
        if (text.isBlank()) {
            val ancestor = sync?.state?.get(relativePath)?.ancestor ?: ""
            if (ancestor.isNotBlank()) {
                runCatching { file.writeText(ancestor) }
                if (knownDisk == null) knownDisk = ancestor
                Telemetry.event(
                    "note_restored_from_ancestor",
                    mapOf("path" to relativePath, "ancestor_bytes" to ancestor.length, "phase" to "read"),
                )
                return@withContext ancestor
            }
        }
        if (knownDisk == null) knownDisk = text
        text
    }

    override suspend fun bytes(): ByteArray = withContext(Dispatchers.IO) { file.readBytes() }

    override fun minimize(): DataSource =
        FileDataSource(relativePath, file, sync, rootDir)

    /** Advance the merge-on-write base to [text], which the caller just read
     *  from disk and adopted as its in-memory document. View-mode auto-reload
     *  ([com.connor.notes.ui.DocumentViewModel]) must call this after replacing
     *  the AST; otherwise [knownDisk] stays at the last write and a later
     *  serialize 3-way-merges against a stale ancestor (whitespace-only
     *  `<<<<<<<` markers in the daily note).
     *
     *  Do **not** call this from NarrowViewModel on sibling-only skips — that
     *  path relies on a stale base so a later checkbox write still merges
     *  sibling pulls. Call it only when the narrowed AST is actually swapped
     *  for the re-parsed file. */
    fun adoptDisk(text: String) {
        knownDisk = text
    }

    override suspend fun write(rawContent: String) {
        // PROJ shorthand normalization — before the blank guard and the
        // merge logic, so everything below (and the merge base in
        // knownDisk) works on the canonical stored text. A heading typed
        // as `* TODO proj <title>` is stored as `* TODO <title> :proj:`
        // (see org/ProjTag.kt). This runs on the incoming text only: the
        // editor buffer is never rewritten while typing.
        val content = normalizeProjPrefix(rawContent)
        withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
            // Blank-over-content guard — the authoritative choke point: every
            // write path lands here (editor autosave, the document-view close
            // hand-back, narrow-section splices). A no-Save-button editor that
            // closes with a load-race empty buffer hands "" up through
            // applyEditText → scheduleSave → here, which used to overwrite the
            // local file with empty. pushOne refused the empty *push* (so the
            // server survived) but the local file stayed empty and the phone
            // was stuck showing a blank note (content() now self-heals that on
            // next read). Never let a blank write clobber a note that holds
            // real content: keep the current file if it still has it, else
            // restore from the last-synced ancestor. A genuine empty note
            // (never synced, no ancestor) still writes "".
            if (content.isBlank()) {
                val diskNow = runCatching { file.readText() }.getOrNull() ?: ""
                val ancestor = sync?.state?.get(relativePath)?.ancestor ?: ""
                when {
                    diskNow.isNotBlank() -> {
                        // File still holds the real note — refuse to wipe it.
                        knownDisk = diskNow
                        Telemetry.event(
                            "note_save_refused_empty",
                            mapOf(
                                "path" to relativePath,
                                "disk_bytes" to diskNow.length,
                                "ancestor_bytes" to ancestor.length,
                            ),
                        )
                        return@withContext
                    }
                    ancestor.isNotBlank() -> {
                        // File already emptied (corruption) — heal from the
                        // last-synced content so the cache matches the rev we
                        // claim to hold. No push: the server already has it.
                        file.writeText(ancestor)
                        knownDisk = ancestor
                        Telemetry.event(
                            "note_restored_from_ancestor",
                            mapOf("path" to relativePath, "ancestor_bytes" to ancestor.length, "phase" to "write"),
                        )
                        return@withContext
                    }
                    // else: genuine empty note — fall through to the normal write.
                }
            }
            // Merge protection against the "stale editor buffer flushed over a
            // freshly-pulled note" footgun. The editor seeds its in-memory
            // buffer from a single load-time read and never re-reads, so a sync
            // pull that lands while the editor is open updates the file + the
            // sync state's _rev but NOT the editor's buffer. On close the stale
            // buffer is then flushed over the newer file and pushed cleanly (the
            // _rev already matches, so no 409 → no merge), silently discarding
            // the other device's concurrent edits. The blank-over-nonblank guard
            // in the editor doesn't catch this because the stale buffer is
            // non-empty.
            //
            // Fix: if the file changed on disk since we last read/wrote it, merge
            // our edit onto the current disk content (base = last-known disk,
            // ours = the incoming write, theirs = current disk) instead of
            // clobbering it. Disjoint regions auto-merge; overlaps land as
            // `<<<<<<<` markers with the remote side also snapshotted, so no
            // data is ever lost. Whitespace-only overlaps take theirs (no
            // markers). Covers every write path (editor autosave, the close
            // flush, narrow-section splices).
            var toWrite = content
            val base = knownDisk
            val diskNow = runCatching { file.readText() }.getOrNull()
            if (base != null && diskNow != null && diskNow != base && diskNow != content) {
                val merged = merge3(base, content, diskNow, MergePolicy.markers)
                toWrite = merged.content
                if (merged.hadConflict) {
                    val ts = Instant.now().toString().replace(":", "-").replace(".", "-")
                    val baseName = relativePath.removeSuffix(".org")
                    runCatching {
                        File(file.parentFile, "$baseName.conflict.sync-pull.$ts.org").writeText(diskNow)
                    }
                }
                Telemetry.event(
                    "note_save_merged_over_sync",
                    mapOf(
                        "path" to relativePath,
                        "conflict" to merged.hadConflict,
                        "base_bytes" to base.length,
                        "ours_bytes" to content.length,
                        "theirs_bytes" to diskNow.length,
                    ),
                )
            }
            file.writeText(toWrite)
            knownDisk = toWrite
            sync?.pushLocal(relativePath, toWrite)
            // Local save changed the on-disk agenda — recompute exact alarms
            // (debounced; AgendaAlarms.refreshSoon resolves the app process).
            com.connor.notes.notifications.AgendaAlarms.refreshSoon()
        }
    }

    override suspend fun resolveRelative(relativePathToResolve: String): DataSource {
        // org `file:` links resolve relative to the *containing file's*
        // directory (Emacs default), not the sync root — so
        // `[[file:240102.org]]` in `dn/240103.org` hits `dn/240102.org`.
        // [rootDir]/[sync.notesDir] are only used to recompute the
        // sync-relative path string for the returned source.
        val base = file.parentFile ?: rootDir ?: error("no root")
        val resolved = File(base, relativePathToResolve).canonicalFile.normalize()
        val root = (sync?.notesDir ?: rootDir ?: base)
        val rel = resolved.canonicalPath.removePrefix(
            root.canonicalPath.removeSuffix("/") + "/"
        )
        if (!resolved.exists()) error("Linked file not found: $relativePathToResolve")
        return FileDataSource(rel, resolved, sync, rootDir)
    }

    override fun toJson() = mapOf(
        "type" to "couch-synced", "name" to name, "id" to id, "path" to relativePath
    )

    companion object {
        /** Disk-first constructor: the file lives under [notesDir] whether or
         *  not the sync engine has attached yet. Cold-start shortcuts must
         *  use this instead of gating on `app.sync != null` — that gate is
         *  what produced the launcher "Daily Note" → "No data source" error. */
        fun at(relativePath: String, notesDir: File, sync: CouchSync?): FileDataSource {
            val dir = sync?.notesDir ?: notesDir
            return FileDataSource(relativePath, File(dir, relativePath), sync, dir)
        }
    }
}
