package com.glosso.app.tutor

import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.encodeUtf8
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TutorApiTest {

    @Test
    fun statusCarriesTheGoalsTheClientKeyAndThePatronCode() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val api = glossoApi(seen) { json(STATUS) }
        val status = assertIs<TutorAnswer.Ok<TutorStatus>>(api.tutorStatus(goals = 1, patron = "GLOSSO-abc")).value
        assertEquals(23, status.allowance.remaining)
        assertEquals(2, status.cloudVoice?.voices?.size)
        val request = seen.single()
        assertEquals("http://glosso.test/v1/tutor?goals=1", request.url.toString())
        assertEquals("GLOSSO-abc", request.headers["X-Tutor-Patron"])
        assertEquals("client-key", request.headers["X-Api-Key"])
        assertEquals("device-1", request.headers["X-Device-Id"])
    }

    @Test
    fun aLearnerWithoutAPassSendsNoPatronHeader() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        glossoApi(seen) { json(STATUS) }.tutorStatus(0, null)
        assertNull(seen.single().headers["X-Tutor-Patron"])
    }

    @Test
    fun aServerOlderThanTheTutorIsAbsentAndIsAskedOnce() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val api = glossoApi(seen) { respondError(HttpStatusCode.NotFound) }
        assertEquals(TutorAnswer.Refused(TutorProblem.ABSENT), api.tutorStatus(0, null))
        assertEquals(1, seen.size)
    }

    @Test
    fun theTutorSwitchedOffIsNotRetriedLikeOtherReads() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val api = glossoApi(seen) { json("""{"error":"The tutor is not configured","code":"tutor_off"}""", HttpStatusCode.ServiceUnavailable) }
        assertEquals(TutorAnswer.Refused(TutorProblem.OFF), api.tutorStatus(0, null))
        assertEquals(1, seen.size, "a 503 is retried for content; here it is the answer")
    }

    @Test
    fun aRefusedTurnSaysWhyAndWhatIsLeft() = runTest {
        val api = glossoApi {
            json(
                """{"error":"No tutor turns left","code":"install_limit","allowance":{"limit":12,"remaining":0,"canEarn":24,"patron":false,"resetsAt":1797897600}}""",
                HttpStatusCode.TooManyRequests,
            )
        }
        val refused = assertIs<TutorAnswer.Refused>(api.tutorChat(TutorChatRequest("en", "es", "a1-u01"), null))
        assertEquals(TutorProblem.OUT_FOR_TODAY, refused.problem)
        assertEquals(24, refused.allowance?.canEarn)
    }

    @Test
    fun aTurnIsPostedAsTheContractWritesIt() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val api = glossoApi(seen) { json(turnJson("Nice to meet you!", correction = "Se dice I am Ana.")) }
        val request = TutorChatRequest("en", "es", "a1-u01", listOf(TutorLine("tutor", "Hi!")), "I Ana", goals = 2)
        val turn = assertIs<TutorAnswer.Ok<TutorTurn>>(api.tutorChat(request, null)).value
        assertEquals("Se dice I am Ana.", turn.correction)
        assertEquals(22, turn.allowance?.remaining)
        assertEquals("http://glosso.test/v1/tutor/chat", seen.single().url.toString())
        assertEquals(
            """{"course":"en","native":"es","unit":"a1-u01","history":[{"role":"tutor","text":"Hi!"}],"message":"I Ana","goals":2}""",
            (seen.single().body as TextContent).text,
        )
    }

    @Test
    fun aPageThatIsNotTheTutorsAnswerIsUnavailableNotACrash() = runTest {
        val api = glossoApi { respond("<html>Sign in to this network</html>", HttpStatusCode.OK) }
        assertEquals(TutorAnswer.Refused(TutorProblem.UNAVAILABLE), api.tutorChat(TutorChatRequest("en", "es", "a1-u01"), null))
    }

    @Test
    fun noConnectionIsOffline() = runTest {
        val api = glossoApi { throw RuntimeException("no route to host") }
        assertEquals(TutorAnswer.Refused(TutorProblem.OFFLINE), api.tutorStatus(0, null))
    }

    @Test
    fun aSpokenTurnComesAsAHeaderAndTheAudio() = runTest {
        val turn = """{"heard":"I from Spain","turn":${turnJson("Where in Spain?")},"voice":"hexgrad/kokoro-82m|bf_emma","voiceError":null,
            "cloudVoice":{"limit":20000,"remaining":19800,"resetsAt":1797897600}}"""
        // As the server writes it: base64url, no padding.
        val header = turn.encodeUtf8().base64Url().trimEnd('=')
        val api = glossoApi { respond(byteArrayOf(1, 2, 3), HttpStatusCode.OK, headersOf("X-Tutor-Turn" to listOf(header), HttpHeaders.ContentType to listOf("audio/mpeg"))) }
        val reply = assertIs<TutorAnswer.Ok<VoiceReply>>(api.tutorVoice(TutorVoiceRequest("en", "es", "a1-u01", audioBase64 = "UklGRg=="), null)).value
        assertEquals("I from Spain", reply.turn.heard)
        assertEquals("Where in Spain?", reply.turn.turn.reply)
        assertEquals(19800, reply.turn.cloudVoice.remaining)
        assertContentEquals(byteArrayOf(1, 2, 3), reply.audio)
    }

    @Test
    fun aPassIsRedeemedWithItsProductAndToken() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val api = glossoApi(seen) { json("""{"code":"GLOSSO-1-20270119-sig","lastDay":"2027-01-19"}""") }
        val redeemed = assertIs<TutorAnswer.Ok<PassRedeemed>>(api.redeemPass(com.glosso.app.PassPurchase("patron_month", "token-1"))).value
        assertEquals("2027-01-19", redeemed.lastDay)
        assertEquals("http://glosso.test/v1/tutor/patron/play", seen.single().url.toString())
        assertTrue("\"purchaseToken\":\"token-1\"" in (seen.single().body as TextContent).text)
    }
}
