package com.connor.notes.notifications

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.connor.notes.NotesApp
import com.connor.notes.org.AgendaEntry
import com.connor.notes.telemetry.Telemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Calendar

// ===========================================================================
// Exact-alarm delivery for agenda reminders (AlarmManager path).
//
// Replaces the hourly poll as the PRIMARY delivery: AgendaAlarmPlanner maps
// the notes on disk to concrete wall-clock notify times, this object registers
// them as AlarmManager.setExactAndAllowWhileIdle alarms (fires even in Doze
// with the process dead), and AgendaAlarmReceiver posts the card at fire time
// and re-registers the chain (chain scheduling: at most MAX_REGISTERED alarms
// exist at once; every fire and every refresh trigger recomputes them).
//
// Refresh triggers — any moment the agenda can change: app start, a sync pull
// applying remote changes (CouchSync.remoteFileChanges + SyncWorker), any
// note save/create/rename in the app, BOOT_COMPLETED, MY_PACKAGE_REPLACED,
// time/timezone/date change, exact-alarm permission state change, and every
// alarm fire. refresh() is a full recompute: it cancels registered alarms
// that are no longer planned (edited/rescheduled/DONE/CLOSED/deleted notes
// must not fire) and registers the new plan.
//
// Degraded mode: on Android 12+ without canScheduleExactAlarms() the same
// alarms register via setAndAllowWhileIdle (inexact, Doze-deferrable) and the
// hourly AgendaWorker sweep still catch-up-posts anything apparently missed,
// so reminders keep working — late rather than never. Settings surfaces the
// raw permission state (ExactAlarmRow) with a button into the system dialog.
//
// Duplicate suppression: every posted reminder (alarm fire or sweep catch-up)
// records a (path,title,at) marker; the sweep only posts passed reminders
// whose marker is absent, so a working alarm path plus a sweep can never
// double-post the same card.
// ===========================================================================
object AgendaAlarms {
    private const val TAG = "AgendaAlarms"
    const val ACTION_FIRE = "com.connor.notes.notifications.AGENDA_ALARM_FIRE"
    const val EXTRA_PATH = "path"
    const val EXTRA_TITLE = "title"
    const val EXTRA_DEADLINE = "deadline"
    const val EXTRA_AT = "at"

    /** Quota-friendly bound on concurrently-registered exact alarms. */
    const val MAX_REGISTERED = 8

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class AlarmKey(
        val rc: Int,
        val path: String,
        val title: String,
        val deadline: Boolean,
        val at: Long,
    )

    /** Process-lifetime scope for refresh work; survives any screen. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Pending debounced refresh — bursts of saves/pulls collapse into one
     *  recompute [DEBOUNCE_MS] after the last trigger. */
    @Volatile private var debounceJob: Job? = null
    private const val DEBOUNCE_MS = 1500L

    // --- Trigger entry points ---------------------------------------------

    /** Coalesced refresh from save/pull/sync hooks. Safe from anywhere in the
     *  app process; no-ops if the Application isn't up (unit tests). */
    fun refreshSoon() {
        val app = NotesApp.getOrNull() ?: return
        refreshSoon(app)
    }

    fun refreshSoon(context: Context) {
        val app = context.applicationContext as? NotesApp ?: return
        synchronized(this) {
            debounceJob?.cancel()
            debounceJob = scope.launch {
                delay(DEBOUNCE_MS)
                refresh(app)
            }
        }
    }

    /** Recompute the agenda from the notes on disk and re-register alarms.
     *  Cancels registered-but-no-longer-planned alarms; registers the new
     *  plan (exact if permitted, inexact as fallback). */
    suspend fun refresh(context: Context) {
        val app = context.applicationContext as? NotesApp ?: return
        val prefs = runCatching { app.preferences.load() }.getOrNull()
        val dateOnlyHour = prefs?.agendaDateOnlyHour ?: AgendaAlarmPlanner.DEFAULT_DATE_ONLY_HOUR
        val now = Calendar.getInstance()
        val plan = AgendaAlarmPlanner.plan(collectNotes(app), now, dateOnlyHour)
        register(context, plan, now)
    }

    /** Backup-sweep catch-up: post reminders whose notify time has passed,
     *  fall on today, and have no posted marker (i.e. the alarm path missed
     *  them — device off at fire time, or inexact alarms deferred past the
     *  point of usefulness). Never posts future items; never duplicates a
     *  card the alarm already delivered. */
    suspend fun catchUp(context: Context) {
        val app = context.applicationContext as? NotesApp ?: return
        val prefs = runCatching { app.preferences.load() }.getOrNull()
        val dateOnlyHour = prefs?.agendaDateOnlyHour ?: AgendaAlarmPlanner.DEFAULT_DATE_ONLY_HOUR
        val now = Calendar.getInstance()
        val due = AgendaAlarmPlanner.catchUpCandidates(collectNotes(app), now, dateOnlyHour)
        var posted = 0
        for (alarm in due) {
            if (isPosted(context, alarm)) continue
            postAlarm(context, alarm.path, alarm.title, alarm.type == AgendaEntry.Type.deadline, alarm.notifyAtMillis, "sweep")
            posted++
        }
        if (posted > 0) {
            Log.i(TAG, "catchUp posted $posted missed reminder(s)")
            Telemetry.event("agenda_catchup_posted", mapOf("count" to posted))
        }
    }

    /** Exact-alarm permission, raw. Always true below Android 12 (no gate
     *  exists); on 12+ mirrors the system appop. */
    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(AlarmManager::class.java) ?: return false
        return am.canScheduleExactAlarms()
    }

    /** System settings screen for this app's exact-alarm permission. */
    fun exactAlarmSettingsIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val uri = android.net.Uri.parse("package:${context.packageName}")
        return Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, uri)
    }

    // --- Registration -----------------------------------------------------

    private suspend fun register(context: Context, plan: List<PlannedAlarm>, now: Calendar) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val sp = context.getSharedPreferences("agenda_alarms", Context.MODE_PRIVATE)
        val registered = runCatching {
            json.decodeFromString<List<AlarmKey>>(sp.getString("registered", "[]") ?: "[]")
        }.getOrDefault(emptyList())

        val exactAllowed = canScheduleExact(context)
        val newKeys = LinkedHashMap<Int, AlarmKey>()
        for (p in plan) {
            val rc = alarmRc(p.path, p.title, p.notifyAtMillis)
            if (!newKeys.containsKey(rc)) {
                newKeys[rc] = AlarmKey(rc, p.path, p.title, p.type == AgendaEntry.Type.deadline, p.notifyAtMillis)
            }
        }

        // Cancel everything registered that is no longer planned — this is
        // what makes edited/rescheduled/DONE/CLOSED/deleted notes silent.
        var cancelled = 0
        for (old in registered) {
            if (newKeys.containsKey(old.rc)) continue
            runCatching { am.cancel(firePendingIntent(context, old)) }
                .onSuccess { cancelled++ }
                .onFailure { Log.w(TAG, "cancel failed rc=${old.rc}", it) }
        }

        var scheduled = 0
        var fallback = 0
        for (key in newKeys.values) {
            val pi = firePendingIntent(context, key)
            val ok = runCatching {
                if (exactAllowed) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, key.at, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, key.at, pi)
                }
            }.isSuccess
            if (ok) {
                scheduled++
                if (!exactAllowed) fallback++
            } else {
                Log.w(TAG, "failed to register alarm rc=${key.rc} at=${key.at}")
            }
        }

        sp.edit().putString("registered", json.encodeToString(newKeys.values.toList())).apply()
        if (scheduled > 0 || cancelled > 0) {
            Log.i(TAG, "registered $scheduled alarm(s) ($cancelled cancelled, exact=$exactAllowed, next=${newKeys.values.minOfOrNull { it.at }})")
            Telemetry.event(
                "agenda_alarms_scheduled",
                mapOf("count" to scheduled, "cancelled" to cancelled, "exact" to exactAllowed),
            )
        }
    }

    /** PendingIntent for one alarm's fire broadcast. Identity = component +
     *  action + request code (which encodes path+title+time); extras ride
     *  along for the receiver. */
    private fun firePendingIntent(context: Context, key: AlarmKey): PendingIntent {
        val intent = Intent(context, AgendaAlarmReceiver::class.java)
            .setAction(ACTION_FIRE)
            .putExtra(EXTRA_PATH, key.path)
            .putExtra(EXTRA_TITLE, key.title)
            .putExtra(EXTRA_DEADLINE, key.deadline)
            .putExtra(EXTRA_AT, key.at)
        return PendingIntent.getBroadcast(
            context, key.rc, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Distinct per (note, entry, notify time) request code so a repeater's
     *  successive occurrences never overwrite each other's PendingIntents
     *  (collisions are dropped from the plan by the distinctBy on rc). */
    internal fun alarmRc(path: String, title: String, at: Long): Int =
        ((31 * path.hashCode() + title.hashCode()) * 1000003 + (at.toInt())) and 0x7fffffff

    // --- Firing / posting ---------------------------------------------------

    /** Post one reminder card now. Same channel, stable per-(note,title)
     *  notification id, unique group and tap deep link as the old notifyDue
     *  path (notification-tap e2e depends on that identity). */
    fun postAlarm(context: Context, path: String, title: String, deadline: Boolean, at: Long, source: String) {
        AgendaNotifier.postDue(context, path, title, deadline)
        markPosted(context, path, title, at)
        Telemetry.event(
            "agenda_alarm_posted",
            mapOf("path" to path, "at" to at, "source" to source, "exact_allowed" to canScheduleExact(context)),
        )
    }

    // --- Posted markers -----------------------------------------------------

    private const val MARKER_PREFS = "agenda_posted"
    private const val MARKER_KEY = "posted"

    @Serializable
    private data class Mark(val p: String, val t: String, val a: Long)

    private fun marks(context: Context): MutableList<Mark> =
        runCatching {
            json.decodeFromString<List<Mark>>(
                context.getSharedPreferences(MARKER_PREFS, Context.MODE_PRIVATE)
                    .getString(MARKER_KEY, "[]") ?: "[]"
            )
        }.getOrDefault(emptyList()).toMutableList()

    private fun writeMarks(context: Context, marks: List<Mark>) {
        context.getSharedPreferences(MARKER_PREFS, Context.MODE_PRIVATE)
            .edit().putString(MARKER_KEY, json.encodeToString(marks)).apply()
    }

    internal fun isPosted(context: Context, alarm: PlannedAlarm): Boolean =
        marks(context).any { it.p == alarm.path && it.t == alarm.title && it.a == alarm.notifyAtMillis }

    /** Record delivery and prune week-old marks so the store stays tiny. */
    internal fun markPosted(context: Context, path: String, title: String, at: Long) {
        val now = System.currentTimeMillis()
        val kept = marks(context).filter { it.a >= now - 7L * 24 * 3600 * 1000 && !(it.p == path && it.t == title && it.a == at) }
        writeMarks(context, kept + Mark(path, title, at))
    }

    // --- Note collection --------------------------------------------------

    /** (relative path, text) for every note on disk. Local-only: reminders
     *  read the synced notes dir, with or without a sync engine (e2e
     *  opt-out). Mirrors AgendaNotifier.notifyDue's listing. */
    internal suspend fun collectNotes(app: NotesApp): List<Pair<String, String>> {
        val sync = app.sync
        val entries = if (sync != null) {
            runCatching { sync.listNotes() }.getOrNull()
        } else {
            runCatching { com.connor.notes.sync.listOrgFiles(app.notesDir) }.getOrNull()
        } ?: return emptyList()
        return entries.mapNotNull { e ->
            runCatching { e.path to e.file.readText() }.getOrNull()
        }
    }
}
