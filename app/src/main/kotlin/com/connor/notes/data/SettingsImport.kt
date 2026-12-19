package com.connor.notes.data

import org.json.JSONObject

/**
 * Settings import: a settings bundle is a small JSON file with this
 * app's service settings, so first setup is one file open and one
 * approval tap instead of typing each value by hand. The file lives
 * in the synced settings folder and carries only the values the
 * settings page itself stores.
 *
 * Format (generic across apps, version 1):
 *
 *     {
 *       "appId": "com.connor.notes",
 *       "formatVersion": 1,
 *       "fields": { "CouchDB URL": "https://…", … }
 *     }
 *
 * Field values are simple scalars (strings, booleans, numbers),
 * coerced to the strings the store writes. Fields this app does not
 * know are ignored by [apply] and reported as skipped by the caller.
 * A bundle for another app is rejected outright: importing the wrong
 * app's file would silently write nonsense into the service
 * sections.
 */
data class ImportBundle(
    val appId: String,
    val formatVersion: Int,
    val fields: Map<String, String>,
)

/** The file exists but is not a readable settings bundle. */
class InvalidBundleException(message: String) : Exception(message)

/** The bundle parses but belongs to a different app. */
class WrongAppException(val bundleAppId: String) : Exception(
    "This settings file is for $bundleAppId, not for this app."
)

object SettingsImport {

    const val FORMAT_VERSION = 1
    const val APP_ID = "com.connor.notes"

    /** The settings-page fields this app consumes, grouped by the
     *  settings section each one belongs to. The import summary and
     *  the per-section connection probes are both driven from this. */
    val FIELD_SECTIONS: Map<String, String> = mapOf(
        "CouchDB URL" to "Sync",
        "CouchDB database" to "Sync",
        "CouchDB username" to "Sync",
        "CouchDB password" to "Sync",
        "Device name" to "Sync",
        "Attachment upload URL" to "Attachments",
        "Attachment upload key" to "Attachments",
        "Send to Agent URL" to "Send to Agent",
        "Send to Agent token" to "Send to Agent",
    )

    /** Parses and validates bundle text. Throws [WrongAppException]
     *  for another app's bundle, [InvalidBundleException] for
     *  anything that is not a version-1 bundle at all. */
    fun parse(text: String): ImportBundle {
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw InvalidBundleException("Not a settings file: $e")
        }
        val appId = root.optString("appId", "")
        if (appId.isEmpty()) {
            throw InvalidBundleException("The settings file has no appId.")
        }
        if (appId != APP_ID) throw WrongAppException(appId)
        val version = root.optInt("formatVersion", -1)
        if (version != FORMAT_VERSION) {
            throw InvalidBundleException(
                "Unsupported settings format version: $version"
            )
        }
        val fieldsJson = root.optJSONObject("fields")
            ?: throw InvalidBundleException("The settings file has no fields object.")
        val fields = LinkedHashMap<String, String>()
        for (key in fieldsJson.keys()) {
            when (val value = fieldsJson.get(key)) {
                is String -> fields[key] = value
                is Boolean -> fields[key] = value.toString()
                is Int -> fields[key] = value.toString()
                is Long -> fields[key] = value.toString()
                is Double -> fields[key] = value.toString()
                else -> throw InvalidBundleException(
                    "Field \"$key\" is not a simple value."
                )
            }
        }
        return ImportBundle(appId, version, fields)
    }

    /** Writes every field the app knows through the same Preferences
     *  methods the settings page uses (the password, upload key, and
     *  agent token land Keystore-encrypted through them), and returns
     *  the applied field names. Unknown fields are skipped. Secrets
     *  never pass through any visible state. */
    suspend fun apply(
        bundle: ImportBundle,
        prefs: Preferences,
        current: PreferencesData,
    ): List<String> {
        val applied = mutableListOf<String>()
        // Group fields commit through their group setter, merged over the
        // stored values: the setter writes every key in its group, so the
        // fields that did not arrive keep what is already stored.
        var url = current.syncUrl
        var db = current.syncDb
        var user = current.syncUser
        var device = current.syncDevice
        var attachUrl = current.attachUrl
        var attachKey = current.attachKey
        var agentUrl = current.agentUrl
        var agentToken = current.agentToken
        for ((name, value) in bundle.fields) {
            when (name) {
                "CouchDB URL" -> { url = value.trim(); applied.add(name) }
                "CouchDB database" -> { db = value.trim(); applied.add(name) }
                "CouchDB username" -> { user = value.trim(); applied.add(name) }
                "Device name" -> { device = value.trim(); applied.add(name) }
                "CouchDB password" -> {
                    prefs.setSyncPassword(value)
                    applied.add(name)
                }
                "Attachment upload URL" -> { attachUrl = value.trim(); applied.add(name) }
                "Attachment upload key" -> { attachKey = value; applied.add(name) }
                "Send to Agent URL" -> { agentUrl = value.trim(); applied.add(name) }
                "Send to Agent token" -> { agentToken = value; applied.add(name) }
                else -> continue
            }
        }
        if (listOf("CouchDB URL", "CouchDB database", "CouchDB username", "Device name")
                .any { it in applied }
        ) {
            prefs.setSyncServer(url, db, user, device)
        }
        if ("Attachment upload URL" in applied || "Attachment upload key" in applied) {
            prefs.setAttachmentUpload(attachUrl, attachKey)
        }
        if ("Send to Agent URL" in applied || "Send to Agent token" in applied) {
            prefs.setAgentSend(agentUrl, agentToken)
        }
        return applied
    }
}

/** One post-import connection probe outcome, shown verbatim: the same
 *  plain text the section's own Test connection button shows (raw
 *  status and body, or the raw exception). */
data class ImportSectionResult(
    val section: String,
    val ok: Boolean,
    val detail: String,
)
