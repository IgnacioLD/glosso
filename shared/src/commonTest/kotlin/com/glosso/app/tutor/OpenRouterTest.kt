package com.glosso.app.tutor

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpenRouterTest {

    private val prompt = TutorJson.decodeFromString<TutorPrompt>(PROMPT)
    private val history = listOf(TutorLine("tutor", "Hi! What's your name?"), TutorLine("learner", "I Ana"), TutorLine("tutor", "Nice to meet you!"))

    private fun JsonObject.messages(): List<Pair<String, String>> = (this["messages"] as JsonArray).map {
        val message = it as JsonObject
        (message["role"] as JsonPrimitive).content to (message["content"] as JsonPrimitive).content
    }

    /** A chat completion whose message says [content]. */
    private fun completion(content: String): String = buildJsonObject {
        putJsonArray("choices") { addJsonObject { putJsonObject("message") { put("content", content) } } }
    }.toString()

    @Test
    fun theFirstTurnIsTheSystemPromptAndTheOpeningCue() {
        val request = ownKeyRequest("some/model", prompt, emptyList(), "")
        assertEquals(listOf("system" to "You are Nina.", "user" to "(Start the scene.)"), request.messages())
        assertEquals("some/model", (request["model"] as JsonPrimitive).content)
        assertEquals("300", (request["max_tokens"] as JsonPrimitive).content)
    }

    @Test
    fun theTutorsLinesGoBackInTheShapeItAnswersIn() {
        val messages = ownKeyRequest("m", prompt, history.take(2), "I from Spain").messages()
        assertEquals("assistant" to """{"reply":"Hi! What's your name?"}""", messages[1])
        assertEquals("user" to "I Ana", messages[2])
        assertEquals("user" to "I from Spain", messages.last())
    }

    @Test
    fun theLastTurnAddsTheClosingCue() {
        // maxTurns is 3 and the tutor has spoken twice: this is its last turn.
        assertEquals("system" to "This is your last turn.", ownKeyRequest("m", prompt, history, "Bye").messages().last())
        assertEquals("user", ownKeyRequest("m", prompt, history.take(2), "Bye").messages().last().first)
    }

    @Test
    fun onlyTheNewestLinesTravelAndProvidersMayNotKeepThem() {
        val long = List(40) { TutorLine(if (it % 2 == 0) "tutor" else "learner", "line $it") }
        val request = ownKeyRequest("m", prompt.copy(maxTurns = 99), long, "more")
        assertEquals(1 + 16 + 1, request.messages().size)
        assertEquals("deny", ((request["provider"] as JsonObject)["data_collection"] as JsonPrimitive).content)
        assertEquals("false", ((request["reasoning"] as JsonObject)["enabled"] as JsonPrimitive).content)
    }

    @Test
    fun theAnswerIsReadFromInsideACodeFence() {
        val body = completion("```json\n{\"reply\": \"Where are you from?\", \"correction\": \"Se dice 'I am Ana'.\", \"done\": false}\n```")
        val turn = parseOwnKeyTurn(body, prompt, history.take(1), "I Ana")!!
        assertEquals("Where are you from?", turn.reply)
        assertEquals("Se dice 'I am Ana'.", turn.correction)
        assertFalse(turn.done)
        assertEquals(2, turn.turn)
        assertNull(turn.allowance, "an own-key turn has no allowance of ours")
    }

    @Test
    fun missingKeysAreNullAndAnAnswerWithoutAReplyIsAFailedTurn() {
        assertNull(parseOwnKeyTurn(completion("""{"reply": "Hello!"}"""), prompt, emptyList(), "")?.correction)
        assertNull(parseOwnKeyTurn(completion("""{"correction": "x"}"""), prompt, emptyList(), "hi"))
        assertNull(parseOwnKeyTurn(completion("I am just a model."), prompt, emptyList(), "hi"))
        assertNull(parseOwnKeyTurn("<html>", prompt, emptyList(), "hi"))
        assertNull(parseOwnKeyTurn(completion("""{"reply": "Hi", "correction": "null"}"""), prompt, history.take(1), "hi")?.correction)
    }

    @Test
    fun theOpeningTurnShowsNoCorrectionAndTheLastTurnEndsTheMission() {
        val opening = parseOwnKeyTurn(completion("""{"reply": "Hi!", "correction": "nothing to correct"}"""), prompt, emptyList(), "")!!
        assertNull(opening.correction)
        val last = parseOwnKeyTurn(completion("""{"reply": "Bye!", "done": false, "did_well": "Bien.", "work_on": "Los verbos.", "passed": true}"""), prompt, history, "Bye")!!
        assertTrue(last.done)
        assertEquals(true, last.passed)
        assertEquals("Bien.", last.didWell)
        assertEquals("Los verbos.", last.workOn)
    }

    @Test
    fun openRoutersRefusalsSayWhatTheLearnerCanDo() {
        assertEquals(TutorProblem.KEY_REJECTED, openRouterProblem(401))
        assertEquals(TutorProblem.NO_CREDIT, openRouterProblem(402))
        assertEquals(TutorProblem.SLOW_DOWN, openRouterProblem(429))
        assertEquals(TutorProblem.UNAVAILABLE, openRouterProblem(404))
        assertEquals(TutorProblem.UNAVAILABLE, openRouterProblem(500))
    }

    @Test
    fun theKeyGoesToOpenRouterOnlyAndNothingOfGlossoGoesWithIt() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val engine = MockEngine { request ->
            seen += request
            json(completion("""{"reply": "Hi!"}"""))
        }
        val answer = OpenRouter(engine).turn("sk-or-v1-secret", prompt, emptyList(), "")
        assertEquals("Hi!", assertIs<TutorAnswer.Ok<TutorTurn>>(answer).value.reply)
        val request = seen.single()
        assertEquals("https://openrouter.ai/api/v1/chat/completions", request.url.toString())
        assertEquals("Bearer sk-or-v1-secret", request.headers["Authorization"])
        assertNull(request.headers["X-Device-Id"])
        assertNull(request.headers["X-Api-Key"])
        assertFalse("sk-or-v1-secret" in (request.body as TextContent).text)
    }

    @Test
    fun aModelThatFailsGivesWayToTheNextButARejectedKeyStopsAtOnce() = runTest {
        var calls = 0
        val busy = MockEngine {
            calls++
            if (calls == 1) respondError(HttpStatusCode.NotFound) else json(completion("""{"reply": "Hi!"}"""))
        }
        assertIs<TutorAnswer.Ok<TutorTurn>>(OpenRouter(busy).turn("k", prompt, emptyList(), ""))
        assertEquals(2, calls)

        calls = 0
        val rejected = MockEngine {
            calls++
            respondError(HttpStatusCode.Unauthorized)
        }
        assertEquals(TutorAnswer.Refused(TutorProblem.KEY_REJECTED), OpenRouter(rejected).turn("k", prompt, emptyList(), ""))
        assertEquals(1, calls)
    }

    @Test
    fun aKeyIsRecognisedBeforeItIsKept() {
        assertTrue(looksLikeOpenRouterKey(" sk-or-v1-0123456789abcdef0123456789abcdef "))
        assertFalse(looksLikeOpenRouterKey("sk-proj-0123456789abcdef0123456789abcdef"))
        assertFalse(looksLikeOpenRouterKey("hello"))
    }

    @Test
    fun theSignInPageGetsTheChallengeNeverTheVerifier() {
        // The example of RFC 7636, appendix B.
        val url = signInUrl("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        assertTrue(url.startsWith("https://openrouter.ai/auth?code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256"), url)
        assertFalse("dBjftJeZ4CVP" in url)
        assertFalse("callback_url" in url, "without a callback OpenRouter shows the code to copy")
        val verifier = newSignInVerifier()
        assertEquals(64, verifier.length)
        assertTrue(verifier != newSignInVerifier())
    }

    @Test
    fun theCodeIsExchangedWithItsVerifierForAKey() = runTest {
        val seen = mutableListOf<HttpRequestData>()
        val engine = MockEngine { request ->
            seen += request
            json("""{"key":"sk-or-v1-fromsignin0123456789"}""")
        }
        assertEquals("sk-or-v1-fromsignin0123456789", OpenRouter(engine).exchange(" the-code ", "the-verifier"))
        assertEquals("https://openrouter.ai/api/v1/auth/keys", seen.single().url.toString())
        assertEquals("""{"code":"the-code","code_verifier":"the-verifier","code_challenge_method":"S256"}""", (seen.single().body as TextContent).text)
        assertNull(OpenRouter(MockEngine { respondError(HttpStatusCode.Forbidden) }).exchange("old", "v"))
    }
}
