package com.connor.notes.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.connor.notes.org.agendaEntries
import com.connor.notes.org.OrgParser
import com.connor.notes.org.applyDefaultVisibility
import java.util.Calendar

/** Posts local notifications for agenda items due soon. Driven by the hourly
 *  [AgendaWorker]. Requires POST_NOTIFICATIONS (API 33+) at runtime; the
 *  worker no-ops silently if permission isn't granted. */
object AgendaNotifier {
    const val CHANNEL_ID = "the Kotlin port-agenda"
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
     *  capped at [MAX]. Idempotent within a run via stable IDs. */
    fun notifyDue(context: Context, source: com.connor.notes.NotesApp, withinMs: Long = 60 * 60 * 1000L) {
        ensureChannel(context)
        if (!hasPermission(context)) return
        val sync = source.sync ?: return
        val now = Calendar.getInstance()
        val horizon = now.timeInMillis + withinMs
        val notes = runCatching { kotlinx.coroutines.runBlocking { sync.listNotes() } }.getOrNull() ?: return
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
        val type = if (entry.type == com.connor.notes.org.AgendaEntry.Type.deadline) "Due" else "Scheduled"
        postTitled(context, "$type: ${entry.title}", entry.sourceName, entry.title.hashCode() and 0x7fffffff, path)
    }

    /** A user-initiated test notification, posted to the agenda channel. */
    fun postTest(context: Context, title: String, body: String) {
        ensureChannel(context)
        if (!hasPermission(context)) return
        postTitled(context, title, body, 99990, null)
    }

    private fun postTitled(context: Context, title: String, body: String, id: Int, path: String?) {
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(title + "\n" + body + (path?.let { " ($it)" } ?: "")))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(id, notif)
        }
    }
}
