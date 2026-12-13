package com.connor.notes.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.connor.notes.NotesApp
import com.connor.notes.notifications.AgendaWorker
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/** Periodic background sync — calls [CouchSync.pullOnce] to catch up the
 *  `notes` database while the app is closed. Mirrors the `notes` app's
 *  SyncWorker and the original's in-process longpoll (which only runs while the app
 *  is foreground). */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = NotesApp.get(applicationContext)
        // E2E opt-out: no engine will ever exist in this process. The
        // periodic worker is not enqueued in that mode (see
        // [BackgroundScheduler.init]), but a request enqueued before the
        // marker appeared could still fire once — succeed quietly instead
        // of waiting for an engine that is disabled by design.
        if (SyncOptOut.optedOut(applicationContext.filesDir)) return Result.success()
        // Sync not configured: the engine will never exist in this process.
        // Succeed quietly instead of burning the retry budget every period;
        // the user has not turned sync on yet.
        val p = runCatching { NotesApp.get(applicationContext).preferences.load() }.getOrNull()
        if (p == null || !NotesApp.get(applicationContext).preferences.syncConfigured(p)) {
            return Result.success()
        }
        // A WorkManager wake can be what starts this process, racing
        // NotesApp's asynchronous engine creation. Reading app.sync here
        // used to return Result.retry() whenever the wake won the race,
        // and the catch-up waited for the next period — on a cold process
        // the phone could sit on stale notes for a full extra cycle.
        // Await the engine instead; retry only if it never lands.
        val sync = app.sync ?: awaitEngine(app.syncReady, ENGINE_WAIT_MS) { app.sync }
            ?: return Result.retry()
        return try {
            val ok = sync.pullOnce()
            if (ok) {
                // A pull can bring new/edited SCHEDULED/DEADLINE lines —
                // recompute the exact-alarm agenda. (The foreground engine's
                // remoteFileChanges collector in NotesApp covers pulls applied
                // while the UI process is up and subscribed; this hook covers
                // pulls applied by THIS worker, which can be the only thing
                // running after WorkManager started the process.)
                com.connor.notes.notifications.AgendaAlarms.refreshSoon()
                Result.success()
            } else Result.retry()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        /** How long a wake waits for NotesApp's engine creation before
         *  giving up to a retry. Creation is local (state file + client +
         *  a directory count) and normally lands in well under a second,
         *  even on a cold process; 30s is generous headroom, far inside
         *  WorkManager's execution limit. */
        private const val ENGINE_WAIT_MS = 30_000L
    }
}

/** Await the sync engine behind [ready]: returns as soon as [ready] flips
 *  true, or null after [timeoutMs]. [engine] is read only after the flip —
 *  NotesApp assigns the engine before flipping its syncReady, so a true
 *  [ready] with a null [engine] means creation settled without one, and
 *  the caller should treat the wake as failed (retry), never hang. */
internal suspend fun awaitEngine(
    ready: StateFlow<Boolean>,
    timeoutMs: Long,
    engine: () -> CouchSync?,
): CouchSync? = withTimeoutOrNull(timeoutMs) {
    ready.first { it }
    engine()
}

/** Schedules the periodic sync worker and the hourly agenda backup sweep.
 *  Call once from [com.connor.notes.NotesApp.onCreate]. Uses KEEP so re-calling
 *  is idempotent. Primary agenda delivery is AlarmManager exact alarms —
 *  this periodic job is only the sweep/repair path (AgendaWorker). */
object BackgroundScheduler {
    private const val SYNC_WORK = "notes-android-sync"
    private const val AGENDA_WORK = "notes-android-agenda"

    fun init(context: Context) {
        val wm = WorkManager.getInstance(context)
        // E2E sync opt-out: never enqueue the periodic sync worker. Agenda
        // reminders are local-only (they read notes on disk) and stay active.
        if (!SyncOptOut.optedOut(context.filesDir)) {
            wm.enqueueUniquePeriodicWork(
                SYNC_WORK, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).build(),
            )
        }
        wm.enqueueUniquePeriodicWork(
            AGENDA_WORK, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<AgendaWorker>(1, TimeUnit.HOURS).build(),
        )
    }
}
