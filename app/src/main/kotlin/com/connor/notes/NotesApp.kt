package com.connor.notes

import android.app.Application
import android.content.Context
import android.util.Log
import coil.Coil
import coil.ImageLoader
import com.connor.notes.data.Preferences
import com.connor.notes.net.Tls
import com.connor.notes.sync.CouchSync
import com.connor.notes.sync.CouchSyncConfig
import com.connor.notes.sync.SyncEngineController
import com.connor.notes.sync.SyncOptOut
import com.connor.notes.telemetry.Telemetry
import com.connor.notes.ui.QuickActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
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

    /** The on-disk synced-notes directory. Created synchronously in [onCreate]
     *  so the home screen can list notes from disk *immediately* on launch —
     *  before the (async) sync engine is ready. The sync engine materializes
     *  .org files here; they persist across restarts, so the list survives even
     *  when the device is offline or the engine is mid-bootstrap. */
    lateinit var notesDir: File
        private set

    /** The home list's note tree: the last settled snapshot first, then the
     *  directory. Loading starts here, before any Activity composes, so the
     *  cached tree is normally in memory by the first frame (see NotesTree). */
    lateinit var notesTree: com.connor.notes.sync.NotesTree
        private set

    /** The CouchDB sync engine, owned by [SyncEngineController]: created
     *  once the user-entered sync settings are complete and recreated
     *  in-process whenever they change. Null in unit tests, when the e2e
     *  sync opt-out marker is present (see [SyncOptOut]), and while sync
     *  is unconfigured. */
    var sync: CouchSync? = null
        private set

    /** Flips true once [sync] is attached, so Compose screens that read
     *  [sync] (a plain var) still recompose when it becomes available —
     *  otherwise the home screen would never notice the engine finished
     *  bootstrapping and would stay stuck on a placeholder. */
    private val _syncReady = MutableStateFlow(false)
    val syncReady: StateFlow<Boolean> = _syncReady.asStateFlow()

    /** The current engine as a flow, so long-lived consumers (open
     *  documents) follow in-process engine swaps when sync settings
     *  change instead of holding the stopped old engine. */
    private val _syncEngine = MutableStateFlow<CouchSync?>(null)
    val syncEngine: StateFlow<CouchSync?> = _syncEngine.asStateFlow()

    /** The single running org clock, scanned from the org files themselves
     *  (an open CLOCK line in a LOGBOOK). No separate clock state is kept. */
    private val _clockActive = MutableStateFlow<com.connor.notes.org.OrgClock.Active?>(null)
    val clockActive: StateFlow<com.connor.notes.org.OrgClock.Active?> = _clockActive.asStateFlow()

    /** Set by the bottom clock strip: the clocked heading the next document
     *  open should scroll to and highlight. Consumed by DocumentScreen. */
    @Volatile var pendingClockFocus: com.connor.notes.org.OrgClock.Active? = null

    fun refreshClock() {
        scope.launch {
            runCatching {
                val notes = com.connor.notes.sync.listOrgFiles(notesDir)
                var found: com.connor.notes.org.OrgClock.Active? = null
                for (n in notes) {
                    val text = runCatching { n.file.readText() }.getOrNull() ?: continue
                    if (!text.contains("CLOCK:")) continue
                    found = com.connor.notes.org.OrgClock.findActive(text, n.path)
                    if (found != null) break
                }
                _clockActive.value = found
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** App-lifetime IO scope for fire-and-forget work that must outlive an
     *  individual screen's ViewModel — org-protocol/share capture writes and
     *  debounced note saves (so a save is never dropped when the editor's
     *  ViewModel is cleared mid-debounce and viewModelScope is cancelled). */
    val appScope: CoroutineScope get() = scope

    override fun onCreate() {
        super.onCreate()
        instance = this
        // TLS first, before anything can touch the network (the sync
        // engine, background workers, image loads): below Android 10
        // this installs the Conscrypt provider and the bundled root
        // store; on Android 10 and newer it is a deliberate no-op and
        // the platform stack stays exactly as it is. Failure-safe; the
        // reason lands in the local diagnostics record below, once
        // Telemetry is up.
        Tls.init(this)
        preferences = Preferences(this)
        // Local notes dir is cheap to create and must exist before the home
        // screen tries to list it — do it on the main thread, up front.
        notesDir = File(filesDir, "notes").apply { mkdirs() }
        notesTree = com.connor.notes.sync.NotesTree(
            dir = notesDir,
            snapshotFile = File(filesDir, "notes-tree.snapshot"),
            scope = scope,
            lastOpened = preferences.flow.map { it.lastOpened },
        )
        notesTree.loadAsync()

        // Telemetry + crash capture first, so even an early crash is
        // recorded (the record is a local file, written only when the
        // user's telemetry toggle is on; default off).
        Telemetry.init(this)
        Tls.setupProblem?.let { Telemetry.event(it) }
        Telemetry.event("app_open")
        installCrashHandler()

        // Remote note images load through Coil's own client; give it the
        // same bundled trust (Tls.newClient() is the platform default on
        // Android 10+, so nothing changes there).
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .okHttpClient(Tls.newClient())
                .build()
        )

        if (SyncOptOut.optedOut(filesDir)) {
            // E2E opt-out (see SyncOptOut): never create the sync engine, so
            // seeded test notes cannot reach a real sync database. Everything
            // else (notes dir, quick actions) stays live for the UI tests.
            // sync stays null; Safe-call readers (FileDataSource, SyncWorker)
            // no-op on it.
            Log.i(TAG, "sync disabled by e2e opt-out marker")
        } else {
            // Telemetry tracks the user's toggle (default off; local file
            // only). Loaded here, kept current on changes; while it is on,
            // abnormal process deaths found in the system's exit history
            // are recorded too.
            scope.launch {
                Telemetry.enabled = preferences.load().telemetryEnabled
                preferences.flow.collect {
                    Telemetry.enabled = it.telemetryEnabled
                    if (it.telemetryEnabled) {
                        runCatching { com.connor.notes.telemetry.ProcessExitReporter.reportNew(this@NotesApp) }
                    }
                }
            }
            // E2E hold marker (e2e builds only): the engine starts but pulls
            // nothing until the scenario releases it. See SyncHold.
            if (BuildConfig.E2E && com.connor.notes.sync.SyncHold.markerPresent(filesDir)) {
                com.connor.notes.sync.SyncHold.engage()
            }
            // Sync stays off until the user-entered settings are
            // complete. The controller observes the settings for the
            // life of the process: a settings import or a manual edit
            // stops the old engine and starts a new one in-process, so
            // new settings take effect immediately instead of on next
            // launch.
            val controller = SyncEngineController(
                settings = preferences.flow.map { p ->
                    if (preferences.syncConfigured(p)) {
                        CouchSyncConfig(
                            url = p.syncUrl,
                            db = p.syncDb,
                            user = p.syncUser,
                            password = p.syncPassword,
                            device = p.syncDevice,
                        )
                    } else {
                        null
                    }
                },
                create = { config -> createSyncWithRetry(config) },
                start = { it.start() },
                stop = { it.stop() },
            )
            controller.launchIn(scope)
            scope.launch {
                controller.engine.collect { engine ->
                    sync = engine
                    _syncReady.value = engine != null
                    if (engine != null) {
                        // Remote pulls can add/edit/remove SCHEDULED/
                        // DEADLINE lines: refresh the alarm agenda when
                        // they land (the BackgroundScheduler's SyncWorker
                        // hook covers the case where this collector is
                        // not subscribed yet).
                        launch {
                            engine.remoteFileChanges.collect {
                                com.connor.notes.notifications.AgendaAlarms.refreshSoon()
                            }
                        }
                    }
                }
            }
        }
        refreshClock()
        // Schedule periodic background sync + agenda backup sweep (idempotent).
        // BackgroundScheduler itself skips the sync worker under the opt-out.
        runCatching { com.connor.notes.sync.BackgroundScheduler.init(this) }
        // Register the exact-alarm agenda for whatever is already on disk
        // (alarms don't survive reboot, process death keeps them but a
        // package update clears them, and notes edited on another client may
        // have arrived via the last sync). Chain scheduling re-runs this on
        // every fire and every save/pull event.
        runCatching { com.connor.notes.notifications.AgendaAlarms.refreshSoon(this) }
        // Publish launcher quick actions (New note / top recent).
        runCatching { QuickActions.publish(this) }
    }

    /** Create the sync engine, retrying until it lands. Engine creation is
     *  this process's sync bootstrap kick, and it is local work (state file,
     *  client, a directory count), so a failure is transient almost by
     *  definition: storage not yet mounted, a state-file hiccup. The old
     *  single attempt left a failed process with no sync at all — the home
     *  screen waiting on syncReady forever, every SyncWorker wake awaiting
     *  an engine that would never exist — until the process happened to be
     *  restarted. Retrying keeps the kick deterministic: the bootstrap
     *  runs as soon as the transient clears. */
    private suspend fun createSyncWithRetry(config: CouchSyncConfig): CouchSync {
        var failures = 0
        while (true) {
            try {
                return CouchSync.create(notesDir, config)
            } catch (e: Exception) {
                failures++
                Log.e(TAG, "Failed to create CouchSync (attempt $failures); retrying", e)
                if (failures == 1) {
                    Telemetry.event("sync_start_error", mapOf("error" to (e.message ?: e.toString())))
                }
                delay(SYNC_CREATE_RETRY_MS)
            }
        }
    }

    /** Capture every uncaught exception into the local telemetry record
     *  (written only when the telemetry toggle is on), then defer to the
     *  platform's default handler (which terminates the process). */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { Telemetry.reportCrash(thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** Re-nudge the sync loop (idempotent) on app foreground. */
    fun startSync() {
        sync?.start()
    }

    companion object {
        private const val TAG = "NotesApp"

        /** Delay between engine-creation attempts in [createSyncWithRetry]. */
        private const val SYNC_CREATE_RETRY_MS = 30_000L
        private lateinit var instance: NotesApp
        fun get(context: Context): NotesApp =
            context.applicationContext as NotesApp

        /** The running app container, or null before onCreate / in unit
         *  tests. Lets non-Android layers (FileDataSource, CouchSync) nudge
         *  process-scoped hooks like the agenda alarm refresh without a
         *  Context parameter threaded through every call. */
        fun getOrNull(): NotesApp? =
            if (::instance.isInitialized) instance else null
    }
}
