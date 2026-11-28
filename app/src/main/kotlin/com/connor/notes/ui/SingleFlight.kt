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
 * Confined to [scope]'s dispatcher (a ViewModel's Main), so [job] and
 * [rerun] need no synchronisation. Requests from another thread are a
 * programming error.
 */
class SingleFlight(private val scope: CoroutineScope) {
    private var job: Job? = null
    private var rerun = false

    /** Run [block] now, or once more after the run in progress. */
    fun request(block: suspend () -> Unit) {
        if (job?.isActive == true) {
            rerun = true
            return
        }
        job = scope.launch {
            do {
                rerun = false
                block()
            } while (rerun)
        }
    }

    /** True while a run is in progress (including a queued rerun). */
    val isRunning: Boolean get() = job?.isActive == true

    /** Suspend until no run is in progress and no rerun is queued. */
    suspend fun join() {
        job?.join()
    }
}
