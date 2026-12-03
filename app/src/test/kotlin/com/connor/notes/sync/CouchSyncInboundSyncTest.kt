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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Regression guard for the reported v134 inbound-sync failure
 * (Connor, 2026-12-03): on an established install, edits made on the
 * computer were reported as not reaching the phone, while v133 synced
 * the same data fine.
 *
 * The shape mirrors the real incident as closely as a JVM test can: the
 * sync state is an established one (a non-zero changes watermark, so no
 * bootstrap pass runs), the held revision is a real-style CouchDB rev at
 * a two-digit generation, and the server's newer revision arrives
 * through the real changes-feed path ([CouchSync.pullOnce], the same
 * code the foreground catch-up and cold start run).
 *
 * Bisect result: this scenario passes on v133 (5920bd4d) and on every
 * v134 commit alike, which is part of the evidence that the v134 range
 * did not break the engine's inbound path. The full investigation is in
 * $home_repo/apps/android/learnings/inbound-sync-staleness-was-timing-and-process-death.md.
 * This test stays as the guard for the established-install inbound path.
 */
class CouchSyncInboundSyncTest {

    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun tearDown() {
        scope.cancel()
    }

    /** A CouchDB stand-in: GET serves [docs] by id, _changes serves
     *  [changes]. PUT is not exercised by these tests. */
    private class FakeCouch : Interceptor {
        val docs = mutableMapOf<String, JSONObject>()
        var changes: JSONArray = JSONArray()
        var lastSeq: String = "101-y"
        private val json = "application/json; charset=utf-8".toMediaType()

        private fun respond(req: Request, code: Int, body: String): Response = Response.Builder()
            .request(req).protocol(okhttp3.Protocol.HTTP_1_1).code(code).message("fake")
            .body(body.toResponseBody(json)).build()

        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            return when {
                req.url.encodedPath.contains("/_changes") ->
                    respond(req, 200, JSONObject().put("results", changes).put("last_seq", lastSeq).toString())
                req.method == "GET" -> {
                    val id = req.url.pathSegments.last()
                    val d = docs[id]
                    if (d == null) respond(req, 404, """{"error":"not_found"}""")
                    else respond(req, 200, d.toString())
                }
                else -> respond(req, 404, """{"error":"not_found"}""")
            }
        }

        fun client(): OkHttpClient = OkHttpClient.Builder().addInterceptor(this).build()
    }

    private fun liveDoc(id: String, path: String, content: String, rev: String): JSONObject = JSONObject()
        .put("_id", id).put("_rev", rev).put("type", "note").put("path", path)
        .put("content", content).put("content_hash", sha256Hex(content)).put("deleted", false)

    private fun changeResult(doc: JSONObject, seq: String): JSONObject =
        JSONObject().put("seq", seq).put("id", doc.getString("_id")).put("deleted", false).put("doc", doc)

    private suspend fun awaitCond(timeoutMs: Long = 8_000, cond: () -> Boolean) {
        withTimeout(timeoutMs) { while (!cond()) delay(50) }
    }

    private val gymPath = "sample-log.org"
    private val gymV1 = "#+title: Sample Log\n* Days\n** [2026-12-03 Thu]\n*** project: sample task  :python:project:\n"
    private val gymV2 = "#+title: Sample Log\n* Days\n** [2026-12-03 Thu]\n*** project: sample task  :python:project:\n:LOGBOOK:\nCLOCK: [2026-12-03 Thu 09:00]--[2026-12-03 Thu 09:30] =>  0:24\n:END:\n"

    @Test
    fun aServerEditLandsOnAnEstablishedInstall() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch()
        val state = SyncState.open(dir)
        // Established install: the watermark is well past bootstrap, and the
        // note is held at generation 27, exactly as the server had it.
        state.setLastSeq("26700-g1AAAA")
        val file = File(dir, gymPath).apply { writeText(gymV1) }
        state.put(gymPath, "gym-id", "27-aaaa", sha256Hex(gymV1), gymV1)
        // The computer's edit is generation 28 on the server.
        val doc = liveDoc("gym-id", gymPath, gymV2, "28-bbbb")
        fake.docs["gym-id"] = doc
        fake.changes = JSONArray().put(changeResult(doc, "26701-g1AAAA"))

        val sync = CouchSync(
            CouchClient("http://couch.test", "notes", "u", "p", "test", fake.client()),
            dir, state, MergePolicy.markers,
        )
        val landed = ArrayList<String>()
        val viewer = scope.launch(Dispatchers.Unconfined) { sync.remoteFileChanges.collect { landed += it } }
        try {
            assertTrue(sync.pullOnce())
            assertEquals("the server's edit is on disk", gymV2, file.readText())
            assertEquals("state follows the server's rev", "28-bbbb", state[gymPath]!!.rev)
            awaitCond { landed.isNotEmpty() }
            assertEquals("the open view is told", listOf(gymPath), landed)
        } finally {
            viewer.cancel()
            sync.stop()
        }
    }

    @Test
    fun aBatchOfServerEditsAllLand() = runBlocking {
        val dir = tmp.newFolder("notes")
        val fake = FakeCouch()
        val state = SyncState.open(dir)
        state.setLastSeq("26700-g1AAAA")
        val pathA = "a.org"
        val pathB = "dn/200101.org"
        val a1 = "* A\nold a\n"
        val a2 = "* A\nnew a\n"
        val b1 = "* Daily\nold daily\n"
        val b2 = "* Daily\nnew daily\n"
        File(dir, pathA).writeText(a1)
        File(dir, pathB).apply { parentFile!!.mkdirs(); writeText(b1) }
        state.put(pathA, "a-id", "9-aaaa", sha256Hex(a1), a1)
        state.put(pathB, "b-id", "3-cccc", sha256Hex(b1), b1)
        val docA = liveDoc("a-id", pathA, a2, "10-bbbb")
        val docB = liveDoc("b-id", pathB, b2, "4-dddd")
        fake.docs["a-id"] = docA
        fake.docs["b-id"] = docB
        fake.changes = JSONArray()
            .put(changeResult(docA, "26701-g1AAAA"))
            .put(changeResult(docB, "26702-g1AAAA"))
        fake.lastSeq = "26702-g1AAAA"

        val sync = CouchSync(
            CouchClient("http://couch.test", "notes", "u", "p", "test", fake.client()),
            dir, state, MergePolicy.markers,
        )
        try {
            assertTrue(sync.pullOnce())
            assertEquals(a2, File(dir, pathA).readText())
            assertEquals(b2, File(dir, pathB).readText())
            assertEquals("10-bbbb", state[pathA]!!.rev)
            assertEquals("4-dddd", state[pathB]!!.rev)
        } finally {
            sync.stop()
        }
    }
}
