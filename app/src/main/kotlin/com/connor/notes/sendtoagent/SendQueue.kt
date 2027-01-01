package com.connor.notes.sendtoagent

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.connor.notes.NotesApp
import com.connor.notes.R
import com.connor.notes.net.Tls
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * On-disk queue for Send to Agent messages. Each send is a directory
 * filesDir/agent_send/<sendId>/ holding payload.json (the text
 * message, or empty for voice) plus the captured [NoteSendContext],
 * and audio.ogg for voice sends. The sendId is minted once here and
 * never changes across retries: the server dedupes on it and uses it
 * as the side-chat session id, so a retry can never create a second
 * chat. Files are deleted only on a confirmed 2xx.
 */
object SendStore {
    fun dir(context: Context, sendId: String) =
        File(File(context.filesDir, "agent_send"), sendId)

    fun enqueueText(context: Context, ctx: NoteSendContext, message: String): String =
        enqueue(context, ctx, message, audioFile = null)

    fun enqueueAudio(context: Context, ctx: NoteSendContext, recorded: File): String {
        val sendId = UUID.randomUUID().toString()
        val dir = dir(context, sendId).apply { mkdirs() }
        // Keep the recording's real extension (ogg/m4a/3gp): the
        // worker derives the upload part name and MIME from it.
        recorded.copyTo(File(dir, "audio.${recorded.extension}"), overwrite = true)
        recorded.delete()
        writePayload(dir, ctx, message = "")
        schedule(context, sendId)
        return sendId
    }

    fun enqueue(context: Context, ctx: NoteSendContext, message: String, audioFile: File?): String {
        val sendId = UUID.randomUUID().toString()
        val dir = dir(context, sendId).apply { mkdirs() }
        if (audioFile != null) audioFile.copyTo(File(dir, "audio.${audioFile.extension}"), overwrite = true)
        writePayload(dir, ctx, message)
        schedule(context, sendId)
        return sendId
    }

    private fun writePayload(dir: File, ctx: NoteSendContext, message: String) {
        val json = JSONObject()
            .put("message", message)
            .put("notePath", ctx.notePath)
            .put("noteTitle", ctx.noteTitle)
            .put("noteContent", ctx.noteContent)
            .put("scope", ctx.scope)
            .put("contextText", ctx.contextText)
            .put("contextHeading", ctx.contextHeading)
            .put("cursorLine", ctx.cursorLine ?: JSONObject.NULL)
        File(dir, "payload.json").writeText(json.toString())
    }

    /** The stored voice clip of a send (audio.<ext>), or null for a
     *  text-only send. The extension carries the [RecordFormat]. */
    fun loadAudio(dir: File): File? =
        dir.listFiles()?.firstOrNull { it.isFile && it.name.startsWith("audio.") }
            ?.takeIf { it.length() > 0 }

    fun load(context: Context, sendId: String): Pair<JSONObject, File?> {
        val dir = dir(context, sendId)
        val json = JSONObject(File(dir, "payload.json").readText())
        return json to loadAudio(dir)
    }

    fun delete(context: Context, sendId: String) {
        dir(context, sendId).deleteRecursively()
    }

    private fun schedule(context: Context, sendId: String) {
        val request = OneTimeWorkRequestBuilder<SendWorker>()
            .setInputData(workDataOf(SendWorker.KEY_SEND_ID to sendId))
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL, SendQueuePolicy.BACKOFF_SECONDS, TimeUnit.SECONDS
            )
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }
}

/** Uploads one queued send to the user-configured agent endpoint (a
 *  full URL entered in Settings; the queue is only fed while the
 *  endpoint and token are set). Policy is
 *  [SendQueuePolicy.decide] (mirrors the assistant proxy
 *  UploadWorker): 2xx deletes and stays silent, 4xx is permanent,
 *  5xx/network retries with backoff up to MAX_ATTEMPTS, and every
 *  terminal failure posts exactly one notification. */
class SendWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val sendId = inputData.getString(KEY_SEND_ID) ?: return Result.failure()
        val p = try {
            NotesApp.get(applicationContext).preferences.load()
        } catch (e: Exception) {
            return Result.failure()
        }
        if (p.agentUrl.isBlank() || p.agentToken.isBlank()) {
            // Feature disabled by an empty configuration: nothing to
            // upload to. Drop the queued send quietly.
            runCatching { SendStore.delete(applicationContext, sendId) }
            return Result.success()
        }
        val (json, audio) = try {
            SendStore.load(applicationContext, sendId)
        } catch (e: Exception) {
            return Result.failure()
        }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("send_id", sendId)
            .addFormDataPart("note_path", json.optString("notePath"))
            .addFormDataPart("note_title", json.optString("noteTitle"))
            .addFormDataPart("note_content", json.optString("noteContent"))
            .addFormDataPart("context_scope", json.optString("scope", "full"))
            .addFormDataPart("context_text", json.optString("contextText"))
            .addFormDataPart("context_heading", json.optString("contextHeading"))
        if (!json.isNull("cursorLine")) {
            body.addFormDataPart("cursor_line", json.optInt("cursorLine").toString())
        }
        val message = json.optString("message")
        if (message.isNotEmpty()) {
            body.addFormDataPart("message", message)
        }
        if (audio != null) {
            // Name and MIME the part after the format that actually
            // recorded it; queued sends from the older build stored
            // audio.ogg and keep uploading as note.ogg.
            val format = RecordFormat.byExtension(audio.extension) ?: RecordFormat.OGG_OPUS
            body.addFormDataPart("audio", format.uploadFilename, audio.asRequestBody(format.mimeType.toMediaType()))
        }
        val request = Request.Builder()
            .url(p.agentUrl)
            .header("x-agent-token", p.agentToken)
            .post(body.build())
            .build()
        val code: Int? = try {
            Tls.newClient().newCall(request).execute().use { it.code }
        } catch (e: Exception) {
            null
        }
        return when (SendQueuePolicy.decide(code, runAttemptCount + 1)) {
            UploadOutcome.SUCCESS -> {
                SendStore.delete(applicationContext, sendId)
                Result.success()
            }
            UploadOutcome.RETRY -> Result.retry()
            UploadOutcome.PERMANENT_FAILURE -> {
                SendFailureNotifier.notifyFailed(applicationContext)
                Result.failure()
            }
        }
    }

    companion object {
        const val KEY_SEND_ID = "send_id"
    }
}

/** The one terminal-failure notification for a queued send. */
object SendFailureNotifier {
    private const val CHANNEL_ID = "agent_send_failures"
    private const val NOTIFICATION_ID = 4207

    fun notifyFailed(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        // NotificationChannel is API 26+; on 24/25 notify works without a
        // channel, same fallback as AgendaNotifier.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Send to Agent failures", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_asterisk)
            .setContentTitle("Message to Agent could not be sent")
            .setContentText("A Send to Agent message from Notes failed to deliver.")
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS not granted: the failure stays visible
            // only in the queue files, same as the proxy's fallback.
        }
    }
}
