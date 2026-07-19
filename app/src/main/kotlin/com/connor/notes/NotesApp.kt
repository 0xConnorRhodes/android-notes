package com.connor.notes

import android.app.Application
import android.content.Context
import android.util.Log
import com.connor.notes.data.Preferences
import com.connor.notes.sync.CouchSync
import com.connor.notes.sync.CouchSyncConfig
import com.connor.notes.ui.QuickActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * The app container — the Kotlin/Compose equivalent of the original's widget tree
 * root (`buildApp`): holds the [Preferences] store and the [CouchSync]
 * engine (mounted only in real builds). Lives for the lifetime of the
 * process; accessed via [get].
 */
class NotesApp : Application() {

    lateinit var preferences: Preferences
        private set

    /** The CouchDB sync engine. Created eagerly; starts its longpoll loop on
     *  first foreground. Null only in unit tests. */
    var sync: CouchSync? = null
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Scope for fire-and-forget capture writes (org-protocol / share). */
    val captureScope: CoroutineScope get() = scope

    override fun onCreate() {
        super.onCreate()
        instance = this
        preferences = Preferences(this)
        scope.launch {
            try {
                val notesDir = File(filesDir, "notes")
                val s = CouchSync.create(notesDir, CouchSyncConfig.default)
                sync = s
                s.start()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create CouchSync", e)
            }
        }
        // Schedule periodic background sync + agenda reminders (idempotent).
        runCatching { com.connor.notes.sync.BackgroundScheduler.init(this) }
        // Publish launcher quick actions (New note / top recent).
        runCatching { QuickActions.publish(this) }
    }

    /** Re-nudge the sync loop (idempotent) on app foreground. */
    fun startSync() {
        sync?.start()
    }

    companion object {
        private const val TAG = "NotesApp"
        private lateinit var instance: NotesApp
        fun get(context: Context): NotesApp =
            context.applicationContext as NotesApp
    }
}
