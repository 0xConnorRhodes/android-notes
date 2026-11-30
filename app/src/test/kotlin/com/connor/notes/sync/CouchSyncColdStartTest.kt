package com.connor.notes.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * JVM tests for the sync side of a cache-first cold start: the note on screen
 * is the cached file, and the server has moved on.
 *
 * - An edit to the cached note goes out, meets the server's newer revision as
 *   a 409, and is 3-way merged. The open view is told, because the file now
 *   holds more than its own edit.
 * - A fetched pull that has not been applied yet ([SyncHold]) stays off disk
 *   until it is released; the cached bytes are what the user sees meanwhile.
 * - A source built before the engine existed pushes once the engine attaches.
 */
class CouchSyncColdStartTest {

    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun tearDown() {
        SyncHold.release()
        scope.cancel()
    }

    /** One note doc. A PUT whose _rev is stale gets a real 409. */
    private class FakeCouch(var doc: JSONObject?) : Interceptor {
        val puts = mutableListOf<JSONObject>()
        var changes: JSONArray = JSONArray()
        private var revCounter = 100
        private val json = "application/json; charset=utf-8".toMediaType()

        private fun respond(req: Request, code: Int, body: String): Response = Response.Builder()
            .request(req).protocol(okhttp3.Protocol.HTTP_1_1).code(code).message("fake")
            .body(body.toResponseBody(json)).build()

        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            return when {
                req.method == "PUT" -> {
                    val buf = okio.Buffer()
                    req.body!!.writeTo(buf)
                    val body = JSONObject(buf.readUtf8())
                    if (body.optString("_rev") != doc?.optString("_rev")) {
                        respond(req, 409, """{"error":"conflict"}""")
                    } else {
                        puts += body
                        revCounter += 1
                        doc = JSONObject(body.toString()).put("_rev", "1$revCounter")
                        respond(req, 201, """{"ok":true,"rev":"1$revCounter"}""")
                    }
                }
                req.url.encodedPath.contains("/_changes") ->
                    respond(req, 200, JSONObject().put("results", changes).put("last_seq", "42-x").toString())
                req.method == "GET" -> {
                    val d = doc
                    if (d == null) respond(req, 404, """{"error":"not_found"}""")
                    else respond(req, 200, d.toString())
                }
                else -> respond(req, 404, """{"error":"not_found"}""")
            }
        }

        fun client(): OkHttpClient = OkHttpClient.Builder().addInterceptor(this).build()
    }

    private val path = "zzcold/alpha.org"

    /** The cached note. The checkbox sits in the middle: an edit there and a
     *  remote append at the end are separated by unchanged lines, so they
     *  merge cleanly. */
    private val base = "#+title: alpha\n* Alpha\nCACHED\n- [ ] cached todo\n* Tail\nunchanged tail\n"
    private val remote = base + "* Remote append\nREMOTE-APPEND\n"
    private val toggled = base.replace("- [ ] cached", "- [X] cached")

    private fun liveDoc(content: String, rev: String): JSONObject = JSONObject()
        .put("_id", "doc-id").put("_rev", rev).put("type", "note").put("path", path)
        .put("content", content).put("content_hash", sha256Hex(content)).put("deleted", false)

    private suspend fun awaitCond(timeoutMs: Long = 8_000, cond: () -> Boolean) {
        withTimeout(timeoutMs) { while (!cond()) delay(50) }
    }

    /** The phone's cache of the note: the file, and the sync state at rev 1-old. */
    private fun cacheNote(dir: File, state: SyncState): File {
        val file = File(dir, path).apply { parentFile!!.mkdirs(); writeText(base) }
        runBlocking { state.put(path, "doc-id", "1-old", sha256Hex(base), base) }
        return file
    }

    private fun changeResult(doc: JSONObject): JSONArray = JSONArray().put(
        JSONObject().put("seq", "41-x").put("id", "doc-id").put("deleted", false).put("doc", doc)
    )

    @Test
    fun editToACachedNoteMergesTheServersVersionAndTellsTheOpenView() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch(liveDoc(remote, "2-remote")) // another device already pushed more
        val state = SyncState.open(dir)
        val sync = CouchSync(CouchClient("http://couch.test", "notes", "u", "p", "test", fake.client()), dir, state, MergePolicy.markers)
        // What the phone cached: the file and the sync state both sit at rev 1-old.
        val file = cacheNote(dir, state)

        val changes = ArrayList<String>()
        val viewer = scope.launch(Dispatchers.Unconfined) { sync.remoteFileChanges.collect { changes += it } }
        try {
            val src = FileDataSource(path, file, sync, dir)
            assertEquals(base, src.content()) // the cached bytes the view is showing
            src.write(toggled) // a checkbox tapped while the pull is still in flight

            awaitCond { changes.isNotEmpty() }
            assertEquals("the open view is told once", listOf(path), changes)
            val merged = file.readText()
            assertTrue("the edit survives", merged.contains("- [X] cached todo"))
            assertTrue("and so does the server's append", merged.contains("REMOTE-APPEND"))
            assertFalse("disjoint edits never leave markers", merged.contains("<<<<<<<"))
            assertEquals("one clean PUT on top of the server's rev", 1, fake.puts.size)
            assertEquals("2-remote", fake.puts.single().optString("_rev"))
            assertEquals(merged, fake.doc!!.optString("content"))
            assertEquals("state follows the committed rev", sha256Hex(merged), state[path]!!.hash)

            // A later edit pushes on top of the server's rev with no 409: the
            // file gains nothing the view does not already have, so no signal.
            changes.clear()
            src.write(merged.replace("* Alpha\n", "* ALPHA\n"))
            awaitCond { fake.puts.size == 2 }
            delay(200)
            assertEquals("no signal for a plain push", emptyList<String>(), changes)
        } finally {
            viewer.cancel()
            sync.stop()
        }
    }

    @Test
    fun aChangeBehindOurOwnPushDoesNotRollTheFileBack() = runBlocking {
        val dir = tmp.newFolder("notes")
        // The server held rev 4 (another device's append). This device's edit
        // 409-merged on top of it and pushed rev 5. The pull that fetched rev 4
        // is applied only now: behind what the device already holds.
        val pushed = remote.replace("- [ ] cached", "- [X] cached")
        val fake = FakeCouch(liveDoc(pushed, "5-ours"))
        fake.changes = changeResult(liveDoc(remote, "4-remote"))
        val state = SyncState.open(dir)
        val sync = CouchSync(CouchClient("http://couch.test", "notes", "u", "p", "test", fake.client()), dir, state, MergePolicy.markers)
        val file = File(dir, path).apply { parentFile!!.mkdirs(); writeText(pushed) }
        state.put(path, "doc-id", "5-ours", sha256Hex(pushed), pushed)
        val changes = ArrayList<String>()
        val viewer = scope.launch(Dispatchers.Unconfined) { sync.remoteFileChanges.collect { changes += it } }
        try {
            assertTrue(sync.pullOnce())
            assertEquals("the merged file is not rewritten with the pre-merge copy", pushed, file.readText())
            assertEquals("no signal: nothing changed", emptyList<String>(), changes)
            assertEquals("5-ours", state[path]!!.rev)
            assertEquals("the watermark still moves past the stale row", "42-x", sync.snapshot.value.lastSeq)

            // Without a usable revision the guard stays out of the way.
            fake.changes = changeResult(liveDoc(remote, ""))
            state.put(path, "doc-id", "1-old", sha256Hex(pushed), pushed)
            assertTrue(sync.pullOnce())
            assertEquals(remote, file.readText())
        } finally {
            viewer.cancel()
            sync.stop()
        }
    }

    @Test
    fun anEditAdjacentToTheRemoteChangeLandsAsMarkersNotSilently() = runBlocking {
        // Existing conflict behavior, unchanged by the cache-first start: two
        // edits with no unchanged line between them cannot be merged, so the
        // note gets <<<<<<< markers and the remote side a .conflict snapshot.
        val dir = tmp.newFolder("notes")
        val lastLine = "#+title: alpha\n* Alpha\n- [ ] cached todo\n"
        val fake = FakeCouch(liveDoc(lastLine + "* Remote append\nREMOTE-APPEND\n", "2-remote"))
        val state = SyncState.open(dir)
        val sync = CouchSync(CouchClient("http://couch.test", "notes", "u", "p", "test", fake.client()), dir, state, MergePolicy.markers)
        val file = File(dir, path).apply { parentFile!!.mkdirs(); writeText(lastLine) }
        state.put(path, "doc-id", "1-old", sha256Hex(lastLine), lastLine)
        try {
            val src = FileDataSource(path, file, sync, dir)
            src.content()
            src.write(lastLine.replace("- [ ]", "- [X]"))
            awaitCond { fake.puts.size == 1 }
            val onDisk = file.readText()
            assertTrue("conflict is visible in the note", onDisk.contains("<<<<<<<"))
            assertTrue("both sides are inside it", onDisk.contains("- [X]") && onDisk.contains("REMOTE-APPEND"))
            assertTrue("the remote side is snapshotted next to it",
                dir.walkTopDown().any { it.name.contains(".conflict.") })
        } finally {
            sync.stop()
        }
    }

    @Test
    fun aHeldPullStaysOffDiskUntilReleased() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch(liveDoc(remote, "2-remote"))
        fake.changes = changeResult(liveDoc(remote, "2-remote")) // fetched, not yet applied
        val state = SyncState.open(dir)
        val file = cacheNote(dir, state)
        val sync = CouchSync(CouchClient("http://couch.test", "notes", "u", "p", "test", fake.client()), dir, state, MergePolicy.markers)
        val changes = ArrayList<String>()
        val viewer = scope.launch(Dispatchers.Unconfined) { sync.remoteFileChanges.collect { changes += it } }
        try {
            SyncHold.engage()
            val pull = scope.launch { sync.pullOnce() }
            delay(400)
            assertFalse("the pull waits on the gate", pull.isCompleted)
            assertEquals("cached bytes while the sync is in flight", base, file.readText())
            assertTrue(changes.isEmpty())
            assertEquals("1-old", state[path]!!.rev)

            SyncHold.release()
            pull.join()
            assertEquals(remote, file.readText())
            assertEquals(listOf(path), changes)
            assertEquals("2-remote", state[path]!!.rev)
        } finally {
            viewer.cancel()
            sync.stop()
        }
    }

    @Test
    fun aSourceBuiltBeforeTheEnginePushesOnceItAttaches() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch(liveDoc(remote, "2-remote"))
        val state = SyncState.open(dir)
        val sync = CouchSync(CouchClient("http://couch.test", "notes", "u", "p", "test", fake.client()), dir, state, MergePolicy.markers)
        val file = cacheNote(dir, state)
        try {
            // Cold start: the home list and the document resolve the source before NotesApp.sync exists.
            val src = FileDataSource.at(path, dir, sync = null)
            assertEquals(base, src.content())
            // The engine attaches (DocumentViewModel does this assignment).
            src.sync = sync
            src.write(toggled)
            awaitCond { fake.puts.size == 1 }
            assertEquals("the cached-note edit reached the server, merged", fake.doc!!.optString("content"), file.readText())
            assertTrue(file.readText().contains("REMOTE-APPEND"))
        } finally {
            sync.stop()
        }
    }
}
