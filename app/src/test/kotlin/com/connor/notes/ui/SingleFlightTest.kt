package com.connor.notes.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** N requests during a running scan must cost one running scan plus at
 *  most one more. This is what stops the Agenda tab's three reload effects
 *  (become-active, sync snapshot, resume) from each starting a full-vault
 *  scan on top of the launch-time one.
 *
 *  Each test runs on runBlocking's single-threaded event loop, which
 *  DISPATCHES `launch` (unlike the ViewModel's Main.immediate, which runs
 *  a request eagerly to its first suspension). So a run is only under way
 *  once the test body has suspended, and every test observes runs through
 *  explicit start/finish signals; never poll a counter and yield (yield
 *  does not drain this loop). */
class SingleFlightTest {

    @Test
    fun requestsDuringARunCollapseIntoExactlyOneMoreRun() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var runs = 0
        val flight = SingleFlight(this)

        flight.request { started.complete(Unit); runs++; gate.await() }
        started.await()                    // the run is in progress
        assertEquals(1, runs)
        assertTrue(flight.isRunning)

        repeat(5) { flight.request { runs++ } }
        assertEquals("still the first run", 1, runs)

        gate.complete(Unit)
        flight.join()
        assertEquals("one running scan + one queued rerun", 2, runs)
        assertFalse(flight.isRunning)
    }

    @Test
    fun requestsFromOtherThreadsCoalesceToo() = runBlocking {
        // The Agenda reloads from Main and from the IO scope that wrote an
        // edit; request() takes its own monitor, so those calls are safe.
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var runs = 0
        val flight = SingleFlight(this)
        flight.request { started.complete(Unit); runs++; gate.await() }
        started.await()
        val threads = (1..8).map { Thread { flight.request { runs++ } } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(1, runs)
        gate.complete(Unit)
        flight.join()
        assertEquals(2, runs)
        assertFalse(flight.isRunning)
    }

    @Test
    fun aRequestAfterCompletionStartsAFreshRun() = runBlocking {
        var runs = 0
        val flight = SingleFlight(this)
        flight.request { runs++ }
        flight.join()
        assertEquals(1, runs)
        flight.request { runs++ }
        flight.join()
        assertEquals(2, runs)
    }

    @Test
    fun aRequestArrivingDuringTheRerunQueuesJustOneMore() = runBlocking {
        val started = Array(3) { CompletableDeferred<Unit>() }
        val gates = Array(3) { CompletableDeferred<Unit>() }
        var runs = 0
        val flight = SingleFlight(this)
        flight.request {
            val i = runs++
            started[i].complete(Unit)
            gates[i].await()
        }

        started[0].await()                 // run 1 in progress
        flight.request { }                 // queues one rerun
        gates[0].complete(Unit)
        started[1].await()                 // the rerun is now in progress
        repeat(4) { flight.request { } }   // all four arrive mid-rerun
        gates[1].complete(Unit)
        started[2].await()                 // exactly one more run
        assertTrue(flight.isRunning)
        gates[2].complete(Unit)
        flight.join()
        assertEquals(3, runs)
    }
}
