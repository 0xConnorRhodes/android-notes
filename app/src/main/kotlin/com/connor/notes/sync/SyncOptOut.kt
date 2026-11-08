package com.connor.notes.sync

import java.io.File

/**
 * Hard sync opt-out used by the android-e2e harness.
 *
 * When the marker file exists in app-private storage, the app never creates
 * the [CouchSync] engine and never schedules the periodic sync worker, so a
 * note seeded into the app's files/ directory by a test scenario can never
 * reach the production CouchDB `notes` database — no matter what the device's
 * connectivity looks like.
 *
 * History: the e2e scenarios used to rely only on `adb shell cmd connectivity
 * airplane-mode enable` while seeding test notes. On 2026-11-07 that failed
 * open (airplane mode lifted while a sync was still queued) and the seeded
 * `dn/<today>.org` overwrote the real daily note in production CouchDB, which
 * then replicated to every device. Airplane mode is a device-global,
 * fail-open guard; the marker is per-app and fail-closed: the sync code paths
 * themselves never start while it exists.
 *
 * The marker is written by `e2e_disable_app_sync` in scripts/android-e2e/lib.sh
 * via `adb shell run-as` — only adb/root can create it, so a real phone can
 * never end up opted out by accident. Note: this app has no e2e sync opt-out
 * build variant; the SAME production APK runs the e2e suite, which is why the
 * opt-out is a runtime file rather than a BuildConfig flag.
 */
object SyncOptOut {
    const val MARKER_NAME = "e2e_no_sync"

    /** True when the e2e opt-out marker exists in the app's files dir. */
    fun optedOut(filesDir: File): Boolean = File(filesDir, MARKER_NAME).exists()
}
