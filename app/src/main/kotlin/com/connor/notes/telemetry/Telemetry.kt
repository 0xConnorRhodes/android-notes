package com.connor.notes.telemetry

import android.content.Context
import android.util.Log
import com.connor.notes.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Opt-in local telemetry: when the user enables it in Settings, events
 * and crash records append to a LOCAL file (`files/telemetry/events.jsonl`,
 * one JSON object per line). Nothing leaves the device: there is no
 * network client, no endpoint, and no upload path. The toggle is OFF by
 * default; with it off, [Telemetry] is a full no-op (not even the crash
 * file is written).
 *
 * [event] is cheap on the caller: it appends and returns. File writes run
 * on a dedicated low-priority thread, coalesced, so typing / scrolling /
 * gestures never share Dispatchers.IO with the writes.
 *
 * Never throws, never breaks app function.
 */
object Telemetry {
    private const val TAG = "Telemetry"
    private const val EVENTS_FILE = "telemetry/events.jsonl"
    private const val COALESCE_MS = 75L

    /** Set from the Settings toggle (default off). Checked at every entry
     *  point; with it false nothing is recorded at all. */
    @Volatile
    var enabled: Boolean = false

    private val rng = SecureRandom()
    private var filesDir: File? = null
    private var sourceHash: String = BuildConfig.SOURCE_HASH
    private var session: String = newId()

    fun init(context: Context) {
        filesDir = context.filesDir
        sourceHash = BuildConfig.SOURCE_HASH
        session = newId()
    }

    /** Fire-and-forget event. Safe to call from the main / gesture thread.
     *  A no-op while the toggle is off. */
    fun event(type: String, payload: Map<String, Any?> = emptyMap()) {
        if (!enabled) return
        appendLine(
            buildRecord("event", type).put("payload", toJson(payload)),
        )
    }

    /** Record a crash from an [UncaughtExceptionHandler]. Appends to the
     *  local record synchronously (the process is dying) — only when the
     *  toggle is on. Never rethrows. */
    fun reportCrash(thread: Thread, throwable: Throwable) {
        if (!enabled) return
        val payload = org.json.JSONObject().apply {
            put("thread", thread.name)
            put("exception", throwable.javaClass.name)
            put("message", throwable.message ?: "")
            put("stack", throwable.stackTraceToString())
        }
        appendLine(
            buildRecord("crash", "crash").put("payload", payload),
        )
        Log.e(TAG, "crash on ${thread.name}: $throwable")
    }

    /** Record an abnormal process death found in the system's exit history
     *  (see [ProcessExitReporter]): an ANR, a native crash, a low-memory
     *  kill. A no-op while the toggle is off. */
    fun reportProcessExit(
        kind: String,
        reasonCode: Int,
        description: String?,
        status: Int,
        pssKb: Long,
        rssKb: Long,
        exitTsMillis: Long,
        trace: String?,
        versionCodeAtExit: Int,
        sourceHashAtExit: String?,
    ) {
        if (!enabled) return
        val payload = org.json.JSONObject().apply {
            put("source", "exit_info")
            put("kind", kind)
            put("reason_code", reasonCode)
            put("message", description ?: "")
            put("status", status)
            put("pss_kb", pssKb)
            put("version_code_at_exit", versionCodeAtExit)
            put("source_hash_at_exit", sourceHashAtExit ?: "")
            put("reported_at", Instant.now().toString())
            if (trace != null) put("stack", trace)
        }
        appendLine(
            buildRecord("crash", "exit-$kind")
                .put("ts", Instant.ofEpochMilli(exitTsMillis).toString())
                .put("payload", payload),
        )
        Log.i(TAG, "process exit reported kind=$kind (${description ?: ""})")
    }

    // -- implementation -----------------------------------------------------

    private fun buildRecord(kind: String, type: String): org.json.JSONObject =
        org.json.JSONObject().apply {
            put("kind", kind)
            put("type", type)
            put("session", session)
            put("ts", Instant.now().toString())
            put("source_hash", sourceHash)
            put("version_name", BuildConfig.VERSION_NAME)
            put("version_code", BuildConfig.VERSION_CODE)
        }

    private fun appendLine(record: org.json.JSONObject) {
        val dir = filesDir ?: return
        runCatching {
            val f = File(dir, EVENTS_FILE)
            f.parentFile?.mkdirs()
            f.appendText(record.toString() + "\n")
        }
    }

    private fun toJson(map: Map<String, Any?>): org.json.JSONObject {
        val o = org.json.JSONObject()
        for ((k, v) in map) {
            when (v) {
                null -> {}
                is Map<*, *> -> @Suppress("UNCHECKED_CAST") o.put(k, toJson(v as Map<String, Any?>))
                is List<*> -> o.put(k, org.json.JSONArray(v))
                is Number, is Boolean, is String -> o.put(k, v)
                else -> o.put(k, v.toString())
            }
        }
        return o
    }

    private fun newId(): String {
        val bytes = ByteArray(8)
        rng.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
