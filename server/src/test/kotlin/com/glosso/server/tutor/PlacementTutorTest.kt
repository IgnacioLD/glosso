package com.glosso.server.tutor

import com.glosso.server.module
import com.glosso.server.tts.HttpTransport
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.time.LocalDate
import java.util.Collections
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlacementTutorTest {

    @Test
    fun `limits count per install, per ip and per day`() {
        var day = LocalDate.of(2026, 12, 20)
        val limits = PlacementLimits(perInstall = 2, perIp = 3, global = 4) { day }
        assertNull(limits.take("a", "ip1"))
        assertNull(limits.take("a", "ip1"))
        assertEquals("install_limit", limits.take("a", "ip1"))
        assertNull(limits.take("b", "ip1"))
        assertEquals("ip_limit", limits.take("c", "ip1"), "a fourth install from the same address")
        assertNull(limits.take("c", "ip2"))
        assertEquals("daily_cap", limits.take("d", "ip3"))
        assertEquals("daily_cap", limits.refusal("d", "ip3"), "asking does not count")
        day = day.plusDays(1)
        assertNull(limits.take("a", "ip1"), "a new day starts every budget again")
    }

    @Test
    fun `the prompt names the start level and how much the test is worth`() {
        val b1 = placementPrompt("B1", skipped = 1, asked = 12)
        assertTrue("placed the learner at B1" in b1, b1)
        assertTrue("to 1 of its 12 questions" in b1)
        assertFalse("{{" in b1)
        assertFalse(Char(0x2014) in b1, "no em dash")
        assertTrue("says little" in placementPrompt("A1", skipped = 6, asked = 12), "half skipped: the test is unreliable")
        assertFalse("says little" in placementPrompt("A1", skipped = 5, asked = 12))
        assertTrue("every question" in placementPrompt("C1"))
        assertTrue("LEVEL: " in b1, "the tutor states its level in a fixed form")
    }

    @Test
    fun `a session is opened on the English agent with the placement prompt`() {
        val sent = mutableListOf<HttpTransport.Request>()
        val transport = object : HttpTransport {
            override fun send(request: HttpTransport.Request): HttpTransport.Response {
                sent += request
                return when {
                    request.url.contains("/v1/agents?") -> HttpTransport.Response(
                        200,
                        body = """{"data":[{"id":"ag_x","name":"Other"},{"id":"ag_en","name":"Glosso Tutor EN"}],"has_more":false}""".toByteArray(),
                    )
                    else -> HttpTransport.Response(200, body = """{"url":"wss://x/ws","token":"tok","call_id":"c1"}""".toByteArray())
                }
            }
        }
        val tutor = PlacementTutor("key", PlacementLimits(2, 6, 50), CoroutineScope(Dispatchers.Default + SupervisorJob()), transport)
        val session = tutor.start("A2")
        assertEquals(PlacementSession("wss://x/ws", "tok", "2026-08-14", 240), session)
        val create = sent.last()
        assertEquals("https://api.cartesia.ai/v1/agents/websocket/ag_en/sessions", create.url)
        assertEquals("key", create.headers["X-API-Key"])
        val overrides = Json.parseToJsonElement(create.body!!.decodeToString()).jsonObject.getValue("config_overrides").jsonObject
        assertTrue("placed the learner at A2" in overrides.getValue("instructions").jsonPrimitive.content)
        tutor.start("B1")
        assertEquals(3, sent.size, "the agent id is looked up once")
    }

    /** A Cartesia that answers the call's status from [statuses] in turn, and whose audio is gone once deleted [deletesNeeded] times. */
    private class FakeCalls(
        private val statuses: List<String>,
        private val deletesNeeded: Int = 1,
        /** Audio checks that answer 404 before the recording is written. */
        private var recordingLate: Int = 0,
    ) : HttpTransport {
        val sent = Collections.synchronizedList(mutableListOf<String>())
        private var polls = 0
        private var deletes = 0
        override fun send(request: HttpTransport.Request): HttpTransport.Response {
            sent += "${request.method} ${request.url.removePrefix("https://api.cartesia.ai")}"
            return when {
                request.method == "GET" && request.url.endsWith("/audio") ->
                    HttpTransport.Response(if (recordingLate-- > 0 || deletes >= deletesNeeded) 404 else 200)
                request.method == "GET" -> HttpTransport.Response(
                    200,
                    body = """{"status":"${statuses[minOf(polls++, statuses.lastIndex)]}"}""".toByteArray(),
                )
                request.method == "DELETE" -> HttpTransport.Response(200).also { deletes++ }
                else -> HttpTransport.Response(200)
            }
        }
    }

    private fun tutor(calls: FakeCalls, maxSeconds: Int = 240) = PlacementTutor(
        "key", PlacementLimits(2, 6, 50), CoroutineScope(Dispatchers.Default + SupervisorJob()), calls,
        maxSeconds = maxSeconds, timing = CleanupTiming(pollMs = 1, settleMs = 1, recordingWaitMs = 200, deleteAttempts = 3, giveUpMs = 5_000),
    )

    @Test
    fun `a call is deleted at Cartesia once it has ended`() = runBlocking {
        val calls = FakeCalls(listOf("started", "started", "completed"))
        tutor(calls).endAndForget("ac_1")
        assertEquals(3, calls.sent.count { it == "GET /agents/calls/ac_1" }, "it waits for the end")
        assertFalse(calls.sent.any { "cancel" in it }, "an ended call is not cancelled")
        assertEquals(
            listOf("GET /agents/calls/ac_1/audio", "DELETE /agents/calls/ac_1", "GET /agents/calls/ac_1/audio"),
            calls.sent.takeLast(3),
            "the recording is there before the deletion and gone after it",
        )
    }

    @Test
    fun `the deletion waits for the recording to be written`() = runBlocking {
        val calls = FakeCalls(listOf("completed"), recordingLate = 3)
        tutor(calls).endAndForget("ac_4")
        val firstDelete = calls.sent.indexOf("DELETE /agents/calls/ac_4")
        assertEquals(4, calls.sent.subList(0, firstDelete).count { it.endsWith("/audio") }, "three 404s, then the recording")
    }

    @Test
    fun `a recording that shows up after the deletion is deleted again`() = runBlocking {
        val calls = FakeCalls(listOf("completed"), deletesNeeded = 2)
        tutor(calls).endAndForget("ac_2")
        assertEquals(2, calls.sent.count { it == "DELETE /agents/calls/ac_2" })
    }

    @Test
    fun `a call past the hard limit is cancelled, then deleted`() = runBlocking {
        val calls = FakeCalls(listOf("started", "started", "completed"))
        tutor(calls, maxSeconds = -PlacementTutor.CONNECT_GRACE_SECONDS).endAndForget("ac_3")
        assertEquals(1, calls.sent.count { it == "POST /agents/calls/ac_3/cancel" })
        assertTrue(calls.sent.indexOf("POST /agents/calls/ac_3/cancel") < calls.sent.indexOf("DELETE /agents/calls/ac_3"))
    }

    @Test
    fun `the tutor is on only when switched on and given a key`() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        assertNull(PlacementTutor.fromEnv(scope) { mapOf("CARTESIA_API_KEY" to "k")[it] }, "the TTS key alone")
        assertNull(PlacementTutor.fromEnv(scope) { mapOf("GLOSSO_TUTOR_PLACEMENT" to "1")[it] })
        assertTrue(PlacementTutor.fromEnv(scope) { mapOf("GLOSSO_TUTOR_PLACEMENT" to "1", "CARTESIA_API_KEY" to "k")[it] } != null)
    }

    private val assets = Files.createTempDirectory("glosso-tutor-assets").toFile()

    @Test
    fun `without a Cartesia key the placement routes answer 503`() = testApplication {
        application { module(assets, adminToken = null, analytics = null) }
        assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/v1/tutor/placement").status)
        val post = client.post("/v1/tutor/placement") {
            header("X-Device-Id", "d1")
            contentType(ContentType.Application.Json)
            setBody("""{"level":"B1"}""")
        }
        assertEquals(HttpStatusCode.ServiceUnavailable, post.status)
    }

    @Test
    fun `the routes need the client key, an install id, a level and a place in the budget`() = testApplication {
        val transport = object : HttpTransport {
            override fun send(request: HttpTransport.Request) = HttpTransport.Response(
                200,
                body = (if ("/v1/agents?" in request.url) """{"data":[{"id":"ag","name":"Glosso Tutor EN"}]}"""
                else """{"url":"wss://x","token":"t"}""").toByteArray(),
            )
        }
        val tutor = PlacementTutor("key", PlacementLimits(1, 6, 50), CoroutineScope(Dispatchers.Default + SupervisorJob()), transport)
        application { module(assets, adminToken = null, analytics = null, apiKey = "app", tutor = tutor) }
        suspend fun post(level: String, device: String? = "d1", key: String? = "app") = client.post("/v1/tutor/placement") {
            device?.let { header("X-Device-Id", it) }
            key?.let { header("X-Api-Key", it) }
            contentType(ContentType.Application.Json)
            setBody("""{"level":"$level"}""")
        }
        suspend fun available() = client.get("/v1/tutor/placement") {
            header("X-Device-Id", "d1")
            header("X-Api-Key", "app")
        }.bodyAsText()

        assertEquals(HttpStatusCode.Unauthorized, post("B1", key = null).status)
        assertEquals(HttpStatusCode.BadRequest, post("B1", device = null).status)
        assertEquals(HttpStatusCode.BadRequest, post("C2").status)
        val skippedMore = client.post("/v1/tutor/placement") {
            header("X-Device-Id", "d1")
            header("X-Api-Key", "app")
            contentType(ContentType.Application.Json)
            setBody("""{"level":"B1","skipped":13,"asked":12}""")
        }
        assertEquals(HttpStatusCode.BadRequest, skippedMore.status)
        assertTrue("true" in available())
        val ok = post("B1")
        assertEquals(HttpStatusCode.OK, ok.status)
        assertTrue(""""max_seconds"""" in ok.bodyAsText() && """"cartesia_version"""" in ok.bodyAsText(), ok.bodyAsText())
        assertTrue("false" in available(), "the install used its call of the day")
        assertEquals(HttpStatusCode.TooManyRequests, post("B1").status)
    }
}
