package com.connor.notes.attach

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.connor.notes.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Upload to S2 failed (network, HTTP, or malformed response). */
class UploadException(message: String) : Exception(message)

/**
 * Uploads an attachment to S2 storage (`files.example.com`) via the
 * api.example.com upload endpoint:
 *
 *   POST <ATTACH_URL>  (https://the configured upload endpoint)
 *   x-api-key: <ATTACH_KEY>
 *   multipart/form-data, field "file" — filename must carry the extension,
 *   because the server preserves it in the capability name.
 *
 * The response body is a quoted JSON string:
 *   "https://files.example.com/<slug>.<32-hex-token>.<ext>"
 *
 * The 128-bit token in the filename is the only secret — s2 has no auth,
 * no listing; only the exact URL can fetch the file. The server picks the
 * name (date + sanitized original stem + token), so a retried upload is
 * NOT idempotent: it writes a second file with a fresh token and returns
 * a different URL. A stray duplicate is harmless (orphaned file, no auth
 * surface). Returned URLs end in a real image extension, which is what
 * the org renderer's [isImageLink] check keys on, so a bare `[[url]]`
 * link renders inline in view mode.
 */
object AttachmentUploader{
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Upload [uri] and return its public S2 URL. Throws [UploadException]. */
    suspend fun upload(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw UploadException("Could not read the picked file")
        val name = fileName(context, uri)
        val mime = context.contentResolver.getType(uri) ?: guessMime(name) ?: "application/octet-stream"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", name, bytes.toRequestBody(mime.toMediaType()))
            .build()
        val req = Request.Builder()
            .url(BuildConfig.ATTACH_URL)
            .header("x-api-key", BuildConfig.ATTACH_KEY)
            .post(body)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw UploadException("HTTP ${resp.code}: ${text.take(200)}")
            }
            // FastAPI serializes the bare return string as a JSON string
            // literal; be tolerant of both shapes.
            val url = runCatching { Json.decodeFromString<String>(text) }
                .getOrElse { text.trim().removeSurrounding("\"") }
            if (!url.startsWith("https://")) {
                throw UploadException("Unexpected response: ${text.take(200)}")
            }
            url
        }
    }

    /** Display name via the content resolver, with mime-derived fallbacks so
     *  the multipart filename always carries an extension. */
    private fun fileName(context: Context, uri: Uri): String {
        val display = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
        if (!display.isNullOrBlank() && display.contains('.')) return display
        val base = display?.substringBefore('.')?.ifBlank { null } ?: "attachment"
        val ext = display?.substringAfterLast('.', "")?.takeIf { it.isNotBlank() }
            ?: uri.toString().substringAfterLast('.', "").takeIf { it.length in 2..5 && it.all { c -> c.isLetterOrDigit() } }
            ?: extForMime(context.contentResolver.getType(uri))
            ?: "bin"
        return "$base.$ext"
    }

    private fun extForMime(mime: String?): String? = when (mime?.substringBefore(';')) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        "image/heic", "image/heif" -> "heic"
        "image/svg+xml" -> "svg"
        "video/mp4" -> "mp4"
        "application/pdf" -> "pdf"
        else -> null
    }

    private fun guessMime(name: String): String? = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "heic", "heif" -> "image/heic"
        else -> null
    }
}
