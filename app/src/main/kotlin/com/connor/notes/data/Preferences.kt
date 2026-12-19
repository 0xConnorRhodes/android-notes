package com.connor.notes.data

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val Context.notesDataStore by preferencesDataStore("notes_prefs")

private val lastOpenedSerializer = MapSerializer(String.serializer(), Long.serializer())

/** All persisted app preferences, mirroring the original's `PreferencesData`. */
data class PreferencesData(
    val initialized: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.System,
    val textScale: Double = 1.0,
    /** Line-height multiplier for the view mode (1.0 = default spacing). */
    val lineSpacing: Double = 1.0,
    val fontFamily: String = "monospace",
    val readerMode: Boolean = false,
    val fullWidth: Boolean = false,
    val wakelock: Boolean = false,
    val saveChangesPolicy: Policy = Policy.Ask,
    val localLinksPolicy: Policy = Policy.Ask,
    val remoteImagesPolicy: Policy = Policy.Ask,
    val decryptPolicy: Policy = Policy.Ask,
    val recentFiles: List<RememberedFile> = emptyList(),
    val recentFilesSortKey: RecentFilesSortKey = RecentFilesSortKey.lastOpened,
    val recentFilesSortOrder: SortOrder = SortOrder.descending,
    val customFilterQueries: List<String> = emptyList(),
    /** Default capture target note for org-protocol capture (relative path). */
    val captureTarget: String = "inbox.org",
    /** Local hour (0–23) at which date-only scheduled entries notify.
     *  A bare `<2026-11-25 Wed>` means "that day" — midnight would land in
     *  Doze/no-notify hours, so the alarm path fires at this hour instead. */
    val agendaDateOnlyHour: Int = 8,
    /** Relative note path -> epoch millis it was last opened from the home
     *  list. Drives the home list's default "most recently opened" sort. */
    val lastOpened: Map<String, Long> = emptyMap(),
    /** Editor toolbar customization (order, hidden buttons, whole-bar). */
    val toolbar: ToolbarConfig = ToolbarConfig(),

    // --- user-entered service settings (nothing baked into the build;
    // sync stays off and the upload/send features stay hidden until the
    // user fills these in). Secrets are Keystore-encrypted at rest. */
    val syncUrl: String = "",
    val syncDb: String = "",
    val syncUser: String = "",
    val syncPassword: String = "",
    val syncDevice: String = "",
    val attachUrl: String = "",
    val attachKey: String = "",
    val agentUrl: String = "",
    val agentToken: String = "",
    val telemetryEnabled: Boolean = false,
)

enum class ThemeMode { System, Light, Dark }
enum class Policy { Allow, Deny, Ask }

/** Mutable preferences facade backed by DataStore. Lives in the app container.
 *  [cipher] is injectable so tests can drive the secret setters without the
 *  Android Keystore (same shape as the movie player's SettingsStore). */
class Preferences(private val context: Context, cipher: SecretCipher = KeystoreCipher()) {

    private val store get() = context.notesDataStore

    val flow: Flow<PreferencesData> = store.data.map { it.toData() }

    suspend fun load(): PreferencesData = flow.first()

    private suspend fun update(transform: suspend (MutablePreferences) -> Unit) {
        store.edit(transform)
    }

    suspend fun markInitialized() = update { it[Keys.initialized] = true }

    suspend fun setThemeMode(value: ThemeMode) = update { it[Keys.themeMode] = value.name }
    suspend fun setTextScale(value: Double) = update { it[Keys.textScale] = value }
    suspend fun setLineSpacing(value: Double) = update { it[Keys.lineSpacing] = value }
    suspend fun setFontFamily(value: String) = update { it[Keys.fontFamily] = value }
    suspend fun setReaderMode(value: Boolean) = update { it[Keys.readerMode] = value }
    suspend fun setFullWidth(value: Boolean) = update { it[Keys.fullWidth] = value }
    suspend fun setWakelock(value: Boolean) = update { it[Keys.wakelock] = value }
    suspend fun setSaveChangesPolicy(value: Policy) = update { it[Keys.saveChangesPolicy] = value.name }
    suspend fun setLocalLinksPolicy(value: Policy) = update { it[Keys.localLinksPolicy] = value.name }
    suspend fun setRemoteImagesPolicy(value: Policy) = update { it[Keys.remoteImagesPolicy] = value.name }
    suspend fun setDecryptPolicy(value: Policy) = update { it[Keys.decryptPolicy] = value.name }
    suspend fun setRecentFilesSortKey(value: RecentFilesSortKey) = update { it[Keys.recentFilesSortKey] = value.name }
    suspend fun setRecentFilesSortOrder(value: SortOrder) = update { it[Keys.recentFilesSortOrder] = value.name }
    suspend fun setCaptureTarget(value: String) = update { it[Keys.captureTarget] = value }
    suspend fun setAgendaDateOnlyHour(value: Int) = update { it[Keys.agendaDateOnlyHour] = value.coerceIn(0, 23) }

    suspend fun setToolbarOrder(order: List<ToolbarButton>) =
        update { it[Keys.toolbarOrder] = ToolbarButton.serializeOrder(order) }

    suspend fun setToolbarHidden(hidden: Set<ToolbarButton>) =
        update { it[Keys.toolbarHidden] = ToolbarButton.serializeHidden(hidden) }

    suspend fun setToolbarVisible(value: Boolean) = update { it[Keys.toolbarVisible] = value }

    // --- user-entered service settings. Secrets go through the
    // Keystore cipher before they touch disk.
    private val cipher: SecretCipher = cipher

    suspend fun setSyncServer(url: String, db: String, user: String, device: String) = update {
        it[Keys.syncUrl] = url.trim()
        it[Keys.syncDb] = db.trim()
        it[Keys.syncUser] = user.trim()
        it[Keys.syncDevice] = device.trim()
    }

    suspend fun setSyncPassword(value: String) = update {
        it[Keys.syncPassword] = if (value.isBlank()) "" else cipher.encrypt(value)
    }

    suspend fun setAttachmentUpload(url: String, key: String) = update {
        it[Keys.attachUrl] = url.trim()
        it[Keys.attachKey] = if (key.isBlank()) "" else cipher.encrypt(key)
    }

    suspend fun setAgentSend(url: String, token: String) = update {
        it[Keys.agentUrl] = url.trim()
        it[Keys.agentToken] = if (token.isBlank()) "" else cipher.encrypt(token)
    }

    suspend fun setTelemetryEnabled(value: Boolean) = update { it[Keys.telemetryEnabled] = value }

    /** The sync settings are complete enough to run: every field the
     *  sync engine needs is non-blank. Sync stays off until then. */
    fun syncConfigured(p: PreferencesData): Boolean =
        p.syncUrl.isNotBlank() && p.syncDb.isNotBlank() &&
            p.syncUser.isNotBlank() && p.syncPassword.isNotBlank() &&
            p.syncDevice.isNotBlank()

    /** Factory reset of the toolbar customization only (order, visibility,
     *  whole-bar switch) — everything back to the shipped defaults. */
    suspend fun resetToolbar() = update { mut ->
        mut.remove(Keys.toolbarOrder)
        mut.remove(Keys.toolbarHidden)
        mut.remove(Keys.toolbarVisible)
    }

    /** Record that [path] was just opened from the home list (fires the list's
     *  most-recently-opened re-sort via the prefs flow). */
    suspend fun recordNoteOpened(path: String) = update { mut ->
        val current = mut[Keys.lastOpenedJson]?.let {
            runCatching { Json.decodeFromString(lastOpenedSerializer, it) }.getOrNull()
        } ?: emptyMap()
        val updated = (current - path) + (path to System.currentTimeMillis())
        mut[Keys.lastOpenedJson] = Json.encodeToString(lastOpenedSerializer, updated)
    }

    suspend fun addRecentFile(file: RememberedFile) {
        update { mut ->
            val current = mut[Keys.recentFilesJson]?.mapNotNull {
                runCatching { Json.decodeFromString<RememberedFile>(it) }.getOrNull()
            } ?: emptyList()
            val merged = (listOf(file) + current.filter { it.uri != file.uri })
                .sortedByDescending { it.pinnedIdx >= 0 }
            // Keep pinned ones plus up to 10 unpinned.
            val pinned = merged.filter { it.isPinned }
            val unpinned = merged.filter { !it.isPinned }.take(10)
            mut[Keys.recentFilesJson] = (pinned + unpinned).map { Json.encodeToString(RememberedFile.serializer(), it) }.toSet()
        }
    }

    suspend fun removeRecentFile(file: RememberedFile) = update { mut ->
        val current = mut[Keys.recentFilesJson]?.mapNotNull {
            runCatching { Json.decodeFromString<RememberedFile>(it) }.getOrNull()
        } ?: emptyList()
        mut[Keys.recentFilesJson] = current.filter { it.uri != file.uri }
            .map { Json.encodeToString(RememberedFile.serializer(), it) }.toSet()
    }

    suspend fun renameRecentFile(file: RememberedFile, newName: String) = update { mut ->
        val current = mut[Keys.recentFilesJson]?.mapNotNull {
            runCatching { Json.decodeFromString<RememberedFile>(it) }.getOrNull()
        } ?: emptyList()
        mut[Keys.recentFilesJson] = current.map {
            if (it.uri == file.uri) it.copy(name = newName) else it
        }.map { Json.encodeToString(RememberedFile.serializer(), it) }.toSet()
    }

    suspend fun setPinned(file: RememberedFile, pinned: Boolean) = update { mut ->
        val current = mut[Keys.recentFilesJson]?.mapNotNull {
            runCatching { Json.decodeFromString<RememberedFile>(it) }.getOrNull()
        } ?: emptyList()
        val pinnedNow = current.filter { it.isPinned }
        val maxIdx = (current.maxOfOrNull { it.pinnedIdx } ?: -1)
        val updated = current.map {
            when {
                it.uri == file.uri && pinned -> it.copy(pinnedIdx = maxIdx + 1)
                it.uri == file.uri && !pinned -> it.copy(pinnedIdx = -1)
                else -> it
            }
        }
        mut[Keys.recentFilesJson] = updated
            .map { Json.encodeToString(RememberedFile.serializer(), it) }.toSet()
    }

    suspend fun addCustomFilterQuery(query: String) = update { mut ->
        val current = mut[Keys.customFilterQueries]?.toList() ?: emptyList()
        val merged = (listOf(query) + current.filter { it != query }).take(10)
        mut[Keys.customFilterQueries] = merged.toSet()
    }

    suspend fun reset() {
        store.edit { it.clear() }
    }

    private object Keys {
        val initialized = booleanPreferencesKey("initialized")
        val themeMode = stringPreferencesKey("theme_mode")
        val textScale = doublePreferencesKey("text_scale")
        val lineSpacing = doublePreferencesKey("line_spacing")
        val fontFamily = stringPreferencesKey("font_family")
        val readerMode = booleanPreferencesKey("reader_mode")
        val fullWidth = booleanPreferencesKey("full_width")
        val wakelock = booleanPreferencesKey("wakelock")
        val saveChangesPolicy = stringPreferencesKey("save_changes_policy")
        val localLinksPolicy = stringPreferencesKey("local_links_policy")
        val remoteImagesPolicy = stringPreferencesKey("remote_images_policy")
        val decryptPolicy = stringPreferencesKey("decrypt_policy")
        val recentFilesJson = stringSetPreferencesKey("recent_files_json")
        val recentFilesSortKey = stringPreferencesKey("recent_files_sort_key")
        val recentFilesSortOrder = stringPreferencesKey("recent_files_sort_order")
        val customFilterQueries = stringSetPreferencesKey("custom_filter_queries")
        val captureTarget = stringPreferencesKey("capture_target")
        // agenda_lead_minutes (removed 2026-11: the alarm path never fires
        // early, so a lead time had nothing to feed) — existing stored values
        // are simply never read again.
        val agendaDateOnlyHour = intPreferencesKey("agenda_date_only_hour")
        val lastOpenedJson = stringPreferencesKey("last_opened_json")
        val toolbarOrder = stringPreferencesKey("toolbar_order")
        val toolbarHidden = stringPreferencesKey("toolbar_hidden")
        val toolbarVisible = booleanPreferencesKey("toolbar_visible")
        val syncUrl = stringPreferencesKey("sync_url")
        val syncDb = stringPreferencesKey("sync_db")
        val syncUser = stringPreferencesKey("sync_user")
        val syncPassword = stringPreferencesKey("sync_password_enc")
        val syncDevice = stringPreferencesKey("sync_device")
        val attachUrl = stringPreferencesKey("attach_url")
        val attachKey = stringPreferencesKey("attach_key_enc")
        val agentUrl = stringPreferencesKey("agent_url")
        val agentToken = stringPreferencesKey("agent_token_enc")
        val telemetryEnabled = booleanPreferencesKey("telemetry_enabled")
    }

    private fun Preferences.toData(): PreferencesData {
        return PreferencesData(
            initialized = this[Keys.initialized] == true,
            themeMode = this[Keys.themeMode]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.System,
            textScale = this[Keys.textScale] ?: 1.0,
            lineSpacing = this[Keys.lineSpacing] ?: 1.0,
            fontFamily = this[Keys.fontFamily] ?: "monospace",
            readerMode = this[Keys.readerMode] == true,
            fullWidth = this[Keys.fullWidth] == true,
            wakelock = this[Keys.wakelock] == true,
            saveChangesPolicy = this[Keys.saveChangesPolicy]?.let { runCatching { Policy.valueOf(it) }.getOrNull() } ?: Policy.Ask,
            localLinksPolicy = this[Keys.localLinksPolicy]?.let { runCatching { Policy.valueOf(it) }.getOrNull() } ?: Policy.Ask,
            remoteImagesPolicy = this[Keys.remoteImagesPolicy]?.let { runCatching { Policy.valueOf(it) }.getOrNull() } ?: Policy.Ask,
            decryptPolicy = this[Keys.decryptPolicy]?.let { runCatching { Policy.valueOf(it) }.getOrNull() } ?: Policy.Ask,
            recentFiles = this[Keys.recentFilesJson]?.mapNotNull {
                runCatching { Json.decodeFromString<RememberedFile>(it) }.getOrNull()
            }?.sortedByDescending { it.pinnedIdx >= 0 } ?: emptyList(),
            recentFilesSortKey = this[Keys.recentFilesSortKey]?.let { runCatching { RecentFilesSortKey.valueOf(it) }.getOrNull() } ?: RecentFilesSortKey.lastOpened,
            recentFilesSortOrder = this[Keys.recentFilesSortOrder]?.let { runCatching { SortOrder.valueOf(it) }.getOrNull() } ?: SortOrder.descending,
            customFilterQueries = this[Keys.customFilterQueries]?.toList() ?: emptyList(),
            captureTarget = this[Keys.captureTarget] ?: "inbox.org",
            agendaDateOnlyHour = this[Keys.agendaDateOnlyHour] ?: 8,
            lastOpened = this[Keys.lastOpenedJson]?.let {
                runCatching { Json.decodeFromString(lastOpenedSerializer, it) }.getOrNull()
            } ?: emptyMap(),
            toolbar = ToolbarConfig(
                visible = this[Keys.toolbarVisible] ?: true,
                order = ToolbarButton.parseOrder(this[Keys.toolbarOrder]),
                hidden = ToolbarButton.parseHidden(this[Keys.toolbarHidden]),
            ),
            syncUrl = this[Keys.syncUrl] ?: "",
            syncDb = this[Keys.syncDb] ?: "",
            syncUser = this[Keys.syncUser] ?: "",
            // Decrypt lazily-checked: a corrupt blob decrypts to blank, which
            // just reads as "not configured" (sync off) rather than crashing.
            syncPassword = this[Keys.syncPassword]?.let { runCatching { cipher.decrypt(it) }.getOrNull() } ?: "",
            syncDevice = this[Keys.syncDevice] ?: "",
            attachUrl = this[Keys.attachUrl] ?: "",
            attachKey = this[Keys.attachKey]?.let { runCatching { cipher.decrypt(it) }.getOrNull() } ?: "",
            agentUrl = this[Keys.agentUrl] ?: "",
            agentToken = this[Keys.agentToken]?.let { runCatching { cipher.decrypt(it) }.getOrNull() } ?: "",
            telemetryEnabled = this[Keys.telemetryEnabled] == true,
        )
    }
}
