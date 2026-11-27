package com.connor.notes.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.connor.notes.R
import com.connor.notes.org.agendaEntries
import com.connor.notes.org.OrgParser
import com.connor.notes.org.applyDefaultVisibility
import com.connor.notes.sync.listOrgFiles
import java.util.Calendar

/** Agenda notification cards: one posting implementation, three drivers.
 *
 *  - PRIMARY: AlarmManager exact alarms ([AgendaAlarms] + AgendaAlarmReceiver)
 *    post via [postDue] at the scheduled time.
 *  - BACKUP: the hourly AgendaWorker sweep catch-up-posts apparently-missed
 *    reminders via the same posting code (never early, never duplicated —
 *    posted markers in AgendaAlarms).
 *  - DEBUG/e2e only: [notifyDue] posts entries due within an hour, driven by
 *    the e2e-gated AgendaTestReceiver broadcast (notification-tap scenario).
 *    Not a production delivery path any more.
 *
 *  Cards keep the identity the tap-deep-link work established: agenda
 *  channel, stable per-(note,title) notification id, unique group per card,
 *  orgnotes://note/<path> content intent.
 *
 *  Requires POST_NOTIFICATIONS (API 33+) at runtime; posting no-ops silently
 *  if permission isn't granted. */
object AgendaNotifier {
    const val CHANNEL_ID = "notes-android-agenda"
    private const val MAX = 8

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = context.getSystemService(NotificationManager::class.java)
            if (mgr?.getNotificationChannel(CHANNEL_ID) == null) {
                mgr?.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Agenda", NotificationManager.IMPORTANCE_DEFAULT).apply {
                        description = "Reminders for scheduled/deadline org items"
                    }
                )
            }
        }
    }

    private fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** Post a notification for each agenda entry due within [withinMs] of now,
     *  capped at [MAX]. DEBUG/e2e ONLY (AgendaTestReceiver → notification-tap
     *  scenario): production delivery is the exact-alarm path + hourly sweep,
     *  both of which post via [postDue] so they can never deliver early. */
    suspend fun notifyDue(context: Context, source: com.connor.notes.NotesApp, withinMs: Long = 60 * 60 * 1000L) {
        ensureChannel(context)
        if (!hasPermission(context)) return
        val now = Calendar.getInstance()
        val horizon = now.timeInMillis + withinMs
        // Agenda reminders are local-only: they read notes on disk. With the
        // engine attached use its listing; without one (e2e sync opt-out, or
        // the engine not attached yet) list the same notes dir directly so
        // reminders still fire (BackgroundScheduler enqueues this worker even
        // when the sync worker is opted out).
        val sync = source.sync
        val notes = if (sync != null) {
            runCatching { sync.listNotes() }.getOrNull() ?: return
        } else {
            runCatching { listOrgFiles(source.notesDir) }.getOrNull() ?: return
        }
        var count = 0
        for (note in notes) {
            if (count >= MAX) break
            val text = runCatching { note.file.readText() }.getOrNull() ?: continue
            val doc = runCatching { OrgParser.parse(text).also { applyDefaultVisibility(it) } }.getOrNull() ?: continue
            for (e in doc.agendaEntries(note.path, now)) {
                if (count >= MAX) break
                if (e.when_.timeInMillis in now.timeInMillis..horizon) {
                    post(context, e, note.path)
                    count++
                }
            }
        }
    }

    private fun post(context: Context, entry: com.connor.notes.org.AgendaEntry, path: String) {
        postDue(context, path, entry.title, entry.type == com.connor.notes.org.AgendaEntry.Type.deadline)
    }

    /** Post ONE reminder card for a scheduled/deadline entry. The alarm fire
     *  receiver and the hourly sweep both land here: same channel, stable
     *  per-(note,entry) id, unique group, tap deep link. Creates the channel
     *  first — the alarm path cold-starts the process straight into this call
     *  (no UI ever ran), and a notify on a nonexistent channel is silently
     *  dropped by the system. */
    fun postDue(context: Context, path: String, title: String, deadline: Boolean) {
        ensureChannel(context)
        val type = if (deadline) "Due" else "Scheduled"
        postTitled(context, "$type: $title", path.substringAfterLast('/'), noteId(path, title), path)
    }

    /** Stable per-(note, entry) notification id. Distinct notes must never
     *  collide: each outstanding notification carries its own note's
     *  PendingIntent, and a same-titled entry in a different note would
     *  otherwise silently replace it (title-hash-only ids did). Two
     *  same-titled entries in one note still open the same note, so letting
     *  them share an id and replace each other is correct. */
    internal fun noteId(path: String, title: String): Int =
        (31 * path.hashCode() + title.hashCode()) and 0x7fffffff

    /** A user-initiated test notification, posted to the agenda channel. */
    fun postTest(context: Context, title: String, body: String) {
        ensureChannel(context)
        if (!hasPermission(context)) return
        postTitled(context, title, body, 99990, null)
    }

    private fun postTitled(context: Context, title: String, body: String, id: Int, path: String?) {
        // Tap → open the note. Request code = notification id so PendingIntents
        // for different notes can never collide (the data URIs already differ,
        // but the distinct code makes identity per-note explicit).
        val contentIntent = path?.let {
            PendingIntent.getActivity(
                context,
                id,
                NoteDeepLink.openIntent(context, it),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_asterisk)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(title + "\n" + body + (path?.let { " ($it)" } ?: "")))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            // Own group per card. Ungrouped cards are auto-bundled (Android
            // 12+) into one collapsed "Notes" bundle whose tap launches the
            // app's MAIN intent instead of the tapped reminder's content
            // intent — and a bundle tap dismisses every card in it. A unique
            // group per notification keeps each reminder a standalone,
            // individually-tappable card.
            .setGroup("agenda-$id")
            .also { n -> contentIntent?.let(n::setContentIntent) }
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(id, notif)
        }
    }
}
