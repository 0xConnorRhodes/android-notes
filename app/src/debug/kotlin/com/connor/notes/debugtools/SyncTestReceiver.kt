package com.connor.notes.debugtools

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.connor.notes.sync.SyncHold

/**
 * Debug-build-only e2e hook (android:enabled gated on -Papp.e2e): opens and
 * closes the sync gate for scripts/android-e2e/notes/cold-start-cache.sh, so
 * a real CouchDB sync can be held in flight while the cached tree is
 * navigated and released on demand.
 *
 * ```
 * adb shell am broadcast -n com.connor.notes/.debugtools.SyncTestReceiver \
 *   -a com.connor.notes.debugtools.SYNC_HOLD      # hold pulls
 * adb shell am broadcast -n com.connor.notes/.debugtools.SyncTestReceiver \
 *   -a com.connor.notes.debugtools.SYNC_RELEASE   # let them land
 * ```
 *
 * exported=true because API 35 denies shell broadcasts to unexported
 * receivers. Shipped builds have the component disabled.
 */
class SyncTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_HOLD -> SyncHold.engage()
            ACTION_RELEASE -> SyncHold.release()
        }
    }

    companion object {
        const val ACTION_HOLD = "com.connor.notes.debugtools.SYNC_HOLD"
        const val ACTION_RELEASE = "com.connor.notes.debugtools.SYNC_RELEASE"
    }
}
