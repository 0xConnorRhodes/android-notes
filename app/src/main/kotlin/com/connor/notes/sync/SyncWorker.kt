package com.connor.notes.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.connor.notes.NotesApp
import com.connor.notes.notifications.AgendaWorker
import java.util.concurrent.TimeUnit

/** Periodic background sync — calls [CouchSync.pullOnce] to catch up the
 *  `notes` database while the app is closed. Mirrors the `notes` app's
 *  SyncWorker and the original's in-process longpoll (which only runs while the app
 *  is foreground). */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = NotesApp.get(applicationContext)
        val sync = app.sync ?: return Result.retry()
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
