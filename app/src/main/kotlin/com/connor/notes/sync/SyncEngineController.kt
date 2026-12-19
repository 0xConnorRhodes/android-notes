package com.connor.notes.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Owns the sync engine's lifetime against the live sync settings.
 *
 * The engine used to be created once per process from the settings as
 * they stood at launch, so a settings import (or a manual edit) in a
 * running process changed nothing until force-stop and relaunch. This
 * controller instead observes the settings: whenever the effective
 * config changes, the old engine is stopped and a new one is created
 * and started in-process. A null config (sync unconfigured) stops the
 * engine and publishes null.
 *
 * Rapid successive writes (a settings import commits field groups one
 * after another) are coalesced with a short debounce, and an unchanged
 * config never restarts the engine.
 */
class SyncEngineController<E>(
    private val settings: Flow<CouchSyncConfig?>,
    private val create: suspend (CouchSyncConfig) -> E,
    private val start: (E) -> Unit,
    private val stop: (E) -> Unit,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    private val _engine = MutableStateFlow<E?>(null)

    /** The current engine, or null while unconfigured or restarting. */
    val engine: StateFlow<E?> = _engine.asStateFlow()

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    fun launchIn(scope: CoroutineScope) {
        scope.launch {
            settings
                .distinctUntilChanged()
                .debounce(debounceMs)
                .collectLatest { config ->
                    val old = _engine.value
                    if (old != null) {
                        _engine.value = null
                        runCatching { stop(old) }
                    }
                    if (config == null) return@collectLatest
                    val engine = create(config)
                    _engine.value = engine
                    start(engine)
                }
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 300L
    }
}
