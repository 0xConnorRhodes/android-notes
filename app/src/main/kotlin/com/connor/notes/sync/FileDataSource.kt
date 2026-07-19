package com.connor.notes.sync

import com.connor.notes.data.DataSource
import com.connor.notes.data.WritableDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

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
    override val name: String get() = relativePath.substringAfterLast('/')
    override val id: String get() = "couch-synced:$relativePath"
    /** Persisted URI shape, kept distinct from real/SAF file URIs so recent
     *  files dedupe by relative path within the sync root. */
    val uri: String get() = id

    override suspend fun content(): String = withContext(Dispatchers.IO) {
        try { file.readText() }
        catch (e: Exception) { String(file.readBytes(), Charsets.UTF_8) }
    }

    override suspend fun bytes(): ByteArray = withContext(Dispatchers.IO) { file.readBytes() }

    override fun minimize(): DataSource =
        FileDataSource(relativePath, file, sync, rootDir)

    override suspend fun write(content: String) {
        withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
            file.writeText(content)
            sync?.pushLocal(relativePath, content)
        }
    }

    override suspend fun resolveRelative(relativePathToResolve: String): DataSource {
        val root = rootDir ?: file.parentFile ?: error("no root")
        val resolved = File(root, relativePathToResolve).canonicalFile.normalize()
        val rel = resolved.canonicalPath.removePrefix(
            (sync?.notesDir ?: root).canonicalPath.removeSuffix("/") + "/"
        )
        if (!resolved.exists()) error("Linked file not found: $relativePathToResolve")
        return FileDataSource(rel, resolved, sync, rootDir)
    }

    override fun toJson() = mapOf(
        "type" to "couch-synced", "name" to name, "id" to id, "path" to relativePath
    )
}
