package com.connor.notes.settings

import com.connor.notes.net.Tls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Settings "Test connection" probes. Each one makes the same kind of
 * request the real feature makes, with the values currently entered in
 * the form (saved or not), and returns a plain-text result for the UI:
 * the raw HTTP status and body, or the raw exception. Nothing is
 * sanitized into a friendly message; the point is to see exactly what
 * the server said.
 *
 * The attachment and agent probes send a real payload, labeled as a
 * test in the payload itself, because a bare reachability check would
 * not prove the entered key or token is accepted.
 */
object ConnectionTest {

    private val httpClient = Tls.apply(
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
    ).build()

    /** GET the database info document with HTTP Basic auth, the same
     *  base URL and credentials the sync engine uses. */
    suspend fun couch(url: String, db: String, user: String, password: String): String {
        blankFailure(
            "server URL" to url, "database" to db,
            "username" to user, "password" to password,
        )?.let { return it }
        return execute {
            Request.Builder()
                .url("${url.trim().trimEnd('/')}/${db.trim()}")
                .header("Authorization", Credentials.basic(user.trim(), password))
                .header("Accept", "application/json")
                .get()
                .build()
        }
    }

    /** POST a small labeled test file through the upload endpoint,
     *  exactly like an image attach (multipart field "file", x-api-key
     *  header). The stored test file is the proof the key works. */
    suspend fun attachmentUpload(url: String, key: String): String {
        blankFailure("upload endpoint URL" to url, "upload key" to key)?.let { return it }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file", "connection-test.txt",
                "E2E test: connection test file uploaded from Notes Settings. Safe to delete.\n"
                    .toRequestBody("text/plain".toMediaType()),
            )
            .build()
        return execute {
            Request.Builder()
                .url(url.trim())
                .header("x-api-key", key)
                .post(body)
                .build()
        }
    }

    /** POST a labeled test message through the agent endpoint with the
     *  same multipart fields and x-agent-token header the send queue
     *  uses. A fresh send_id per tap, like a real send. */
    suspend fun agentSend(url: String, token: String): String {
        blankFailure("agent endpoint URL" to url, "agent token" to token)?.let { return it }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("send_id", UUID.randomUUID().toString())
            .addFormDataPart("note_path", "connection-test")
            .addFormDataPart("note_title", "Connection test")
            .addFormDataPart("note_content", "")
            .addFormDataPart("context_scope", "full")
            .addFormDataPart("context_text", "")
            .addFormDataPart("context_heading", "")
            .addFormDataPart(
                "message",
                "E2E test: connection test from Notes Settings. No action needed.",
            )
            .build()
        return execute {
            Request.Builder()
                .url(url.trim())
                .header("x-agent-token", token)
                .post(body)
                .build()
        }
    }

    private fun blankFailure(vararg fields: Pair<String, String>): String? {
        val missing = fields.filter { it.second.isBlank() }.map { it.first }
        if (missing.isEmpty()) return null
        return "Failed: ${missing.joinToString(", ")} is blank. No request was sent."
    }

    /** [build] runs inside the try: building the request can itself
     *  throw (a URL with no scheme, an illegal header value), and that
     *  exception is the raw result the user needs to see. */
    private suspend fun execute(build: () -> Request): String = withContext(Dispatchers.IO) {
        try {
            httpClient.newCall(build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val shown = if (body.length > MAX_BODY_CHARS) {
                    body.take(MAX_BODY_CHARS) + "\n[body truncated at $MAX_BODY_CHARS chars]"
                } else {
                    body
                }
                val verdict = if (resp.isSuccessful) "OK" else "Failed"
                "$verdict: HTTP ${resp.code} ${resp.message}\n$shown".trimEnd()
            }
        } catch (e: Exception) {
            val cause = e.cause?.let { "\nCaused by: ${it.javaClass.name}: ${it.message}" } ?: ""
            "Failed: ${e.javaClass.name}: ${e.message}$cause"
        }
    }

    private const val MAX_BODY_CHARS = 2000
}
