package com.connor.notes.debugtools

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.connor.notes.NotesApp
import com.connor.notes.notifications.AgendaNotifier
import com.connor.notes.notifications.NoteDeepLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Debug-build-only e2e hook (android:enabled gated on -Papp.e2e): runs the
 * real agenda pass — the exact code path the hourly AgendaWorker runs — on
 * demand, so scripts/android-e2e/notes/notification-tap.sh can post genuine
 * scheduled-task notifications instead of waiting up to an hour for
 * WorkManager. Reads the same on-disk notes (sync engine not needed; the e2e
 * runs with the sync opt-out marker).
 *
 * Usage (process must be alive or at least not force-stopped):
 * ```
 * adb shell am broadcast --include-stopped-packages \
 *   -n com.connor.notes/.debugtools.AgendaTestReceiver \
 *   -a com.connor.notes.debugtools.AGENDA_TEST
 * ```
 */
class AgendaTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i(TAG, "received action=${intent.action}")
        if (intent.action != NoteDeepLink.ACTION_TEST_AGENDA) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AgendaNotifier.notifyDue(context, NotesApp.get(context))
                Log.i(TAG, "agenda pass finished")
            } catch (t: Throwable) {
                Log.w(TAG, "agenda pass failed", t)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "AgendaTestReceiver"
    }
}
