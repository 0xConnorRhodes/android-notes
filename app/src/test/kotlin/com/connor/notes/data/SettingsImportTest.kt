package com.connor.notes.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The settings bundle: parse (format, app-id rejection, scalar
 * coercion), apply (the same Preferences writes the settings page
 * uses, secrets encrypted at rest), and the field-to-section map the
 * summary and per-section probes are driven from.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class SettingsImportTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearStore(): Unit = runBlocking {
        Preferences(context, PlainCipher()).reset()
    }

    private fun prefs() = Preferences(context, PlainCipher())

    private fun bundle(fields: String, appId: String = SettingsImport.APP_ID) = """
        {"appId": "$appId", "formatVersion": 1, "fields": {$fields}}
    """.trimIndent()

    @Test
    fun parseValidBundle() {
        val parsed = SettingsImport.parse(
            bundle(
                "\"CouchDB URL\": \"https://db.example.com\"," +
                    "\"CouchDB database\": \"notes\"," +
                    "\"CouchDB password\": \"pw\""
            )
        )
        assertEquals(SettingsImport.APP_ID, parsed.appId)
        assertEquals(1, parsed.formatVersion)
        assertEquals("https://db.example.com", parsed.fields["CouchDB URL"])
        assertEquals("notes", parsed.fields["CouchDB database"])
        assertEquals("pw", parsed.fields["CouchDB password"])
    }

    @Test
    fun wrongAppIsRejectedByName() {
        try {
            SettingsImport.parse(
                bundle("\"CouchDB URL\": \"x\"", appId = "com.connor.movieplayer")
            )
            fail("expected WrongAppException")
        } catch (e: WrongAppException) {
            assertEquals("com.connor.movieplayer", e.bundleAppId)
            assertTrue(e.message!!.contains("com.connor.movieplayer"))
        }
    }

    @Test
    fun malformedAndUnversionedFilesAreRefused() {
        for (text in listOf(
            "not json at all",
            "{\"fields\": {}}",
            "{\"appId\": \"${SettingsImport.APP_ID}\"}",
            "{\"appId\": \"${SettingsImport.APP_ID}\", \"formatVersion\": 2, \"fields\": {}}",
            "{\"appId\": \"${SettingsImport.APP_ID}\", \"formatVersion\": 1}",
            "{\"appId\": \"${SettingsImport.APP_ID}\", \"formatVersion\": 1, \"fields\": " +
                "{\"CouchDB URL\": {\"nested\": true}}}",
        )) {
            try {
                SettingsImport.parse(text)
                fail("expected InvalidBundleException for: $text")
            } catch (expected: InvalidBundleException) {
                // one of the six malformed shapes above
            } catch (wrong: WrongAppException) {
                fail("wrong-app rejection must not fire for: $text")
            }
        }
    }

    @Test
    fun applyWritesTheSameStoreWritesTheSettingsPageUses(): Unit = runBlocking {
        val store = prefs()
        val parsed = SettingsImport.parse(
            bundle(
                "\"CouchDB URL\": \"https://db.example.com\"," +
                    "\"CouchDB database\": \"notes\"," +
                    "\"CouchDB username\": \"notes-app\"," +
                    "\"Device name\": \"e2e-device\"," +
                    "\"CouchDB password\": \"pw-123\"," +
                    "\"Attachment upload URL\": \"https://up.example.com\"," +
                    "\"Attachment upload key\": \"up-key-1\"," +
                    "\"Send to Agent URL\": \"https://agent.example.com/send\"," +
                    "\"Send to Agent token\": \"tok-1\"," +
                    "\"futureField\": \"ignored\""
            )
        )
        val applied = SettingsImport.apply(parsed, store, store.load())
        assertEquals(
            listOf(
                "CouchDB URL", "CouchDB database", "CouchDB username",
                "Device name", "CouchDB password", "Attachment upload URL",
                "Attachment upload key", "Send to Agent URL", "Send to Agent token",
            ),
            applied,
        )
        val p = store.load()
        assertEquals("https://db.example.com", p.syncUrl)
        assertEquals("notes", p.syncDb)
        assertEquals("notes-app", p.syncUser)
        assertEquals("e2e-device", p.syncDevice)
        assertEquals("pw-123", p.syncPassword)
        assertEquals("https://up.example.com", p.attachUrl)
        assertEquals("up-key-1", p.attachKey)
        assertEquals("https://agent.example.com/send", p.agentUrl)
        assertEquals("tok-1", p.agentToken)
    }

    @Test
    fun importedSecretsAreEncryptedAtRestAndSurviveARebuild(): Unit = runBlocking {
        val store = prefs()
        val parsed = SettingsImport.parse(
            bundle("\"CouchDB password\": \"pw-123\", \"Send to Agent token\": \"tok-1\"")
        )
        SettingsImport.apply(parsed, store, store.load())

        // Round-trip through a fresh Preferences: the values survive.
        val p = prefs().load()
        assertEquals("pw-123", p.syncPassword)
        assertEquals("tok-1", p.agentToken)

        // A store reading through a cipher that cannot decrypt the stored
        // forms sees blank, not the plaintext: the values are only on disk
        // in cipher output.
        val failing = Preferences(context, object : SecretCipher {
            override fun encrypt(plain: String) = "!"
            override fun decrypt(encoded: String): String =
                throw IllegalStateException("not this cipher's output")
        })
        val alien = failing.load()
        assertEquals("", alien.syncPassword)
        assertEquals("", alien.agentToken)
    }

    @Test
    fun fieldSectionsCoverEveryKnownField() {
        val known = setOf(
            "CouchDB URL", "CouchDB database", "CouchDB username",
            "CouchDB password", "Device name",
            "Attachment upload URL", "Attachment upload key",
            "Send to Agent URL", "Send to Agent token",
        )
        assertEquals(known, SettingsImport.FIELD_SECTIONS.keys)
        assertEquals(
            setOf("Sync", "Attachments", "Send to Agent"),
            SettingsImport.FIELD_SECTIONS.values.toSet(),
        )
    }
}
