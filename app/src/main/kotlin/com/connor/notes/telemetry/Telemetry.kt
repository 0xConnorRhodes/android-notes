package com.connor.notes.telemetry

import android.content.Context
import android.util.Log
import com.connor.notes.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Best-effort telemetry + crash reporting into a dedicated CouchDB database
 * (`the_diagnostics_record`), separate from the `notes` data DB.
 *
 * Why this exists: the synced-notes viewer crashed on tap with no visible
 * stack trace, and the sync engine's transient failures were invisible. This
 * gives remote visibility — every event is one JSON document:
 *
 *   { type, device, session, ts, source_hash, payload }
 *
 * Crash reports carry the full stack trace in `payload.stack` and are written
 * to a local file *before* the process dies (network in an
 * UncaughtExceptionHandler is unreliable), then re-flushed on the next launch.
 *
 * Never throws, never blocks the UI (except the crash path, which is already
 * dying), and never breaks app function if the DB is unreachable.
 */
object Telemetry {
    private const val TAG = "Telemetry"
    private const val DB_NAME = "the_diagnostics_record"
    private const val CRASH_FILE = "last_crash.json"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rng = SecureRandom()

    private var endpoint: String? = null
    private var authHeader: String = ""
    private var device: String = "unknown"
    private var sourceHash: String = BuildConfig.SOURCE_HASH
    private var session: String = newId()
    private var filesDir: File? = null

    /** Separate client with short timeouts so telemetry never hangs anything. */
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    fun init(context: Context) {
        filesDir = context.filesDir
        endpoint = "${BuildConfig.COUCH_URL.trimEnd('/')}/$DB_NAME"
        authHeader = Credentials.basic(BuildConfig.COUCH_USER, BuildConfig.COUCH_PASSWORD)
        device = BuildConfig.COUCH_DEVICE
        sourceHash = BuildConfig.SOURCE_HASH
    }

    /** Fire-and-forget event. */
    fun event(type: String, payload: Map<String, Any?> = emptyMap()) {
        val ep = endpoint ?: return
        val doc = baseDoc(type, payload)
        scope.launch { post(ep, doc) }
    }

    /** Record a crash from an [UncaughtExceptionHandler]. Writes a local file
     *  synchronously (so it survives process death) and then attempts a
     *  blocking POST — best effort, never rethrows. */
    fun reportCrash(thread: Thread, throwable: Throwable) {
        val payload = JSONObject().apply {
            put("thread", thread.name)
            put("exception", throwable.javaClass.name)
            put("message", throwable.message ?: "")
            put("stack", throwable.stackTraceToString())
        }
        val doc = baseDoc("crash", null).apply {
            // Deterministic-ish id so a re-flush after a reboot is idempotent.
            put("_id", "crash-${System.currentTimeMillis()}-${newId()}")
            put("payload", payload)
        }
        // 1. Persist locally (synchronous, reliable).
        runCatching {
            val f = File(filesDir, CRASH_FILE)
            f.parentFile?.mkdirs()
            f.writeText(doc.toString())
        }
        // 2. Best-effort synchronous upload by _id (idempotent — a later
        //    flushPendingCrash re-PUT of the same _id just 409s).
        val ep = endpoint
        if (ep != null) {
            val id = doc.optString("_id")
            runCatching { putDoc("$ep/${enc(id)}", doc) }
        }
        Log.e(TAG, "crash on ${thread.name}: $throwable")
    }

    /** On launch, re-upload any crash captured last run, then delete it. */
    fun flushPendingCrash() {
        val ep = endpoint ?: return
        val dir = filesDir ?: return
        scope.launch {
            val f = File(dir, CRASH_FILE)
            if (!f.exists()) return@launch
            runCatching {
                val doc = JSONObject(f.readText())
                // PUT by _id so a duplicate (already flushed) just 409s.
                val id = doc.optString("_id", "crash-${newId()}")
                putDoc("$ep/${enc(id)}", doc)
            }
            runCatching { f.delete() }
        }
    }

    private fun baseDoc(type: String, payload: Map<String, Any?>?): JSONObject {
        val doc = JSONObject()
        if (payload != null) doc.put("payload", toJson(payload))
        doc.put("type", type)
        doc.put("device", device)
        doc.put("session", session)
        doc.put("ts", Instant.now().toString())
        doc.put("source_hash", sourceHash)
        doc.put("version_name", BuildConfig.VERSION_NAME)
        doc.put("version_code", BuildConfig.VERSION_CODE)
        return doc
    }

    private fun toJson(map: Map<String, Any?>): JSONObject {
        val o = JSONObject()
        for ((k, v) in map) {
            when (v) {
                null -> {}
                is Map<*, *> -> @Suppress("UNCHECKED_CAST") o.put(k, toJson(v as Map<String, Any?>))
                is List<*> -> o.put(k, JSONArray(v))
                is Number, is Boolean, is String -> o.put(k, v)
                else -> o.put(k, v.toString())
            }
        }
        return o
    }

    private fun post(url: String, doc: JSONObject) {
        runCatching {
            val req = Request.Builder().url(url)
                .header("Authorization", authHeader)
                .header("Content-Type", "application/json; charset=utf-8")
                .post(doc.toString().toRequestBody(JSON))
                .build()
            client.newCall(req).execute().close()
        }
    }

    private fun putDoc(url: String, doc: JSONObject) {
        runCatching {
            val req = Request.Builder().url(url)
                .header("Authorization", authHeader)
                .header("Content-Type", "application/json; charset=utf-8")
                .put(doc.toString().toRequestBody(JSON))
                .build()
            client.newCall(req).execute().close()
        }
    }

    private fun newId(): String {
        val bytes = ByteArray(8)
        rng.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private val JSON = "application/json; charset=utf-8".toMediaType()
}
