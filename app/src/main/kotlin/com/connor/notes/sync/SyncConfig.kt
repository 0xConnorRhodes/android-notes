package com.connor.notes.sync

/** The sync engine's server settings, all user-entered in Settings and
 *  persisted on device (the password Keystore-encrypted). Nothing is
 *  baked into the build: the engine is only created once a complete
 *  config exists (see [com.connor.notes.data.Preferences.syncConfigured]). */
data class CouchSyncConfig(
    val url: String,
    val db: String,
    val user: String,
    val password: String,
    val device: String,
)
