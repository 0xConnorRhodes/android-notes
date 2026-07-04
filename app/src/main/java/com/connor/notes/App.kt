package com.connor.notes

import android.app.Application
import com.connor.notes.data.NotesDatabase
import com.connor.notes.data.NotesRepository
import com.connor.notes.net.NotesApi
import com.connor.notes.sync.SyncScheduler

class App : Application() {
    lateinit var repository: NotesRepository
        private set
    lateinit var api: NotesApi
        private set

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
