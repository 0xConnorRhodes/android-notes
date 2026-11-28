package com.connor.notes.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Single-flight runner for coroutine work: one run at a time, and every
 * request that arrives mid-run collapses into exactly one more run
 * afterwards. For work that is expensive and idempotent — re-scanning the
 * vault for the Agenda list — so N triggers in quick succession cost one
 * running scan plus at most one more, never N concurrent scans.
 *
 * [request] may be called from any thread (the Agenda calls it from Main
 * and from the IO scope that writes an edit), and a request that lands as
 * a run is finishing is never lost: the run's exit is decided under the
 * same monitor as the request. It used to be an unsynchronised `rerun`
 * flag, and a reload landing in that window left the task list stale
 * until the next tab activation or sync event.
 */
class SingleFlight(private val scope: CoroutineScope) {
    @Volatile private var job: Job? = null
    private var rerun = false

    /** Run [block] now, or once more after the run in progress. */
    fun request(block: suspend () -> Unit) {
        synchronized(this) {
            if (job?.isActive == true) {
                rerun = true
                return
            }
            job = scope.launch {
                while (true) {
                    synchronized(this@SingleFlight) { rerun = false }
                    block()
                    val again = synchronized(this@SingleFlight) {
                        rerun.also { if (!it) job = null }
                    }
                    if (!again) return@launch
                }
            }
        }
    }

    /** True while a run is in progress (including a queued rerun). */
    val isRunning: Boolean get() = synchronized(this) { job?.isActive == true }

    /** Suspend until no run is in progress and no rerun is queued. */
    suspend fun join() {
        job?.join()
    }
}
