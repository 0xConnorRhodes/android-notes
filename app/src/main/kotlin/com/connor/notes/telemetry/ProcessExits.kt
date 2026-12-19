package com.connor.notes.telemetry

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.connor.notes.BuildConfig
import java.time.Instant

/**
 * Reports how this process last died, from the system's own records.
 *
 * [NotesApp]'s uncaught-exception handler only fires for a Java exception
 * that reaches the thread's default handler. It never fires for an ANR
 * (the system kills the process, or the user taps "Close app" on the
 * dialog), a native crash (SIGSEGV in the renderer), a low-memory kill, or
 * any other system-initiated death. Those are invisible to the `crash`
 * docs, which is why the Agenda tab could kill the app on 2026-11-27
 * three times and leave nothing in `the_diagnostics_record` (three lone
 * `app_open` sessions on v113, no `crash` doc between them).
 *
 * From API 30 the system keeps the last few exit records per package in
 * [ApplicationExitInfo]: the reason, a description, and for ANR / crash
 * deaths the trace that was captured at the time (the ANR trace includes
 * the main thread's stack). This reads those records at launch and posts
 * each one not yet reported as a `crash` doc, so "why did the app die"
 * is answerable for every kind of death, not just Java exceptions.
 *
 * All IO happens on the caller's background dispatcher (Telemetry's own
 * thread); nothing here runs on the main thread.
 */
object ProcessExitReporter {
    private const val TAG = "Telemetry"
    private const val PREFS = "telemetry"
    private const val KEY_LAST_EXIT_TS = "last_exit_ts"
    /** The version + source hash recorded at the PREVIOUS launch — the
     *  build that was running when the process died. */
    private const val KEY_LAST_VERSION = "last_run_version_code"
    private const val KEY_LAST_HASH = "last_run_source_hash"

    /** Keep only the head of the trace: the ANR file starts with this
     *  process's main thread, which is the stack that matters. */
    private const val TRACE_MAX_CHARS = 32_000
    private const val MAX_RECORDS = 8

    /** Map an [ApplicationExitInfo.getReason] code to the kind of death a
     *  `crash` doc should carry, or null for a death nobody needs to hear
     *  about (a normal exit, the user stopping the app, an update, the
     *  cached-app freezer). Pure, so it is unit-tested on the JVM. */
    fun exitKind(reason: Int): String? = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_CRASH -> "java_crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resource"
        ApplicationExitInfo.REASON_SIGNALED -> "signalled"
        else -> null
    }

    /** Post every abnormal exit of this package since the last call. */
    fun reportNew(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
        // What was running when it died: the version + hash the previous
        // launch recorded here.
        val versionAtExit = prefs.getInt(KEY_LAST_VERSION, -1)
        val hashAtExit = prefs.getString(KEY_LAST_HASH, null)

        val am = app.getSystemService(ActivityManager::class.java) ?: return
        val exits = runCatching {
            am.getHistoricalProcessExitReasons(app.packageName, 0, MAX_RECORDS)
        }.getOrElse { e ->
            Log.w(TAG, "exit reasons unavailable: $e")
            null
        } ?: return

        var newest = lastTs
        var reported = 0
        // Oldest first, so the docs read in the order the deaths happened.
        for (info in exits.sortedBy { it.timestamp }) {
            if (info.timestamp <= lastTs) continue
            newest = maxOf(newest, info.timestamp)
            val kind = exitKind(info.reason) ?: continue
            val trace = runCatching { readTrace(info) }.getOrNull()
            Telemetry.reportProcessExit(
                kind = kind,
                reasonCode = info.reason,
                description = info.description,
                status = info.status,
                pssKb = info.pss,
                rssKb = info.rss,
                exitTsMillis = info.timestamp,
                trace = trace,
                versionCodeAtExit = versionAtExit,
                sourceHashAtExit = hashAtExit,
            )
            reported++
            Log.i(TAG, "process exit reported kind=$kind reason=${info.reason} " +
                "at=${Instant.ofEpochMilli(info.timestamp)} desc=${info.description}")
        }
        prefs.edit()
            .putLong(KEY_LAST_EXIT_TS, newest)
            .putInt(KEY_LAST_VERSION, BuildConfig.VERSION_CODE)
            .putString(KEY_LAST_HASH, BuildConfig.SOURCE_HASH)
            .apply()
        if (reported == 0) Log.i(TAG, "no new process exits to report")
    }

    /** Only ever called from [reportNew], which gates on API 30 (R). */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun readTrace(info: ApplicationExitInfo): String? {
        val stream = info.traceInputStream ?: return null
        return stream.use { s ->
            val buf = ByteArray(TRACE_MAX_CHARS)
            var n = 0
            while (n < buf.size) {
                val r = s.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            String(buf, 0, n, Charsets.UTF_8)
        }
    }
}
