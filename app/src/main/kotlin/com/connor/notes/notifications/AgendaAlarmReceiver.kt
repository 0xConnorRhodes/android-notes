package com.connor.notes.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.connor.notes.NotesApp
import com.connor.notes.org.AgendaEntry
import com.connor.notes.telemetry.Telemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Fires at a scheduled agenda reminder time (registered by [AgendaAlarms]).
 *
 *  Delivery contract: post the reminder card AT the scheduled time (not
 *  before), from a possibly-dead process — this broadcast is what starts it.
 *  Steps:
 *   1. Verify the reminder is still planned (note re-read from disk): an
 *      entry edited, rescheduled, marked DONE/CLOSED, or deleted between
 *      registration and firing must stay silent.
 *   2. Skip if a posted marker already exists (the sweep already delivered
 *      it — one card, never two).
 *   3. Post via [AgendaNotifier.postDue] — same channel, same stable
 *      per-(note,title) notification id, same unique group and tap deep link
 *      the notification-tap e2e asserts on.
 *   4. Re-register the alarm chain (next occurrence of a repeater, next
 *      items) — the chain never needs the app process to stay alive.
 *
 *  goAsync: re-reading one note + re-registering all alarms is more than a
 *  few milliseconds; the 10-second broadcast window covers it with margin. */
class AgendaAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AgendaAlarms.ACTION_FIRE) return
        val path = intent.getStringExtra(AgendaAlarms.EXTRA_PATH) ?: return
        val title = intent.getStringExtra(AgendaAlarms.EXTRA_TITLE) ?: return
        val deadline = intent.getBooleanExtra(AgendaAlarms.EXTRA_DEADLINE, false)
        val at = intent.getLongExtra(AgendaAlarms.EXTRA_AT, 0L)

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                var outcome = "posted"
                val app = NotesApp.getOrNull()
                if (app == null) {
                    outcome = "no-app"
                } else {
                    val prefsHour = runCatching { app.preferences.load().agendaDateOnlyHour }
                        .getOrDefault(AgendaAlarmPlanner.DEFAULT_DATE_ONLY_HOUR)
                    val text = AgendaAlarms.collectNotes(app)
                        .firstOrNull { it.first == path }?.second
                    val stillPlanned = text != null &&
                        AgendaAlarmPlanner.stillPlanned(text, title, deadline, at, prefsHour)
                    val alarmType = if (deadline) AgendaEntry.Type.deadline else AgendaEntry.Type.scheduled
                    val alarm = PlannedAlarm(path, title, alarmType, at)
                    when {
                        !stillPlanned -> outcome = "stale"
                        AgendaAlarms.isPosted(context, alarm) -> outcome = "already-posted"
                        else -> AgendaAlarms.postAlarm(context, path, title, deadline, at, "alarm")
                    }
                }
                Telemetry.event("agenda_alarm_fired", mapOf("path" to path, "at" to at, "outcome" to outcome))
                // Chain the next alarm(s) — repeaters and the following items.
                app?.let { AgendaAlarms.refresh(it) }
            } catch (t: Throwable) {
                Log.w("AgendaAlarms", "alarm fire handling failed for $path @ $at", t)
            } finally {
                pending.finish()
            }
        }
    }
}
