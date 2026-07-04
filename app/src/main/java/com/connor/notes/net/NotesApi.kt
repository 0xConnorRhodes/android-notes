package com.connor.notes.net

import com.connor.notes.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Server-side representation of a note as returned by GET /notes/{id}. */
data class NoteDto(
    val id: String,
    val path: String,
    val content: String,
    val contentHash: String,
    val rev: Int,
    val deleted: Boolean,
    val updatedAt: String,
)

/** List-item shape returned by GET /notes (no content body). */
data class NoteListing(
    val id: String,
    val path: String,
    val contentHash: String,
    val rev: Int,
    val deleted: Boolean,
    val updatedAt: String,
)

/**
 * Typed conflict signal so the sync worker can branch cleanly without
 * inspecting HTTP codes. Extends Exception so it can be thrown/caught
 * alongside generic network failures.
 */
sealed class ApiConflict(message: String) : Exception(message) {
    /** POST rejected because `path` is already in use; carries the existing id. */
    data class PathInUse(val existingId: String, val existingRev: Int) :
        ApiConflict("path_in_use (existing_id=$existingId)")
    /** PUT/DELETE rejected because `base_rev` is stale; carries the current doc. */
    data class RevMismatch(val currentRev: Int, val current: NoteDto) :
        ApiConflict("rev_mismatch (current_rev=$currentRev)")
}

class NotesApi(baseOverride: String? = null) {
    private val base = (baseOverride ?: BuildConfig.NOTES_API_BASE).trimEnd('/')
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun list(): List<NoteListing> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$base/notes")
            .header("x-api-key", BuildConfig.NOTES_API_KEY)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("list ${resp.code}")
            val arr = JSONArray(resp.body!!.string())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        NoteListing(
                            id = o.getString("_id"),
                            path = o.getString("path"),
                            contentHash = o.getString("content_hash"),
                            rev = o.getInt("rev"),
                            deleted = o.optBoolean("deleted", false),
                            updatedAt = o.optString("updated_at", ""),
                        )
                    )
                }
            }
        }
    }

    suspend fun get(id: String): NoteDto = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$base/notes/${enc(id)}")
            .header("x-api-key", BuildConfig.NOTES_API_KEY)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("get ${resp.code}")
            parseNote(JSONObject(resp.body!!.string()))
        }
    }

    /**
     * POST a new note. Returns the created doc (with server-assigned id and rev=1).
     * Throws [ApiConflict.PathInUse] if the path is already taken.
     */
    suspend fun post(path: String, content: String): NoteDto = withContext(Dispatchers.IO) {
        val json = JSONObject().apply {
            put("path", path)
            put("content", content)
            put("edited_by", "phone")
        }
        val req = Request.Builder()
            .url("$base/notes")
            .header("x-api-key", BuildConfig.NOTES_API_KEY)
            .header("Content-Type", "application/json")
            .post(json.toString().toRequestBody(JSON))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body!!.string()
            when {
                resp.code == 201 -> parseNote(JSONObject(body))
                resp.code == 409 -> {
                    val d = JSONObject(body).getJSONObject("detail")
                    throw ApiConflict.PathInUse(
                        d.getString("existing_id"),
                        d.getInt("existing_rev"),
                    )
                }
                else -> throw RuntimeException("post ${resp.code}: $body")
            }
        }
    }

    /**
     * PUT a content update. Returns the updated doc with bumped rev.
     * Throws [ApiConflict.RevMismatch] if [baseRev] is stale; the worker should
     * pull the current doc from `current` and rebase.
     */
    suspend fun put(id: String, baseRev: Int, content: String): NoteDto = withContext(Dispatchers.IO) {
        val json = JSONObject().apply {
            put("base_rev", baseRev)
            put("content", content)
            put("edited_by", "phone")
        }
        val req = Request.Builder()
            .url("$base/notes/${enc(id)}")
            .header("x-api-key", BuildConfig.NOTES_API_KEY)
            .header("Content-Type", "application/json")
            .put(json.toString().toRequestBody(JSON))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body!!.string()
            when {
                resp.code == 200 -> parseNote(JSONObject(body))
                resp.code == 409 -> {
                    val d = JSONObject(body).getJSONObject("detail")
                    val current = parseNote(d.getJSONObject("current"))
                    throw ApiConflict.RevMismatch(d.getInt("current_rev"), current)
                }
                else -> throw RuntimeException("put ${resp.code}: $body")
            }
        }
    }

    /** Soft-delete (tombstone). Same base_rev contract as put. */
    suspend fun delete(id: String, baseRev: Int): NoteDto = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$base/notes/${enc(id)}?base_rev=$baseRev")
            .header("x-api-key", BuildConfig.NOTES_API_KEY)
            .delete()
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body!!.string()
            when {
                resp.code == 200 -> parseNote(JSONObject(body))
                resp.code == 409 -> {
                    val d = JSONObject(body).getJSONObject("detail")
                    val current = parseNote(d.getJSONObject("current"))
                    throw ApiConflict.RevMismatch(d.getInt("current_rev"), current)
                }
                else -> throw RuntimeException("delete ${resp.code}: $body")
            }
        }
    }

    private fun parseNote(o: JSONObject): NoteDto = NoteDto(
        id = o.getString("_id"),
        path = o.getString("path"),
        content = o.optString("content", ""),
        contentHash = o.getString("content_hash"),
        rev = o.getInt("rev"),
        deleted = o.optBoolean("deleted", false),
        updatedAt = o.optString("updated_at", ""),
    )

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
