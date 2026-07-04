package com.connor.notes.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One row per note. The local cache is the source of truth for UI reads;
 * the SyncWorker drains dirty rows to CouchDB and pulls remote changes.
 *
 * Identity model:
 *   - `id` is the CouchDB `_id` (a hex UUID) once known.
 *   - For notes created locally offline, `id` is the sentinel "local-<uuid>"
 *     until the first PUT succeeds. The sync worker then deletes the local
 *     row and re-inserts it under the CouchDB id.
 *
 * Revision model (CouchDB):
 *   - `rev` is the CouchDB `_rev` string (e.g. "3-abc123def456").
 *   - Empty string means never pushed.
 *
 * Dirty tracking:
 *   - `dirty = true` means local has changes the server hasn't acknowledged.
 *   - `lastSyncedHash` is the content hash at the moment of the last
 *     successful push/pull. Used by the worker to detect "remote changed
 *     while we weren't looking" vs "we changed it locally."
 */
@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey val id: String,
    val path: String,
    val content: String,
    val contentHash: String,
    val rev: String = "",
    val deleted: Boolean = false,
    val updatedAt: Long = 0L,
    val dirty: Boolean = true,
    val lastSyncedHash: String? = null,
)
