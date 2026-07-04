package com.connor.notes.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.UUID

/**
 * The domain-facing API for notes. Screens and the sync worker both go
 * through here so the dirty/hash bookkeeping stays in one place.
 */
class NotesRepository(private val dao: NotesDao) {

    fun observeLive(): Flow<List<NoteEntity>> = dao.observeLive()

    suspend fun getById(id: String): NoteEntity? = dao.getById(id)

    /**
     * Create a brand-new note locally. Generates a local-sentinel id; the
     * sync worker swaps it for the server's ObjectId on first push.
     */
    suspend fun create(path: String, content: String): NoteEntity = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val note = NoteEntity(
            id = "local-${UUID.randomUUID()}",
            path = path,
            content = content,
            contentHash = sha256(content),
            rev = "",
            deleted = false,
            updatedAt = now,
            dirty = true,
            lastSyncedHash = null,
        )
        dao.insert(note)
        note
    }

    suspend fun updateContent(id: String, content: String) = withContext(Dispatchers.IO) {
        dao.updateContent(id, content, sha256(content), System.currentTimeMillis())
    }

    suspend fun markDeleted(id: String) = withContext(Dispatchers.IO) {
        dao.markDeleted(id, System.currentTimeMillis())
    }

    suspend fun dirty(): List<NoteEntity> = dao.dirty()
    suspend fun all(): List<NoteEntity> = dao.all()
    suspend fun getByPath(path: String): NoteEntity? = dao.getByPath(path)
    suspend fun upsert(note: NoteEntity) = dao.upsert(note)
    suspend fun delete(id: String) = dao.delete(id)
}

fun sha256(text: String): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
}
