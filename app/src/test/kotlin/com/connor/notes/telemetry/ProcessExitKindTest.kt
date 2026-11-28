package com.connor.notes.telemetry

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which system-recorded process deaths become `crash` docs. The reason
 *  constants are compile-time ints, so this runs on the plain JVM. */
class ProcessExitKindTest {

    @Test
    fun deathsTheCrashHandlerCanNeverSeeAreReported() {
        // The 2026-11-27 Agenda deaths: the system killed the process
        // (ANR), so no uncaught exception ever reached the handler.
        assertEquals("anr", ProcessExitReporter.exitKind(ApplicationExitInfo.REASON_ANR))
        assertEquals("native_crash", ProcessExitReporter.exitKind(ApplicationExitInfo.REASON_CRASH_NATIVE))
        assertEquals("low_memory", ProcessExitReporter.exitKind(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertEquals("signalled", ProcessExitReporter.exitKind(ApplicationExitInfo.REASON_SIGNALED))
        assertEquals("excessive_resource", ProcessExitReporter.exitKind(ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE))
    }

    @Test
    fun javaCrashIsReportedTooAsACrossCheck() {
        // The handler normally covers this, but it is a free safety net
        // for the rare exception that bypasses it.
        assertEquals("java_crash", ProcessExitReporter.exitKind(ApplicationExitInfo.REASON_CRASH))
    }

    @Test
    fun normalExitsStaySilent() {
        // Otherwise every launch after "force stop", every update and every
        // cached-app freeze would post a crash doc.
        for (reason in intArrayOf(
            ApplicationExitInfo.REASON_OTHER,
            ApplicationExitInfo.REASON_EXIT_SELF,
            ApplicationExitInfo.REASON_USER_REQUESTED,
            ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_DEPENDENCY_DIED,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            ApplicationExitInfo.REASON_FREEZER,
            ApplicationExitInfo.REASON_UNKNOWN,
        )) {
            assertNull("reason $reason should be silent", ProcessExitReporter.exitKind(reason))
        }
    }
}
