package com.connor.notes

import android.app.Application
import android.content.Context
import com.connor.notes.data.NotesDatabase
import com.connor.notes.data.NotesRepository
import com.connor.notes.net.NotesApi
import com.connor.notes.sync.SyncScheduler

class App : Application() {
    lateinit var repository: NotesRepository
        private set
    lateinit var api: NotesApi
        private set

    /** Persisted across worker invocations. Stored in SharedPreferences so
     *  the worker can pass `since=<lastSyncIso>` to GET /notes and only
     *  receive notes updated since the last successful round (delta sync).
     *  Zero / null on first run → server returns everything. */
    val syncPrefs by lazy { getSharedPreferences("the desktop sync daemon", Context.MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        repository = NotesRepository(NotesDatabase.get(this).notes())
        api = NotesApi()
        SyncScheduler.init(this)
        SyncScheduler.nudge(this)
    }

    companion object {
        private lateinit var instance: App
        fun get(): App = instance
    }
}
