package com.connor.notes.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/** Backup sweep for agenda reminders (hourly PeriodicWorkRequest). The
 *  PRIMARY delivery path is AlarmManager exact alarms (AgendaAlarms +
 *  AgendaAlarmReceiver); this worker exists to heal that path, never to
 *  pre-empt it:
 *
 *  - catch-up post ONLY items whose scheduled time has already passed (same
 *    local day, bounded by AgendaAlarmPlanner.catchUpCandidates) and that
 *    have no posted marker — a working alarm never gets a duplicate card.
 *  - re-register the alarm chain, healing a broken chain (e.g. a fire
 *    receiver that never ran, or inexact-alarm fallback drift).
 *
 *  It can never deliver early: everything it posts is already past due. */
class AgendaWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            AgendaAlarms.catchUp(applicationContext)
            AgendaAlarms.refresh(applicationContext)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}
