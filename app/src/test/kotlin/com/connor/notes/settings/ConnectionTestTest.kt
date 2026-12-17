package com.connor.notes.settings

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.Base64
import kotlin.concurrent.thread

/** ConnectionTest against a one-shot fake HTTP server on localhost:
 *  the request line, auth header, and labeled payload go out as the
 *  real features send them, and the raw status and body come back. */
class ConnectionTestTest {

    private class FakeServer(status: Int, body: String) {
        val requests = mutableListOf<String>()
        private val socket = ServerSocket(0)
        val baseUrl: String get() = "http://127.0.0.1:${socket.localPort}"

        init {
            thread(isDaemon = true) {
                while (true) {
                    val conn = try {
                        socket.accept()
                    } catch (e: Exception) {
                        return@thread
                    }
                    conn.use {
                        val reader = BufferedReader(InputStreamReader(it.getInputStream()))
                        val sb = StringBuilder()
                        var contentLength = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            sb.append(line).append('\n')
                            if (line.lowercase().startsWith("content-length:")) {
                                contentLength = line.substringAfter(':').trim().toInt()
                            }
                        }
                        if (contentLength > 0) {
                            val buf = CharArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val n = reader.read(buf, read, contentLength - read)
                                if (n < 0) break
                                read += n
                            }
                            sb.append(buf, 0, read)
                        }
                        synchronized(requests) { requests.add(sb.toString()) }
                        val bytes = body.toByteArray()
                        val head = ("HTTP/1.1 $status X\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                            .toByteArray()
                        it.getOutputStream().write(head + bytes)
                        it.getOutputStream().flush()
                    }
                }
            }
        }

        fun lastRequest(): String = synchronized(requests) { requests.last() }
    }

    @Test
    fun couchGetsDatabaseInfoWithBasicAuthAndShowsRawBody() = runBlocking {
        val server = FakeServer(200, """{"db_name":"notes","doc_count":42}""")
        val result = ConnectionTest.couch(server.baseUrl, "notes", "alice", "s3cret")
        assertTrue(result, result.startsWith("OK: HTTP 200"))
        assertTrue(result, result.contains(""""doc_count":42"""))
        val req = server.lastRequest()
        assertTrue(req, req.startsWith("GET /notes "))
        val expected = "Basic " + Base64.getEncoder()
            .encodeToString("alice:s3cret".toByteArray())
        assertTrue(req, req.contains("Authorization: $expected"))
    }

    @Test
    fun couchWrongPasswordShowsRawError() = runBlocking {
        val server = FakeServer(401, """{"error":"unauthorized","reason":"Name or password is incorrect."}""")
        val result = ConnectionTest.couch(server.baseUrl, "notes", "alice", "wrong")
        assertTrue(result, result.startsWith("Failed: HTTP 401"))
        assertTrue(result, result.contains("Name or password is incorrect."))
    }

    @Test
    fun attachmentUploadPostsLabeledTestFileWithKeyHeader() = runBlocking {
        val server = FakeServer(200, "\"https://example.com/connection-test.txt\"")
        val result = ConnectionTest.attachmentUpload("${server.baseUrl}/upload", "key-123")
        assertTrue(result, result.startsWith("OK: HTTP 200"))
        val req = server.lastRequest()
        assertTrue(req, req.startsWith("POST /upload "))
        assertTrue(req, req.contains("x-api-key: key-123"))
        assertTrue(req, req.contains("connection-test.txt"))
        assertTrue(req, req.contains("E2E test: connection test file"))
    }

    @Test
    fun agentSendPostsLabeledTestMessageWithTokenHeader() = runBlocking {
        val server = FakeServer(403, """{"error":"bad token"}""")
        val result = ConnectionTest.agentSend("${server.baseUrl}/send", "token-123")
        assertTrue(result, result.startsWith("Failed: HTTP 403"))
        assertTrue(result, result.contains("bad token"))
        val req = server.lastRequest()
        assertTrue(req, req.startsWith("POST /send "))
        assertTrue(req, req.contains("x-agent-token: token-123"))
        assertTrue(req, req.contains("E2E test: connection test from Notes Settings"))
        assertTrue(req, req.contains("send_id"))
    }

    @Test
    fun blankFieldsSendNoRequestAndSaySo() = runBlocking {
        val result = ConnectionTest.couch("", "", "", "")
        assertTrue(result, result.startsWith("Failed:"))
        assertTrue(result, result.contains("server URL"))
        assertTrue(result, result.contains("No request was sent."))
    }

    @Test
    fun invalidUrlShowsRawExceptionInsteadOfThrowing() = runBlocking {
        // No scheme: OkHttp's Request.Builder.url throws
        // IllegalArgumentException before any request is made. The
        // probe must return it as the raw result, not throw.
        val result = ConnectionTest.couch("example.invalid", "notes", "alice", "s3cret")
        assertTrue(result, result.startsWith("Failed: java.lang.IllegalArgumentException"))
        val upload = ConnectionTest.attachmentUpload("not a url", "key-123")
        assertTrue(upload, upload.startsWith("Failed: java.lang.IllegalArgumentException"))
        val send = ConnectionTest.agentSend("not a url", "token-123")
        assertTrue(send, send.startsWith("Failed: java.lang.IllegalArgumentException"))
    }

    @Test
    fun unreachableServerShowsRawException() = runBlocking {
        // Port 1 on localhost refuses connections.
        val result = ConnectionTest.couch("http://127.0.0.1:1", "notes", "alice", "s3cret")
        assertTrue(result, result.startsWith("Failed: java.net.ConnectException"))
    }
}
