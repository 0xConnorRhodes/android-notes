package com.connor.notes

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.connor.notes.capture.CaptureHandler
import com.connor.notes.data.PreferencesData
import com.connor.notes.notifications.NoteDeepLink
import com.connor.notes.telemetry.Telemetry
import com.connor.notes.ui.NavRequest
import com.connor.notes.ui.NotesNavHost
import com.connor.notes.ui.QuickActions
import com.connor.notes.ui.theme.NotesTheme
import com.connor.notes.ui.theme.rememberIsGrayscale
import com.connor.notes.ui.theme.shouldUseDark

class MainActivity : ComponentActivity() {

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* result ignored */ }

    /** Pending navigation derived from the launch/new intent; consumed by the NavHost. */
    private var pendingNav = mutableStateOf<NavRequest>(NavRequest.None)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = NotesApp.get(this)
        // Resolve any ACTION_VIEW / quick-action carried by the launch intent.
        applyIntent(intent, via = "onCreate", savedState = savedInstanceState != null)
        setContent {
            val prefs by app.preferences.flow.collectAsState(initial = PreferencesData())
            // Wakelock: keep the screen on while a document is open, driven by the pref.
            LaunchedEffect(prefs.wakelock) {
                if (prefs.wakelock) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            // Request notification permission once (Android 13+) so agenda reminders can fire.
            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            // Publish launcher quick actions once at launch; the synced-notes
            // home re-publishes as the sync engine loads/updates notes.
            LaunchedEffect(Unit) { QuickActions.publish(this@MainActivity) }
            // High-contrast Modus themes while the phone's grayscale accessibility
            // mode is on — flips live as the toggle flips (ContentObserver).
            val grayscale by rememberIsGrayscale()
            NotesTheme(darkTheme = shouldUseDark(prefs.themeMode), highContrast = grayscale) {
                NotesNavHost(app = app, pendingNav = pendingNav.value, onNavConsumed = { pendingNav.value = NavRequest.None })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // org-protocol capture never reaches here (it's a separate activity),
        // but handle it defensively in case the scheme resolves to MAIN.
        val uri = intent.data
        if (uri != null && CaptureHandler.isCaptureUri(uri)) {
            CaptureHandler.runWithToast(this, NotesApp.get(this), uri)
            return
        }
        applyIntent(intent, via = "onNewIntent")
    }

    /** Map [intent] to [pendingNav] and emit `quick_action` telemetry so a
     *  missed Daily Note tap is visible: no event means the system never
     *  delivered the intent (the old filterEquals resume path). */
    private fun applyIntent(intent: Intent?, via: String, savedState: Boolean = false) {
        val req = intent?.let(::parseIntent)
        if (intent != null) {
            val action = QuickActions.parseAction(
                intent.getStringExtra(QuickActions.EXTRA_QUICK_ACTION),
                intent.dataString,
            )
            if (action != null) {
                Telemetry.event(
                    "quick_action",
                    mapOf(
                        "action" to action,
                        "via" to via,
                        "data" to (intent.dataString ?: ""),
                        "flags" to intent.flags,
                        "saved_state" to savedState,
                        "delivered" to (req != null),
                    ),
                )
            }
        }
        when {
            req != null -> pendingNav.value = req
            via == "onCreate" -> pendingNav.value = NavRequest.None
        }
    }

    /** Map an incoming intent to a [NavRequest]. */
    private fun parseIntent(intent: Intent): NavRequest? {
        QuickActions.navRequestFor(
            QuickActions.parseAction(
                intent.getStringExtra(QuickActions.EXTRA_QUICK_ACTION),
                intent.dataString,
            ),
        )?.let { return it }
        val uri = intent.data ?: return null
        // Agenda notification tap: orgnotes://note/<path> → open that synced
        // note (both cold start via onCreate and warm via onNewIntent land
        // here; the NavHost pops to home first so the note replaces whatever
        // was on screen, and Back returns to the list).
        NoteDeepLink.pathFrom(uri)?.let { return NavRequest.OpenDocument("couch", it) }
        if (intent.action == Intent.ACTION_VIEW || intent.action == Intent.ACTION_SEND) {
            val scheme = uri.scheme?.lowercase()
            return when {
                CaptureHandler.isCaptureUri(uri) -> { CaptureHandler.runWithToast(this, NotesApp.get(this), uri); null }
                // A settings bundle (JSON) opened from the synced folder:
                // routes to the import section, never into the editor.
                intent.type == "application/json" -> NavRequest.ImportSettings(uri.toString())
                scheme == "http" || scheme == "https" -> NavRequest.OpenDocument("web", uri.toString())
                scheme == "content" || scheme == "file" -> NavRequest.OpenDocument("native", uri.toString())
                else -> null
            }
        }
        return null
    }
}
