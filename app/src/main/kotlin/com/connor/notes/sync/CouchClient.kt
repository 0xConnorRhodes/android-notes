package com.connor.notes.sync

import com.connor.notes.net.Tls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Low-level CouchDB REST client for the `notes` database.
 *
 * Speaks the same plaintext-`content` document schema as the other `notes`
 * database clients (the desktop sync daemon, the web client):
 *
 *   {
 *     "_id", "_rev", "type":"note", "path", "content",
 *     "content_hash", "deleted", "deleted_at", "updated_at", "edited_by"
 *   }
 *
 * Auth is HTTP Basic; the database is canonical. This client only moves JSON
 * over the wire — file materialization and conflict policy live in [CouchSync].
 */

/** A note document as returned by CouchDB. */
data class NoteDoc(
    val id: String,
    val rev: String,
    val path: String,
    val content: String,
    val contentHash: String,
    val deleted: Boolean,
    val updatedAt: String,
)

/** One row from `_changes` (`include_docs=true`). */
data class ChangeEntry(val seq: String, val id: String, val doc: NoteDoc?, val deleted: Boolean = false)

data class ChangesResult(val results: List<ChangeEntry>, val lastSeq: String)

/** Thrown on a 409 from PUT. Callers must re-GET and resolve. */
class RevConflictException(val id: String) : Exception("RevConflict($id)")

class CouchHttpException(val statusCode: Int, val body: String) : Exception("CouchHttp($statusCode)")

/** 32 lowercase hex chars, matching UUID sans dashes. */
fun generateCouchId(rng: java.util.Random = SecureRandom()): String {
    val bytes = ByteArray(16)
    rng.nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it) }
}

fun sha256Hex(text: String): String {
    val md = java.security.MessageDigest.getInstance("SHA-256")
    val digest = md.digest(text.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}

class CouchClient(
    private val url: String,
    private val db: String,
    private val user: String,
    private val password: String,
    val device: String,
    client: OkHttpClient? = null,
) {
    private val base = "${url.trimEnd('/')}/$db"
    private val auth = Credentials.basic(user, password)
    private val httpClient = client ?: Tls.apply(
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(80, TimeUnit.SECONDS) // > longpoll heartbeat
            .writeTimeout(30, TimeUnit.SECONDS)
    ).build()

    private val headers = mapOf("Authorization" to auth, "Accept" to "application/json")

    /** Initial bulk pull via `_all_docs`, filtered to `type == "note"`. */
    suspend fun allDocs(): ChangesResult = withContext(Dispatchers.IO) {
        val req = buildGet("$base/_all_docs?include_docs=true&limit=10000")
        val body = execute(req)
        val rows = body.getJSONArray("rows")
        val docs = mutableListOf<ChangeEntry>()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (row.isNull("doc") || !row.has("doc")) continue
            val docJson = row.getJSONObject("doc")
            if (docJson.optString("type") != "note") continue
            val note = parseNote(docJson) ?: continue
            docs += ChangeEntry(seq = "", id = note.id, doc = note)
        }
        ChangesResult(docs, "")
    }

    suspend fun changes(since: String): ChangesResult = withContext(Dispatchers.IO) {
        val req = buildGet("$base/_changes?feed=normal&since=${enc(since)}&include_docs=true")
        parseChanges(execute(req), since)
    }

    /** Blocking `_changes?feed=longpoll`. Holds the connection open until a
     *  change arrives (or the heartbeat keeps it alive), then returns. */
    suspend fun changesLongpoll(since: String, heartbeatMs: Long = 30_000): ChangesResult =
        withContext(Dispatchers.IO) {
            val req = buildGet(
                "$base/_changes?feed=longpoll&since=${enc(since)}" +
                    "&include_docs=true&heartbeat=$heartbeatMs"
            )
            parseChanges(execute(req), since)
        }

    /** Current `_changes?since=now` watermark. */
    suspend fun currentSeq(): String = withContext(Dispatchers.IO) {
        val req = buildGet("$base/_changes?since=now&limit=0")
        execute(req).optString("last_seq", "0")
    }

    suspend fun get(id: String): NoteDoc = withContext(Dispatchers.IO) {
        val resp = rawGet("$base/${enc(id)}")
        ensureOk(resp, allow404 = false)
        parseNote(JSONObject(resp.body!!.string()))!!
    }

    /** Look up a note by its `path` field via the `_design/notes/_view/by_path`
     *  view that `the desktop sync daemon` installs. Returns the first match (with full
     *  doc via `include_docs=true`), or null if none. Throws [CouchHttpException]
     *  if the view is absent (e.g. 404) — callers wrap in `runCatching` to
     *  degrade to "no existing doc". Used by [CouchSync] to avoid minting a
     *  duplicate doc when a locally-created note races a server doc under the
     *  same path. */
    suspend fun getByPath(path: String): NoteDoc? = withContext(Dispatchers.IO) {
        val key = enc("\"$path\"")
        val req = buildGet("$base/_design/notes/_view/by_path?key=$key&include_docs=true")
        val body = execute(req)
        val rows = body.optJSONArray("rows") ?: return@withContext null
        if (rows.length() == 0) return@withContext null
        val row = rows.getJSONObject(0)
        if (row.isNull("doc") || !row.has("doc")) return@withContext null
        parseNote(row.getJSONObject("doc"))
    }

    /** PUT a full document. Throws [RevConflictException] on 409. */
    suspend fun put(
        id: String,
        rev: String,
        path: String,
        content: String,
        contentHash: String,
        deleted: Boolean = false,
    ): NoteDoc = withContext(Dispatchers.IO) {
        val body = docBody(id, rev, path, content, contentHash, deleted)
        val req = Request.Builder()
            .url("$base/${enc(id)}")
            .header("Authorization", auth)
            .header("Content-Type", "application/json; charset=utf-8")
            .put(body.toString().toRequestBody(JSON))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            when {
                resp.code in 200..299 -> get(id)
                resp.code == 409 -> throw RevConflictException(id)
                else -> throw CouchHttpException(resp.code, text)
            }
        }
    }

    fun close() = httpClient.connectionPool.evictAll()

    // --- internals -------------------------------------------------------

    private fun buildGet(url: String): Request =
        Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.get().build()

    private fun rawGet(url: String) = httpClient.newCall(buildGet(url)).execute()

    private fun execute(req: Request): JSONObject {
        httpClient.newCall(req).execute().use { resp ->
            ensureOk(resp)
            val text = resp.body?.string().orEmpty()
            return if (text.isEmpty()) JSONObject() else JSONObject(text)
        }
    }

    private fun ensureOk(resp: okhttp3.Response, allow404: Boolean = false) {
        val code = resp.code
        if (code in 200..299) return
        if (allow404 && code == 404) return
        throw CouchHttpException(code, resp.body?.string().orEmpty())
    }

    private fun docBody(
        id: String, rev: String, path: String, content: String,
        contentHash: String, deleted: Boolean,
    ): JSONObject {
        val now = Instant.now().toString()
        return JSONObject().apply {
            put("_id", id)
            if (rev.isNotEmpty()) put("_rev", rev)
            put("type", "note")
            put("path", path)
            put("content", content)
            put("content_hash", contentHash)
            put("deleted", deleted)
            put("deleted_at", if (deleted) now else JSONObject.NULL)
            put("updated_at", now)
            put("edited_by", device)
        }
    }

    private fun parseNote(o: JSONObject): NoteDoc? {
        if (o.optString("type") != "note") return null
        return NoteDoc(
            id = o.getString("_id"),
            rev = o.optString("_rev", ""),
            path = o.optString("path", ""),
            content = o.optString("content", ""),
            contentHash = o.optString("content_hash", ""),
            deleted = o.optBoolean("deleted", false) || o.optBoolean("_deleted", false),
            updatedAt = o.optString("updated_at", ""),
        )
    }

    private fun parseChanges(body: JSONObject, fallbackSeq: String): ChangesResult {
        val arr = body.optJSONArray("results") ?: JSONArray()
        val entries = mutableListOf<ChangeEntry>()
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val docJson = if (!e.isNull("doc") && e.has("doc")) e.getJSONObject("doc") else null
            var deleted = e.optBoolean("deleted", false)
            var doc: NoteDoc? = null
            if (docJson != null) {
                if (docJson.optString("type") != "note") {
                    // A CouchDB hard-delete tombstone body ({_id,_rev,_deleted:
                    // true}) carries no "type" field. Dropping the entry here
                    // advanced the watermark past the deletion without ever
                    // applying it — the same type-gate bug the desktop sync daemon had
                    // (see apps/the desktop sync daemon/learnings/server-side-deletes-
                    // never-reached-disk.md). Deliver it as a doc-less deleted
                    // entry; applyChanges resolves the path from state.
                    if (!docJson.optBoolean("_deleted", false) && !deleted) continue
                    doc = null
                } else {
                    doc = parseNote(docJson)
                    deleted = doc?.deleted ?: deleted
                }
            }
            entries += ChangeEntry(
                seq = e.optString("seq", ""),
                id = e.getString("id"),
                doc = doc,
                deleted = deleted,
            )
        }
        return ChangesResult(entries, body.optString("last_seq", fallbackSeq))
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
