package com.connor.notes.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** System-event hook for the alarm chain: recompute the agenda and
 *  re-register alarms whenever the environment invalidated them.
 *
 *  - BOOT_COMPLETED: AlarmManager alarms do not survive a reboot. Re-register
 *    the plan, and catch-up-post reminders that came due while the device was
 *    off (same-day only — older missed items stay silent; see
 *    AgendaAlarmPlanner.catchUpCandidates).
 *  - MY_PACKAGE_REPLACED: app updates also clear registered alarms.
 *  - TIME_SET / TIMEZONE_CHANGED / DATE_CHANGED: wall-clock notify times are
 *    computed in the local zone; re-map them onto epochs.
 *  - SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED: the user granted (or
 *    revoked) exact alarms from system settings — flip between
 *    setExactAndAllowWhileIdle and the inexact fallback immediately.
 *
 *  Boot/catch-up work goes through goAsync on IO; refreshes are debounced
 *  (TIME_SET fires in bursts while the user scrolls the picker). */
class AgendaEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val boot = action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (!boot &&
            action != Intent.ACTION_TIME_CHANGED &&
            action != Intent.ACTION_TIMEZONE_CHANGED &&
            action != Intent.ACTION_DATE_CHANGED &&
            action != "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        ) return

        Log.i("AgendaAlarms", "agenda event: $action")
        if (boot) {
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    AgendaAlarms.catchUp(context)
                    AgendaAlarms.refresh(context)
                } catch (t: Throwable) {
                    Log.w("AgendaAlarms", "boot refresh failed", t)
                } finally {
                    pending.finish()
                }
            }
        } else {
            AgendaAlarms.refreshSoon(context)
        }
    }
}
