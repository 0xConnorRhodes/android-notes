package com.connor.notes.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Regression: sync settings changed in a running process (settings
 * import or manual edit) must restart the sync engine in-process.
 * Before SyncEngineController the engine read settings once at launch,
 * so an import synced nothing until force-stop and relaunch.
 */
class SyncEngineControllerTest {

    private class FakeEngine(val config: CouchSyncConfig) {
        var started = false
        var stopped = false
    }

    private fun config(user: String) = CouchSyncConfig(
        url = "https://example.invalid",
        db = "notes",
        user = user,
        password = "pw",
        device = "test",
    )

    private suspend fun awaitEngine(
        controller: SyncEngineController<FakeEngine>,
        user: String?,
    ): FakeEngine? = withTimeout(5_000) {
        while (true) {
            val e = controller.engine.value
            if (e?.config?.user == user && (e == null || e.started)) return@withTimeout e
            delay(10)
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    @Test
    fun settingsChangeRestartsEngineInProcess() = runBlocking {
        val settings = MutableStateFlow<CouchSyncConfig?>(null)
        val created = mutableListOf<FakeEngine>()
        val controller = SyncEngineController(
            settings = settings,
            create = { c -> FakeEngine(c).also { created += it } },
            start = { it.started = true },
            stop = { it.stopped = true },
            debounceMs = 10,
        )
        val job = Job()
        controller.launchIn(CoroutineScope(job + Dispatchers.Default))
        try {
            // Unconfigured at launch: no engine (the import scenario).
            delay(100)
            assertNull(controller.engine.value)
            assertEquals(0, created.size)

            // Settings import lands complete settings in-process.
            settings.value = config("alice")
            val first = awaitEngine(controller, "alice")!!
            assertEquals(1, created.size)

            // Manual edit changes the config: old engine stops, new starts.
            settings.value = config("bob")
            val second = awaitEngine(controller, "bob")!!
            assertEquals(2, created.size)
            assertEquals(true, first.stopped)
            assertEquals(true, second.started)

            // Unchanged config does not restart.
            settings.value = config("bob")
            delay(150)
            assertEquals(2, created.size)
            assertSame(second, controller.engine.value)

            // Clearing settings stops sync.
            settings.value = null
            awaitEngine(controller, null)
            assertNull(controller.engine.value)
            assertEquals(true, second.stopped)
        } finally {
            job.cancel()
        }
    }
}
