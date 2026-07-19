package com.connor.notes.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.connor.notes.NotesApp

/** Hourly worker that recomputes agenda entries across synced notes and posts
 *  reminders for items due in the next hour. Mirrors the original's 15-min agenda
 *  refresh (driven there by a Timer + WorkManager). */
class AgendaWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = NotesApp.get(applicationContext)
        return try {
            AgendaNotifier.notifyDue(applicationContext, app)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}
