package com.connor.notes.telemetry

import android.content.Context
import android.util.Log
import com.connor.notes.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Credentials
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Best-effort telemetry + crash reporting into a dedicated CouchDB database
 * (`the_diagnostics_record`), separate from the `notes` data DB.
 *
 * [event] is cheap on the caller: it enqueues a snapshot and returns. JSON +
 * HTTP run on a dedicated low-priority thread, batched via `_bulk_docs`, so
 * typing / scrolling / gestures never share Dispatchers.IO with a CouchDB
 * POST. Crashes still write a local file synchronously (process is dying)
 * and attempt a blocking PUT.
 *
 * Never throws, never breaks app function if the DB is unreachable.
 */
object Telemetry {
    private const val TAG = "Telemetry"
    private const val DB_NAME = "the_diagnostics_record"
    private const val CRASH_FILE = "last_crash.json"
    private const val COALESCE_MS = 75L
    private const val MAX_BATCH = 64

    private val dispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "telemetry").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val rng = SecureRandom()
    private val queue = ConcurrentLinkedQueue<PendingEvent>()
    /** Pre-built docs (custom `_id`) waiting for upload; see
     *  [reportProcessExit]. */
    private val docQueue = ConcurrentLinkedQueue<JSONObject>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val workerStarted = AtomicBoolean(false)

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
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 2
                    maxRequestsPerHost = 2
                },
            )
            .build()
    }

    fun init(context: Context) {
        filesDir = context.filesDir
        endpoint = "${BuildConfig.COUCH_URL.trimEnd('/')}/$DB_NAME"
        authHeader = Credentials.basic(BuildConfig.COUCH_USER, BuildConfig.COUCH_PASSWORD)
        device = BuildConfig.COUCH_DEVICE
        sourceHash = BuildConfig.SOURCE_HASH
        startWorker()
        ensureDb()
        // Why did the last process die? On this thread: it reads a trace
        // stream off disk, and an ANR is the one death the crash handler
        // below can never see.
        scope.launch { ProcessExitReporter.reportNew(context.applicationContext) }
    }

    /** Create the DB if missing (idempotent; 412 if it already exists). */
    fun ensureDb() {
        scope.launch { ensureDbBlocking() }
    }

    /** Fire-and-forget event. Safe to call from the main / gesture thread. */
    fun event(type: String, payload: Map<String, Any?> = emptyMap()) {
        if (endpoint == null) return
        queue.add(
            PendingEvent(
                type = type,
                payload = if (payload.isEmpty()) emptyMap() else HashMap(payload),
                ts = Instant.now().toString(),
            ),
        )
        wake.trySend(Unit)
    }

    /** Record a crash from an [UncaughtExceptionHandler]. Writes a local file
     *  synchronously (so it survives process death) and then attempts a
     *  blocking PUT — best effort, never rethrows. */
    fun reportCrash(thread: Thread, throwable: Throwable) {
        val payload = JSONObject().apply {
            put("thread", thread.name)
            put("exception", throwable.javaClass.name)
            put("message", throwable.message ?: "")
            put("stack", throwable.stackTraceToString())
        }
        val doc = baseDoc("crash", ts = Instant.now().toString(), payloadJson = payload).apply {
            put("_id", "crash-${System.currentTimeMillis()}-${newId()}")
        }
        runCatching {
            val f = File(filesDir, CRASH_FILE)
            f.parentFile?.mkdirs()
            f.writeText(doc.toString())
        }
        val ep = endpoint
        if (ep != null) {
            val id = doc.optString("_id")
            runCatching { putDoc("$ep/${enc(id)}", doc) }
        }
        Log.e(TAG, "crash on ${thread.name}: $throwable")
    }

    /** Record an abnormal process death found in the system's exit history
     *  (see [ProcessExitReporter]): an ANR, a native crash, a low-memory
     *  kill. A `crash` doc, so the usual crash query finds it; the payload
     *  says which kind and carries the trace the system took at the time.
     *
     *  Idempotent: the `_id` derives from the exit time, so reporting the
     *  same death twice collides on the server and the second is dropped.
     *  Queued like an event, because unlike [reportCrash] this process is
     *  not the one dying. */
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
        val payload = JSONObject().apply {
            put("source", "exit_info")
            put("kind", kind)
            put("reason_code", reasonCode)
            put("message", description ?: "")
            put("status", status)
            put("pss_kb", pssKb)
            put("rss_kb", rssKb)
            // The doc's own version fields describe THIS (reporting)
            // launch; these say what was running when it died.
            put("version_code_at_exit", versionCodeAtExit)
            put("source_hash_at_exit", sourceHashAtExit ?: "")
            put("reported_at", Instant.now().toString())
            if (trace != null) put("stack", trace)
        }
        val doc = baseDoc(
            "crash",
            ts = Instant.ofEpochMilli(exitTsMillis).toString(),
            payloadJson = payload,
        ).apply { put("_id", "exit-$exitTsMillis-$kind") }
        docQueue.add(doc)
        wake.trySend(Unit)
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
                val id = doc.optString("_id", "crash-${newId()}")
                putDoc("$ep/${enc(id)}", doc)
            }
            runCatching { f.delete() }
        }
    }

    private fun startWorker() {
        if (!workerStarted.compareAndSet(false, true)) return
        scope.launch {
            for (signal in wake) {
                delay(COALESCE_MS)
                flushQueue()
            }
        }
    }

    private fun flushQueue() {
        val ep = endpoint ?: return
        while (true) {
            val doc = docQueue.poll() ?: break
            post(ep, doc)
        }
        while (true) {
            val batch = ArrayList<PendingEvent>(MAX_BATCH)
            while (batch.size < MAX_BATCH) {
                val next = queue.poll() ?: break
                batch.add(next)
            }
            if (batch.isEmpty()) return
            if (!postBulk(ep, batch)) {
                for (e in batch) post(ep, docFrom(e))
            }
        }
    }

    private fun ensureDbBlocking() {
        val ep = endpoint ?: return
        runCatching {
            val req = Request.Builder().url(ep)
                .header("Authorization", authHeader)
                .put(EMPTY_BODY.toRequestBody(JSON))
                .build()
            client.newCall(req).execute().close()
        }
    }

    private fun docFrom(event: PendingEvent): JSONObject =
        baseDoc(event.type, event.ts, toJson(event.payload).takeIf { event.payload.isNotEmpty() })

    private fun baseDoc(type: String, ts: String, payloadJson: JSONObject?): JSONObject {
        val doc = JSONObject()
        if (payloadJson != null) doc.put("payload", payloadJson)
        doc.put("type", type)
        doc.put("device", device)
        doc.put("session", session)
        doc.put("ts", ts)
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

    private fun postBulk(urlBase: String, batch: List<PendingEvent>): Boolean {
        val docs = JSONArray()
        for (e in batch) docs.put(docFrom(e))
        val body = JSONObject().put("docs", docs)
        var code = httpPost("$urlBase/_bulk_docs", body) ?: return false
        if (code == 404) {
            ensureDbBlocking()
            code = httpPost("$urlBase/_bulk_docs", body) ?: return false
        }
        return code in 200..299
    }

    private fun post(url: String, doc: JSONObject) {
        var code = httpPost(url, doc) ?: return
        if (code == 404) {
            ensureDbBlocking()
            httpPost(url, doc)
        }
    }

    private fun httpPost(url: String, doc: JSONObject): Int? = runCatching {
        val req = Request.Builder().url(url)
            .header("Authorization", authHeader)
            .header("Content-Type", "application/json; charset=utf-8")
            .post(doc.toString().toRequestBody(JSON))
            .build()
        client.newCall(req).execute().use { it.code }
    }.getOrNull()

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

    private data class PendingEvent(
        val type: String,
        val payload: Map<String, Any?>,
        val ts: String,
    )

    private val JSON = "application/json; charset=utf-8".toMediaType()
    private const val EMPTY_BODY = ""
}
