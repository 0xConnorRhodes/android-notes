package com.connor.notes.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.connor.notes.data.ImportSectionResult
import com.connor.notes.data.PlainCipher
import com.connor.notes.data.Preferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * The import section (rung 1): a pending bundle is summarized with
 * field names only, nothing is written before the one approval tap,
 * the apply uses the same Preferences the settings page writes, the
 * per-section probe outcomes come back verbatim, and another app's
 * bundle is refused before any approval is offered.
 */
// A bare Application: the section takes Preferences as a parameter and
// a fake tester, and touches nothing from the app graph.
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class ImportSectionUiTest {

    @get:Rule
    val rule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearStore(): Unit = runBlocking {
        Preferences(context, PlainCipher()).reset()
    }

    private fun prefs() = Preferences(context, PlainCipher())

    private fun bundleFile(json: String): String {
        val f = File(context.cacheDir, "import-${System.nanoTime()}.json")
        f.writeText(json)
        return android.net.Uri.fromFile(f).toString()
    }

    private val fakeTester = ImportTester { _, _ ->
        listOf(ImportSectionResult("Sync", true, "OK: HTTP 200 OK"))
    }

    @Test
    fun nothingIsWrittenBeforeTheApprovalTap(): Unit = runBlocking {
        val store = prefs()
        val uri = bundleFile(
            """{"appId": "com.connor.notes", "formatVersion": 1, "fields":
                {"CouchDB URL": "https://db.example.com", "CouchDB database": "notes",
                 "CouchDB username": "notes-app", "Device name": "e2e-device",
                 "CouchDB password": "pw-123",
                 "Attachment upload URL": "https://up.example.com",
                 "Attachment upload key": "up-key-1",
                 "Send to Agent URL": "https://agent.example.com/send",
                 "Send to Agent token": "tok-1"}}"""
        )
        rule.setContent {
            ImportSection(preferences = store, pendingUri = uri, tester = fakeTester)
        }

        // The summary names sections, never values.
        rule.onNodeWithText(
            "Fills: Sync, Attachments, Send to Agent", substring = true
        ).assertExists()

        rule.runOnIdle {
            val p = runBlocking { store.load() }
            assertEquals("", p.syncUrl)
            assertEquals("", p.syncPassword)
            assertEquals("", p.agentToken)
        }

        rule.onNodeWithText("Import").performClick()

        // The results line appears only after the apply coroutine has
        // fully committed; wait for it instead of racing the store.
        rule.waitUntil(timeoutMillis = 10_000) {
            rule.onAllNodesWithText("Sync: OK: HTTP 200 OK")
                .fetchSemanticsNodes().isNotEmpty()
        }

        rule.runOnIdle {
            val p = runBlocking { store.load() }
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
        rule.onNodeWithText("Sync: OK: HTTP 200 OK").assertExists()
    }

    @Test
    fun wrongAppBundleIsRefusedWithoutAnImportButton(): Unit = runBlocking {
        val store = prefs()
        val uri = bundleFile(
            """{"appId": "com.connor.movieplayer", "formatVersion": 1,
                "fields": {"syncServerUrl": "https://db.example.com"}}"""
        )
        rule.setContent {
            ImportSection(preferences = store, pendingUri = uri, tester = fakeTester)
        }

        rule.onNodeWithText(
            "This settings file is for com.connor.movieplayer", substring = true
        ).assertExists()
        assertEquals(
            0,
            rule.onAllNodesWithText("Import").fetchSemanticsNodes().size,
        )
        rule.runOnIdle {
            runBlocking { assertEquals("", store.load().syncUrl) }
        }
    }

    @Test
    fun unreadableFileShowsTheRawError(): Unit = runBlocking {
        val store = prefs()
        val uri = bundleFile("{broken")
        rule.setContent {
            ImportSection(preferences = store, pendingUri = uri, tester = fakeTester)
        }
        rule.onNodeWithText(
            "Not a settings file", substring = true
        ).assertExists()
        rule.runOnIdle {
            runBlocking { assertEquals("", store.load().syncUrl) }
        }
    }

    @Test
    fun sectionProbesReportRawFailuresVerbatim(): Unit = runBlocking {
        val store = prefs()
        val uri = bundleFile(
            """{"appId": "com.connor.notes", "formatVersion": 1,
                "fields": {"Send to Agent URL": "https://agent.example.com/send",
                           "Send to Agent token": "tok-1"}}"""
        )
        val failing = ImportTester { _, _ ->
            listOf(
                ImportSectionResult(
                    "Send to Agent", false,
                    "Failed: HTTP 401 Unauthorized: bad token",
                ),
            )
        }
        rule.setContent {
            ImportSection(preferences = store, pendingUri = uri, tester = failing)
        }
        rule.onNodeWithText("Import").performClick()
        rule.waitUntil(timeoutMillis = 10_000) {
            rule.onAllNodesWithText(
                "Send to Agent: Failed: HTTP 401 Unauthorized: bad token"
            ).fetchSemanticsNodes().isNotEmpty()
        }
        rule.runOnIdle {
            runBlocking { assertEquals("tok-1", store.load().agentToken) }
        }
        rule.onNodeWithText(
            "Send to Agent: Failed: HTTP 401 Unauthorized: bad token"
        ).assertExists()
        assertTrue(store.load().agentUrl.isNotBlank())
    }
}
