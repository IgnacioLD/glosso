package com.glosso.app.api

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * A server restarting answers the proxy's HTML 502 for a few seconds. Content
 * reads used to fail on the first such answer (Ktor cannot decode HTML into a
 * lesson list), which showed up as `content_failed` with
 * NoTransformationFoundException; they are now retried.
 */
class ContentRetryTest {

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val html = headersOf(HttpHeaders.ContentType, "text/html")
    private val lessons = """[{"id":"en.lesson.a","title":"A"}]"""

    private fun api(vararg contentReplies: HttpStatusCode): Pair<GlossoApi, () -> Int> {
        var calls = 0
        val engine = MockEngine { request ->
            if (request.url.encodedPath.endsWith("/manifest")) return@MockEngine respond("""{"version":"1"}""", HttpStatusCode.OK, json)
            val status = contentReplies[calls++]
            if (status == HttpStatusCode.OK) respond(lessons, status, json)
            else respond("<html>Bad gateway</html>", status, html)
        }
        val scope = object : ContentScope {
            override val language = "en"
            override val accent = "en-GB"
            override val authoredAccent = "en-GB"
            override val uiLanguage = "en"
        }
        val api = GlossoApi({ "http://test" }, engine, null, AssetVersionStore.None, "", { null }, { false }, scope)
        return api to { calls }
    }

    @Test
    fun aGatewayErrorWhileTheServerRestartsIsRetried() = runTest {
        val (api, calls) = api(HttpStatusCode.BadGateway, HttpStatusCode.BadGateway, HttpStatusCode.OK)
        assertEquals("en.lesson.a", api.lessons().single().id)
        assertEquals(3, calls())
    }

    @Test
    fun aServerDownThroughEveryRetryStillFails() = runTest {
        val down = HttpStatusCode.BadGateway
        val (api, calls) = api(down, down, down)
        assertFailsWith<Exception> { api.lessons() }
        assertEquals(3, calls())
    }

    @Test
    fun aRequestThatGetsNoAnswerIsSentOnce() = runTest {
        var calls = 0
        val engine = MockEngine {
            calls++
            throw IllegalStateException("connection reset")
        }
        val scope = object : ContentScope {
            override val language = "en"
            override val accent = "en-GB"
            override val authoredAccent = "en-GB"
            override val uiLanguage = "en"
        }
        val api = GlossoApi({ "http://test" }, engine, null, AssetVersionStore.None, "", { null }, { false }, scope)

        // A post may have reached the server: sending it again could score or sign in twice.
        assertFailsWith<IllegalStateException> { api.syncPush(emptyMap()) }
        assertEquals(1, calls)
        // And no connection must show as offline at once, not after two more tries.
        assertFailsWith<IllegalStateException> { api.syncPull() }
        assertEquals(2, calls)
    }

    @Test
    fun aClientErrorIsNotRetried() = runTest {
        val (api, calls) = api(HttpStatusCode.NotFound)
        assertFailsWith<Exception> { api.lessons() }
        assertEquals(1, calls())
    }

    @Test
    fun onlyReadsAreRetried() {
        assertEquals(true, retriesRequest(HttpMethod.Get))
        assertEquals(false, retriesRequest(HttpMethod.Post))
    }
}
