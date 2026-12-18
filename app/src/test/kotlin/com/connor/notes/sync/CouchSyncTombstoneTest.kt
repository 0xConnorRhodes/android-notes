package com.connor.notes.sync

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * JVM tests for the tombstone (deleted:true) guards in [CouchSync].
 *
 * Reproduces the 2026-11-15 example-note.org zombie: the agent renamed the note over
 * SSH (mv = delete + create), the desktop sync daemon tombstoned the CouchDB doc, and ten
 * minutes later the phone's push PUT `deleted:false` over the tombstone with
 * its stale local copy — the note resurrected on the build host with its original
 * content. The phone's push paths (`adoptExisting`, `putWithMerge`'s 409
 * branch) never looked at `NoteDoc.deleted`. Policy (settled 2026-11-15):
 * tombstones are kept forever; a deletion wins over a racing edit (the losing
 * edit is preserved INSIDE the tombstone doc); only an explicit recreate
 * supersedes a tombstone; a stale sync push never flips deleted back to
 * false.
 */
class CouchSyncTombstoneTest {

    @get:Rule val tmp = TemporaryFolder()

    /** Minimal in-memory CouchDB: one note doc, the by_path view, canned
     *  _changes results, a 409 arm for the next PUT. */
    private class FakeCouch(private val lastSeq: String = "42-x") : Interceptor {
        var doc: JSONObject? = null
        val puts = mutableListOf<JSONObject>()
        var changesResults: JSONArray = JSONArray()
        var failNextPut = false
        private var revCounter = 100
        private val json = "application/json; charset=utf-8".toMediaType()

        private fun respond(req: Request, code: Int, body: String): Response =
            Response.Builder()
                .request(req)
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(code)
                .message("fake")
                .body(body.toResponseBody(json))
                .build()

        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val path = req.url.encodedPath
            return when {
                req.method == "PUT" -> {
                    val buf = okio.Buffer()
                    req.body!!.writeTo(buf)
                    val body = JSONObject(buf.readUtf8())
                    if (failNextPut) {
                        failNextPut = false
                        respond(req, 409, """{"error":"conflict"}""")
                    } else {
                        puts += body
                        revCounter += 1
                        // Copy before mutating: body is the recorded request.
                        doc = JSONObject(body.toString()).put("_rev", "1$revCounter")
                        respond(req, 201, """{"ok":true,"rev":"1$revCounter"}""")
                    }
                }
                path.contains("_view/by_path") -> {
                    // Mirror the daemon's real by_path view: it maps every
                    // type=note doc INCLUDING soft-delete tombstones — the
                    // app's tombstone guards rely on getByPath returning them.
                    val d = doc
                    val rows = JSONArray()
                    if (d != null && d.optString("type") == "note") {
                        rows.put(JSONObject().put("doc", d))
                    }
                    respond(req, 200, JSONObject().put("rows", rows).toString())
                }
                path.contains("/_changes") ->
                    respond(req, 200, JSONObject().put("results", changesResults).put("last_seq", lastSeq).toString())
                req.method == "GET" -> {
                    val d = doc
                    if (d == null) respond(req, 404, """{"error":"not_found"}""")
                    else respond(req, 200, d.toString())
                }
                else -> respond(req, 405, "")
            }
        }

        fun client(): OkHttpClient = OkHttpClient.Builder()
            .addInterceptor(this)
            .build()

        fun softDelete(content: String = "", rev: String = "50-tomb"): JSONObject =
            JSONObject()
                .put("_id", "doc-id")
                .put("_rev", rev)
                .put("type", "note")
                .put("path", "zombie.org")
                .put("content", content)
                .put("content_hash", sha256Hex(content))
                .put("deleted", true)

        fun liveDoc(content: String, rev: String = "10-live"): JSONObject =
            JSONObject()
                .put("_id", "doc-id")
                .put("_rev", rev)
                .put("type", "note")
                .put("path", "zombie.org")
                .put("content", content)
                .put("content_hash", sha256Hex(content))
                .put("deleted", false)
    }

    private fun newSync(fake: FakeCouch, dir: File): CouchSync = runBlocking {
        val state = SyncState.open(dir)
        CouchSync(CouchClient("http://couch.test", "notes", "u", "p", "test", fake.client()), dir, state, MergePolicy.markers)
    }

    /** [pushLocal] debounces ~1s; wait for the push to land. */
    private suspend fun awaitPush(sync: CouchSync, timeoutMs: Long = 8000, condition: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(100)
        }
    }

    // ---- the resurrection bug: push into a tombstoned path ----------------

    @Test
    fun staleCopyOverTombstoneIsNeutralizedNotResurrected() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch()
        fake.doc = fake.softDelete(content = "original 423 bytes")
        val sync = newSync(fake, dir)
        val file = File(dir, "zombie.org")
        file.writeText("original 423 bytes") // stale local copy, no state row

        sync.pushLocal("zombie.org", "original 423 bytes")
        awaitPush(sync) { file.exists().not() }

        assertFalse("stale copy must be removed, not pushed", file.exists())
        assertEquals("no PUT may flip deleted back", 0, fake.puts.size)
        assertNull("state forgotten", sync.state["zombie.org"])
        sync.stop()
    }

    @Test
    fun divergentLocalCopyIsPreservedInsideTombstone() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch()
        fake.doc = fake.softDelete(content = "original 423 bytes")
        val sync = newSync(fake, dir)
        val file = File(dir, "zombie.org")
        file.writeText("original 423 bytes\n* un-pushed phone edit")

        sync.pushLocal("zombie.org", "original 423 bytes\n* un-pushed phone edit")
        awaitPush(sync) { file.exists().not() }

        assertFalse(file.exists())
        assertEquals("exactly the preserve PUT", 1, fake.puts.size)
        val body = fake.puts[0]
        assertTrue(body.optBoolean("deleted"))
        assertEquals("original 423 bytes\n* un-pushed phone edit", body.optString("content"))
        assertNull(sync.state["zombie.org"])
        // The losing edit is also kept as a local conflict snapshot.
        val snap = dir.walkTopDown().firstOrNull { it.name.contains(".conflict.") }
        assertNotNull("conflict snapshot exists", snap)
        sync.stop()
    }

    @Test
    fun explicitRecreateSupersedesTombstone() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch()
        fake.doc = fake.softDelete(content = "original 423 bytes")
        val sync = newSync(fake, dir)

        // User explicitly creates a new note at the tombstoned path.
        sync.createNote("zombie.org", "* a genuinely new note")
        awaitPush(sync) { fake.puts.isNotEmpty() }

        assertEquals(1, fake.puts.size)
        val body = fake.puts[0]
        assertFalse("explicit recreate flips deleted", body.optBoolean("deleted"))
        assertEquals("* a genuinely new note", body.optString("content"))
        assertEquals("PUT carries the tombstone's rev (supersede)", "50-tomb", body.optString("_rev"))
        sync.stop()
    }

    @Test
    fun putWithMergeAgainstTombstoneNeutralizesStaleCopy() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch()
        fake.doc = fake.softDelete(content = "original 423 bytes")
        val sync = newSync(fake, dir)
        val file = File(dir, "zombie.org")
        file.writeText("original 423 bytes\n* phone edit")
        // Phone still tracks the PRE-delete rev: its PUT 409s, the re-GET
        // returns the tombstone — this exact sequence resurrected example-note.org.
        sync.state.put("zombie.org", "doc-id", "10-live", sha256Hex("original 423 bytes"), "original 423 bytes")
        fake.failNextPut = true

        sync.pushLocal("zombie.org", "original 423 bytes\n* phone edit")
        awaitPush(sync) { file.exists().not() }

        assertFalse(file.exists())
        assertEquals("only the 409'd PUT + the preserve PUT — no resurrection PUT", 1, fake.puts.size)
        assertTrue("diverged edit preserved inside tombstone", fake.puts[0].optBoolean("deleted"))
        assertNull(sync.state["zombie.org"])
        sync.stop()
    }

    @Test
    fun putWithMergeAgainstTombstoneWithExplicitRecreateSupersedes() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch()
        fake.doc = fake.softDelete(content = "original 423 bytes")
        val sync = newSync(fake, dir)
        val file = File(dir, "zombie.org")
        file.writeText("* recreated note")
        sync.state.put("zombie.org", "doc-id", "10-live", sha256Hex("original 423 bytes"), "original 423 bytes")
        // The stale-rev PUT must 409 so putWithMerge re-GETs and finds the
        // tombstone; then the explicit recreate supersedes it.
        fake.failNextPut = true
        // Mark as explicit recreate the way createNote/renameMove do.
        sync.markExplicitCreate("zombie.org")

        sync.pushLocal("zombie.org", "* recreated note")
        awaitPush(sync) { fake.puts.size >= 1 }

        val last = fake.puts.last()
        assertFalse(last.optBoolean("deleted"))
        assertEquals("* recreated note", last.optString("content"))
        assertTrue(file.exists())
        sync.stop()
    }

    // ---- pull-side: tombstone consumed, racing edit preserved --------------

    @Test
    fun pulledTombstoneDeletesFileAndPreservesRacingEdit() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch()
        val original = "* original note"
        fake.changesResults = JSONArray().put(
            JSONObject()
                .put("seq", "40-x")
                .put("id", "doc-id")
                .put("deleted", false)
                .put("doc", fake.softDelete(content = ""))
        )
        val sync = newSync(fake, dir)
        val file = File(dir, "zombie.org")
        file.writeText("$original\n* racing un-pushed edit")
        sync.state.put("zombie.org", "doc-id", "10-live", sha256Hex(original), original)

        assertTrue(sync.pullOnce())
        assertFalse("tombstone consumed — file removed", file.exists())
        assertNull(sync.state["zombie.org"])
        val preserve = fake.puts.filter { it.optBoolean("deleted") && it.optString("content").contains("racing") }
        assertEquals("losing edit preserved inside tombstone doc", 1, preserve.size)
        sync.stop()
    }

    @Test
    fun pulledTombstoneWithMatchingContentJustDeletes() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch()
        val original = "* original note"
        fake.changesResults = JSONArray().put(
            JSONObject()
                .put("seq", "40-x")
                .put("id", "doc-id")
                .put("deleted", false)
                .put("doc", fake.softDelete(content = original))
        )
        val sync = newSync(fake, dir)
        val file = File(dir, "zombie.org")
        file.writeText(original) // identical to tombstone content — nothing diverged
        sync.state.put("zombie.org", "doc-id", "10-live", sha256Hex(original), original)

        assertTrue(sync.pullOnce())
        assertFalse(file.exists())
        assertEquals("no preserve PUT needed", 0, fake.puts.size)
        sync.stop()
    }

    // ---- parseChanges: hard-delete tombstones must not be dropped ----------

    @Test
    fun hardDeleteTombstoneBodyIsNotDropped() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch()
        fake.doc = null // CouchDB hard-delete leaves no body we can serve
        val original = "* original note"
        // include_docs=true tombstone body: {_id,_rev,_deleted} — NO type field.
        fake.changesResults = JSONArray().put(
            JSONObject()
                .put("seq", "40-x")
                .put("id", "doc-id")
                .put("deleted", true)
                .put("doc", JSONObject().put("_id", "doc-id").put("_rev", "51-hdel").put("_deleted", true))
        )
        val sync = newSync(fake, dir)
        val file = File(dir, "zombie.org")
        file.writeText(original)
        sync.state.put("zombie.org", "doc-id", "10-live", sha256Hex(original), original)

        assertTrue(sync.pullOnce())
        assertFalse("hard-delete tombstone must delete the local file", file.exists())
        assertNull(sync.state["zombie.org"])
        sync.stop()
    }

    @Test
    fun nonNoteLiveDocIsStillSkipped() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch()
        fake.changesResults = JSONArray().put(
            JSONObject()
                .put("seq", "40-x")
                .put("id", "other")
                .put("deleted", false)
                .put("doc", JSONObject().put("_id", "other").put("_rev", "1-x").put("language", "javascript"))
        )
        val sync = newSync(fake, dir)
        assertTrue(sync.pullOnce())
        assertEquals("watermark advanced", "42-x", sync.snapshot.value.lastSeq)
        sync.stop()
    }
}
