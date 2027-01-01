package com.connor.notes.attach

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.connor.notes.data.PreferencesData
import com.connor.notes.net.Tls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Attachment upload failed (not configured, network, HTTP, or malformed
 *  response). */
class UploadException(message: String) : Exception(message)

/**
 * Uploads an attachment through the user-configured upload endpoint:
 *
 *   POST <attachUrl>   (a full URL entered in Settings; the feature is
 *                       disabled while it is blank)
 *   x-api-key: <attachKey>  (a scoped key entered in Settings,
 *                       Keystore-encrypted at rest)
 *   multipart/form-data, field "file" — filename must carry the extension,
 *   because the server is expected to preserve it in the stored name.
 *
 * The response body is expected to be the stored file's URL (a quoted
 * JSON string or a bare string), ending in a real file extension, which
 * is what the org renderer's [com.connor.notes.ui.document.isImageLink]
 * check keys on, so a bare `[[url]]` link renders inline in view mode.
 * The URL is inserted into the note as an ordinary org link.
 */
object AttachmentUploader {
    private val httpClient = Tls.apply(
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
    ).build()

    /** True when the user has configured the upload endpoint and key. */
    fun configured(p: PreferencesData): Boolean = p.attachUrl.isNotBlank() && p.attachKey.isNotBlank()

    /** Upload [uri] and return its stored URL. Throws [UploadException]. */
    suspend fun upload(context: Context, p: PreferencesData, uri: Uri): String =
        withContext(Dispatchers.IO) {
            if (!configured(p)) throw UploadException("Attachment upload is not configured")
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw UploadException("Could not read the picked file")
            val name = fileName(context, uri)
            val mime = context.contentResolver.getType(uri) ?: guessMime(name) ?: "application/octet-stream"
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", name, bytes.toRequestBody(mime.toMediaType()))
                .build()
            val req = Request.Builder()
                .url(p.attachUrl)
                .header("x-api-key", p.attachKey)
                .post(body)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw UploadException("HTTP ${resp.code}: ${text.take(200)}")
                }
                // A JSON-string body and a bare string body are both accepted.
                val url = runCatching { Json.decodeFromString<String>(text) }
                    .getOrElse { text.trim().removeSurrounding("\"") }
                if (!url.startsWith("https://") && !url.startsWith("http://")) {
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
