package com.connor.notes.net

import com.connor.notes.BuildConfig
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
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Server-side note doc as returned by GET /notes/{id} or embedded in a
 * _changes result. Field names match the CouchDB document shape.
 */
data class NoteDto(
    val id: String,
    val path: String,
    val content: String,
    val contentHash: String,
    val rev: String,
    val deleted: Boolean,
    val updatedAt: String,
)

/**
 * One entry from the CouchDB _changes feed. `doc` is present when
 * include_docs=true is passed.
 */
data class ChangeEntry(
    val seq: String,
    val id: String,
    val doc: NoteDto?,
)

/**
 * The response envelope from GET /_changes.
 */
data class ChangesResult(
    val results: List<ChangeEntry>,
    val lastSeq: String,
)

/**
 * Typed conflict signal so the sync worker can branch cleanly without
 * inspecting HTTP codes. CouchDB returns a bare 409 on _rev mismatch
 * without the current document, so the worker must re-GET to resolve.
 */
sealed class ApiConflict(message: String) : Exception(message) {
    data object RevMismatch : ApiConflict("rev_mismatch")
}

class NotesApi(baseOverride: String? = null) {
    private val base = (baseOverride ?: BuildConfig.COUCH_URL).trimEnd('/')
    private val dbPath = "$base/notes"

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val authHeader = Credentials.basic(
        BuildConfig.COUCH_USER,
        BuildConfig.COUCH_PASSWORD,
    )

    /**
     * Fetch all changes since [since] seq. Uses feed=normal (returns
     * immediately with all pending changes) — the right choice for a
     * periodic WorkManager job. On first sync, pass since="0" to get
     * everything.
     */
    suspend fun changes(since: String): ChangesResult = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$dbPath/_changes?since=${enc(since)}&include_docs=true&feed=normal")
            .header("Authorization", authHeader)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("changes ${resp.code}")
            val o = JSONObject(resp.body!!.string())
            val arr = o.getJSONArray("results")
            val results = buildList {
                for (i in 0 until arr.length()) {
                    val e = arr.getJSONObject(i)
                    val docObj = if (e.has("doc") && !e.isNull("doc")) e.getJSONObject("doc") else null
                    add(
                        ChangeEntry(
                            seq = e.getString("seq"),
                            id = e.getString("id"),
                            doc = docObj?.let { parseNote(it) },
                        )
                    )
                }
            }
            ChangesResult(results, o.optString("last_seq", since))
        }
    }

    /** Initial bulk pull of all docs (used on first sync to avoid replaying
     *  the entire change history). */
    suspend fun allDocs(): ChangesResult = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$dbPath/_all_docs?include_docs=true&limit=10000")
            .header("Authorization", authHeader)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("all_docs ${resp.code}")
            val o = JSONObject(resp.body!!.string())
            val arr = o.getJSONArray("rows")
            val results = buildList {
                for (i in 0 until arr.length()) {
                    val row = arr.getJSONObject(i)
                    if (!row.has("doc") || row.isNull("doc")) continue
                    val doc = row.getJSONObject("doc")
                    if (doc.optString("type") != "note") continue
                    val note = parseNote(doc) ?: continue
                    add(ChangeEntry(seq = "0", id = note.id, doc = note))
                }
            }
            ChangesResult(results, "0")
        }
    }

    suspend fun get(id: String): NoteDto = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$dbPath/${enc(id)}")
            .header("Authorization", authHeader)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("get ${resp.code}")
            parseNote(JSONObject(resp.body!!.string()))!!
        }
    }

    /**
     * PUT a new note. Generates a UUID _id client-side so offline creates
     * can proceed without round-tripping for an id assignment.
     */
    suspend fun create(path: String, content: String): NoteDto = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString().replace("-", "")
        val json = docBody(id, null, path, content, deleted = false)
        val req = Request.Builder()
            .url("$dbPath/$id")
            .header("Authorization", authHeader)
            .header("Content-Type", "application/json")
            .put(json.toString().toRequestBody(JSON))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body!!.string()
            when {
                resp.code in (200..202) -> get(id)
                resp.code == 409 -> throw ApiConflict.RevMismatch
                else -> throw RuntimeException("create ${resp.code}: $body")
            }
        }
    }

    /**
     * PUT an update to an existing doc. [rev] is the CouchDB _rev string.
     * Throws [ApiConflict.RevMismatch] on 409.
     */
    suspend fun put(id: String, rev: String, content: String, path: String? = null): NoteDto = withContext(Dispatchers.IO) {
        val current = get(id)
        val json = docBody(id, rev, path ?: current.path, content, deleted = false)
        val req = Request.Builder()
            .url("$dbPath/$id")
            .header("Authorization", authHeader)
            .header("Content-Type", "application/json")
            .put(json.toString().toRequestBody(JSON))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body!!.string()
            when {
                resp.code in (200..202) -> get(id)
                resp.code == 409 -> throw ApiConflict.RevMismatch
                else -> throw RuntimeException("put ${resp.code}: $body")
            }
        }
    }

    /** Soft-delete via PUT (sets our `deleted` field to true). */
    suspend fun delete(id: String, rev: String): NoteDto = withContext(Dispatchers.IO) {
        val current = get(id)
        val json = docBody(id, rev, current.path, current.content, deleted = true)
        val req = Request.Builder()
            .url("$dbPath/$id")
            .header("Authorization", authHeader)
            .header("Content-Type", "application/json")
            .put(json.toString().toRequestBody(JSON))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body!!.string()
            when {
                resp.code in (200..202) -> get(id)
                resp.code == 409 -> throw ApiConflict.RevMismatch
                else -> throw RuntimeException("delete ${resp.code}: $body")
            }
        }
    }

    private fun docBody(id: String, rev: String?, path: String, content: String, deleted: Boolean): JSONObject {
        val now = java.time.Instant.now().toString()
        return JSONObject().apply {
            put("_id", id)
            if (rev != null) put("_rev", rev)
            put("type", "note")
            put("path", path)
            put("content", content)
            put("content_hash", com.connor.notes.data.sha256(content))
            put("deleted", deleted)
            put("deleted_at", if (deleted) now else JSONObject.NULL)
            put("updated_at", now)
            put("edited_by", "phone")
        }
    }

    private fun parseNote(o: JSONObject): NoteDto? {
        if (o.optString("type") != "note") return null
        return NoteDto(
            id = o.getString("_id"),
            path = o.optString("path", ""),
            content = o.optString("content", ""),
            contentHash = o.optString("content_hash", ""),
            rev = o.optString("_rev", ""),
            deleted = o.optBoolean("deleted", false) || o.optBoolean("_deleted", false),
            updatedAt = o.optString("updated_at", ""),
        )
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
