package com.connor.notes.sync

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * E2E-only sync gate, so the cold-start-cache scenario can hold a real sync
 * in flight for as long as it needs (scripts/android-e2e/notes/
 * cold-start-cache.sh). The production build never engages it: the gate is
 * open by default and only [engage] closes it.
 *
 * Engaged at process start when the `e2e_sync_hold` marker exists (read in
 * `NotesApp.onCreate`, only under `BuildConfig.E2E`, same rule as the
 * [SyncOptOut] marker) and re-armed on demand by the debug-set
 * `SyncTestReceiver`. While closed, the engine fetches nothing at start and
 * applies no fetched batch: it waits in [CouchSync.start] and in
 * [CouchSync.applyChanges] (the latter so a hold taken while a longpoll is
 * already in the air still keeps that batch off disk). Pushes are not held;
 * an edit made on a cached note goes out and meets the server as usual.
 */
object SyncHold {
    const val MARKER_NAME = "e2e_sync_hold"
    private const val TAG = "CouchSync"

    /** True while pulls may run. */
    private val open = MutableStateFlow(true)

    val isOpen: Boolean get() = open.value

    fun markerPresent(filesDir: java.io.File): Boolean = java.io.File(filesDir, MARKER_NAME).exists()

    fun engage() {
        if (!open.value) return
        open.value = false
        Log.i(TAG, "e2e sync hold engaged")
    }

    fun release() {
        if (open.value) return
        open.value = true
        Log.i(TAG, "e2e sync hold released")
    }

    /** Suspends until the gate is open. Returns at once when it already is. */
    suspend fun awaitOpen() {
        if (!open.value) open.first { it }
    }
}
