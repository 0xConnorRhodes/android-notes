package com.connor.notes.sync

import com.connor.notes.BuildConfig

/** Credentials injected from the Android BuildConfig fields (see
 *  app/build.gradle.kts). Same `notes` database as the Flutter the original app, the
 *  Kotlin `notes` app, and the the desktop sync daemon daemon. */
data class CouchSyncConfig(
    val url: String,
    val db: String,
    val user: String,
    val password: String,
    val device: String,
) {
    companion object {
        val default = CouchSyncConfig(
            url = BuildConfig.COUCH_URL,
            db = BuildConfig.COUCH_DB,
            user = BuildConfig.COUCH_USER,
            password = BuildConfig.COUCH_PASSWORD,
            device = BuildConfig.COUCH_DEVICE,
        )
    }
}
