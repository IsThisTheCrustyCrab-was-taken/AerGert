package de.seemoo.at_tracking_detection.notifications

import de.seemoo.at_tracking_detection.capture.upload.CaptureUploadClient
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ServerMessagesTest {

    // ── parsePage ──

    @Test
    fun parsesMessagesCursorAndMore() {
        val page = ServerMessages.parsePage(
            """{"messages":[{"id":41,"title":"Welcome","body":"Line 1\nLine 2","showAt":1},
               {"id":43,"body":"No title","showAt":2}],"cursor":"2.43","more":true}"""
        )
        assertEquals(
            listOf(ServerMessage(41, "Welcome", "Line 1\nLine 2"), ServerMessage(43, null, "No title")),
            page.messages,
        )
        assertEquals("2.43", page.cursor)
        assertTrue(page.more)
    }

    @Test
    fun skipsEntriesWithoutValidIdOrBody() {
        val page = ServerMessages.parsePage(
            """{"messages":[{"body":"no id"},{"id":0,"body":"zero"},{"id":2147483648,"body":"too big"},
               {"id":"7","body":"string id"},{"id":8,"body":""},{"id":9},{"id":10,"title":" ","body":"ok"},"junk"],
               "cursor":"c"}"""
        )
        assertEquals(listOf(ServerMessage(10, null, "ok")), page.messages)
        assertFalse(page.more)
    }

    @Test
    fun emptyPageKeepsNullCursor() {
        val page = ServerMessages.parsePage("""{"messages":[],"cursor":null,"more":false}""")
        assertTrue(page.messages.isEmpty())
        assertNull(page.cursor)
    }

    @Test(expected = RuntimeException::class)
    fun rejectsNonObject() {
        ServerMessages.parsePage("[]")
    }

    // ── deliver ──

    private class Fake(vararg answers: String?) {
        val queue = ArrayDeque(answers.toList())
        val asked = mutableListOf<String?>()
        val shown = mutableListOf<Int>()
        val saved = mutableListOf<String?>()
        val events = mutableListOf<String>()

        fun run(cursor: String?) = ServerMessages.deliver(
            cursor = cursor,
            fetch = { asked += it; queue.removeFirstOrNull() },
            show = { shown += it.id; events += "show ${it.id}" },
            saveCursor = { saved += it; events += "save $it" },
        )
    }

    private fun page(cursor: String?, more: Boolean, vararg ids: Int) =
        """{"messages":[${ids.joinToString(",") { """{"id":$it,"body":"m$it"}""" }}],"cursor":${cursor?.let { "\"$it\"" }},"more":$more}"""

    @Test
    fun showsThenSavesCursor() {
        val fake = Fake(page("c2", false, 1, 2))
        fake.run(null)
        assertEquals(listOf<String?>(null), fake.asked)
        assertEquals(listOf("show 1", "show 2", "save c2"), fake.events)
    }

    @Test
    fun followsMoreWithNewCursor() {
        val fake = Fake(page("c2", true, 1, 2), page("c3", false, 3))
        fake.run("c0")
        assertEquals(listOf("c0", "c2"), fake.asked)
        assertEquals(listOf(1, 2, 3), fake.shown)
        assertEquals(listOf("c2", "c3"), fake.saved)
    }

    @Test
    fun failedRequestKeepsCursor() {
        val fake = Fake(page("c2", true, 1), null)
        fake.run("c0")
        assertEquals(listOf(1), fake.shown)
        assertEquals(listOf("c2"), fake.saved)
    }

    @Test
    fun unreadableAnswerShowsNothing() {
        val fake = Fake("<html>")
        fake.run("c0")
        assertTrue(fake.shown.isEmpty())
        assertTrue(fake.saved.isEmpty())
    }

    @Test
    fun unchangedCursorStopsEvenWithMore() {
        // A broken server repeating itself must not make the app loop or show the same page again and again.
        val fake = Fake(page("c0", true, 1), page("c0", true, 1))
        fake.run("c0")
        assertEquals(1, fake.asked.size)
        assertTrue(fake.saved.isEmpty())
    }

    @Test
    fun missingCursorKeepsOurs() {
        val fake = Fake(page(null, true, 1))
        fake.run("c0")
        assertEquals(listOf(1), fake.shown)
        assertTrue(fake.saved.isEmpty())
    }

    @Test
    fun stopsAfterPageLimit() {
        val fake = Fake(*Array(20) { page("c$it", true, it + 1) })
        fake.run(null)
        assertEquals(10, fake.asked.size)
    }

    // ── CaptureUploadClient.messages ──

    private fun client(handler: (Request) -> Response): Pair<CaptureUploadClient, MutableList<Request>> {
        val requests = mutableListOf<Request>()
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            requests += chain.request()
            handler(chain.request())
        }).build()
        return CaptureUploadClient("https://capture.example/base/", "secret", http) to requests
    }

    private fun respond(request: Request, code: Int, body: String) = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(code).message("x")
        .body(body.toResponseBody("application/json".toMediaType())).build()

    @Test
    fun requestsWithEncodedAfterAndToken() {
        val (client, requests) = client { respond(it, 200, "{}") }
        assertEquals("{}", client.messages("dev-1", "17654.43 &x"))
        val request = requests.single()
        assertEquals("/base/v1/devices/dev-1/messages", request.url.encodedPath)
        assertEquals("17654.43 &x", request.url.queryParameter("after"))
        assertEquals("Bearer secret", request.header("Authorization"))
    }

    @Test
    fun omitsAfterOnFirstRequest() {
        val (client, requests) = client { respond(it, 200, "{}") }
        client.messages("dev-1", null)
        assertNull(requests.single().url.query)
    }

    @Test
    fun errorsGiveNull() {
        assertNull(client { respond(it, 500, "boom") }.first.messages("dev-1", null))
        assertNull(client { throw IOException("offline") }.first.messages("dev-1", null))
    }
}
