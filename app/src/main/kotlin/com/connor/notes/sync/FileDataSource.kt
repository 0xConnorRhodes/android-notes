package com.connor.notes.sync

import com.connor.notes.data.DataSource
import com.connor.notes.data.WritableDataSource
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
    val sync: CouchSync?,
    val rootDir: File? = null,
) : DataSource, WritableDataSource {

    /** The file content at the moment of our most recent read or write — the
     *  3-way merge base for [write]. `null` until the first [content] read, so
     *  a write with no prior read degrades to a plain overwrite (today's
     *  behavior) instead of merging against an unknown base. */
    private var knownDisk: String? = null

    override val name: String get() = relativePath.substringAfterLast('/')
    override val id: String get() = "couch-synced:$relativePath"
    /** Persisted URI shape, kept distinct from real/SAF file URIs so recent
     *  files dedupe by relative path within the sync root. */
    val uri: String get() = id

    override suspend fun content(): String = withContext(Dispatchers.IO) {
        val text = try { file.readText() }
                   catch (e: Exception) { String(file.readBytes(), Charsets.UTF_8) }
        if (knownDisk == null) knownDisk = text
        text
    }

    override suspend fun bytes(): ByteArray = withContext(Dispatchers.IO) { file.readBytes() }

    override fun minimize(): DataSource =
        FileDataSource(relativePath, file, sync, rootDir)

    override suspend fun write(content: String) {
        withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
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
            // data is ever lost. Covers every write path (editor autosave, the
            // close flush, narrow-section splices).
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
}
