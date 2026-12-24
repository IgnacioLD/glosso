package com.glosso.app.tutor

import com.glosso.app.audio.AudioRecorder
import com.glosso.app.audio.Wav
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.encodeUtf8
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TutorSessionTest {

    private object NoMicrophone : AudioRecorder {
        override val amplitude = 0f
        override fun start() = error("no microphone in a test")
        override suspend fun stop(): ByteArray = ByteArray(0)
        override fun cancel() = Unit
    }

    private val spoken = mutableListOf<ByteArray>()

    /** These tests are written conversations unless one turns the voice on. */
    private fun freshTutorStore() = com.glosso.app.tutor.freshTutorStore().also { TutorStore.setVoiceOn(false) }

    private fun TestScope.session(
        seen: MutableList<HttpRequestData> = mutableListOf(),
        openRouter: MockEngine = MockEngine { error("OpenRouter must not be called") },
        goals: Int = 0,
        mic: AudioRecorder = NoMicrophone,
        server: io.ktor.client.engine.mock.MockRequestHandleScope.(HttpRequestData) -> io.ktor.client.request.HttpResponseData,
    ) = TutorSession(this, glossoApi(seen, server), OpenRouter(openRouter), mic, { goals }, { spoken += it }, { hushed++ })

    private var hushed = 0

    /** Hands back the next of [takes], each so many 16 kHz samples of a tone this loud (0 is silence). */
    private class Takes(vararg takes: Pair<Int, Float>) : AudioRecorder {
        private val left = takes.toMutableList()
        override val amplitude = 0f
        override fun start() = Unit
        override fun cancel() = Unit
        override suspend fun stop(): ByteArray {
            val (samples, loudness) = left.removeAt(0)
            val tone = ShortArray(samples) { (loudness * 32767 * kotlin.math.sin(it * 0.2)).toInt().toShort() }
            return Wav.pcm16Mono(Wav.bytesOf(tone))
        }
    }

    private fun HttpRequestData.path() = url.encodedPath

    /** Waits for the session to come to rest: the mock server answers on its own threads, outside the test's clock. */
    private suspend fun TutorSession.settled(lines: Int = 0): TutorUi = ui.first {
        it.stage != TutorStage.CHECKING && !it.chat.waiting && it.chat.lines.size >= lines &&
            (it.stage == TutorStage.RECORDED || it.chat.lines.isNotEmpty() || it.chat.problem != null)
    }

    @Test
    fun aServerWithoutATutorKeepsTheRecordedMissionAndSaysNothingNew() = runTest {
        freshTutorStore()
        val session = session { respondError(HttpStatusCode.NotFound) }
        session.open("en", "es", "a1-u01")
        assertEquals(TutorStage.CHECKING, session.ui.value.stage)
        session.settled()
        assertEquals(TutorStage.RECORDED, session.ui.value.stage)
        assertNull(session.ui.value.rest, "nothing but the old note")
        assertFalse(TutorStore.settings.value.known, "no tutor settings on a server that has no tutor")
    }

    @Test
    fun theTutorSwitchedOffAlsoKeepsTheRecordedMission() = runTest {
        freshTutorStore()
        val session = session { json("""{"error":"off","code":"tutor_off"}""", HttpStatusCode.ServiceUnavailable) }
        session.open("en", "es", "a1-u01")
        session.settled()
        assertEquals(TutorStage.RECORDED, session.ui.value.stage)
        assertNull(session.ui.value.rest)
        assertTrue(TutorStore.settings.value.known, "the server has a tutor: the learner's own key can still use its prompt")
        assertFalse(TutorStore.settings.value.on, "and the step does not promise a conversation")
    }

    @Test
    fun theTutorOpensTheSceneAndAnswersEachLine() = runTest {
        freshTutorStore()
        val seen = mutableListOf<HttpRequestData>()
        val session = session(seen, goals = 1) { request ->
            when {
                request.path() == "/v1/tutor" -> json(STATUS)
                seen.count { it.path() == "/v1/tutor/chat" } == 1 -> json(turnJson("Hi! What's your name?"))
                else -> json(turnJson("Nice to meet you, Ana!", correction = "Se dice I am Ana.", remaining = 21))
            }
        }
        session.open("en", "es", "a1-u01")
        session.settled()
        assertEquals(TutorStage.CHAT, session.ui.value.stage)
        assertEquals(listOf(ChatLine(true, "Hi! What's your name?")), session.ui.value.chat.lines)
        assertTrue("goals=1" in seen.first().url.toString())
        assertTrue("\"history\":[],\"message\":\"\",\"goals\":1" in (seen[1].body as TextContent).text, "an empty message with an empty history opens the scene")

        session.type("I Ana")
        session.send()
        val ui = session.settled(lines = 3)
        assertEquals(ChatLine(false, "I Ana", "Se dice I am Ana."), ui.chat.lines[1])
        assertEquals(21, ui.allowance?.remaining)
        assertTrue("\"history\":[{\"role\":\"tutor\",\"text\":\"Hi! What's your name?\"}],\"message\":\"I Ana\"" in (seen[2].body as TextContent).text)
    }

    @Test
    fun noTurnsLeftAtTheDoorIsTheCalmCardOverTheRecordedMission() = runTest {
        freshTutorStore()
        val seen = mutableListOf<HttpRequestData>()
        val session = session(seen) { json(STATUS.replace("\"remaining\":23", "\"remaining\":0")) }
        session.open("en", "es", "a1-u01")
        session.settled()
        assertEquals(TutorStage.RECORDED, session.ui.value.stage)
        assertEquals(TutorProblem.OUT_FOR_TODAY, session.ui.value.rest)
        assertEquals(12, session.ui.value.allowance?.canEarn)
        assertEquals(1, seen.size, "no turn is asked for when none is left")
    }

    @Test
    fun runningOutMidConversationKeepsTheConversationAndTheLine() = runTest {
        freshTutorStore()
        var turns = 0
        val session = session { request ->
            when {
                request.path() == "/v1/tutor" -> json(STATUS)
                turns++ == 0 -> json(turnJson("Hi!"))
                else -> json(
                    """{"error":"x","code":"install_limit","allowance":{"limit":12,"remaining":0,"canEarn":24,"patron":false,"resetsAt":1797897600}}""",
                    HttpStatusCode.TooManyRequests,
                )
            }
        }
        session.open("en", "es", "a1-u01")
        session.settled()
        session.type("I am Ana")
        session.send()
        val ui = session.ui.first { it.chat.problem != null }
        assertEquals(TutorStage.CHAT, ui.stage)
        assertEquals(1, ui.chat.lines.size)
        assertEquals("I am Ana", ui.chat.draft)
        assertEquals(TutorProblem.OUT_FOR_TODAY, ui.chat.problem)
        assertEquals(24, ui.allowance?.canEarn)
    }

    @Test
    fun anOpeningThatFailsForAMomentCanBeAskedAgain() = runTest {
        freshTutorStore()
        var turns = 0
        val session = session { request ->
            when {
                request.path() == "/v1/tutor" -> json(STATUS)
                turns++ == 0 -> json("""{"error":"x","code":"tutor_unavailable"}""", HttpStatusCode.BadGateway)
                else -> json(turnJson("Hi!"))
            }
        }
        session.open("en", "es", "a1-u01")
        session.settled()
        assertEquals(TutorStage.CHAT, session.ui.value.stage)
        assertEquals(TutorProblem.UNAVAILABLE, session.ui.value.chat.problem)
        session.send()
        session.settled(lines = 1)
        assertEquals("Hi!", session.ui.value.chat.lines.single().text)
    }

    @Test
    fun withTheLearnersOwnKeyTheConversationNeverPassesThroughGlosso() = runTest {
        freshTutorStore()
        TutorStore.saveOwnKey("sk-or-v1-0123456789abcdef")
        val glosso = mutableListOf<HttpRequestData>()
        val direct = mutableListOf<HttpRequestData>()
        val openRouter = MockEngine { request ->
            direct += request
            json("""{"choices":[{"message":{"content":"{\"reply\": \"Hi! I'm Nina.\"}"}}]}""")
        }
        val session = session(glosso, openRouter) { request ->
            if (request.path() == "/v1/tutor/prompt") json(PROMPT) else error("only the prompt is asked of Glosso, not ${request.url}")
        }
        session.open("en", "es", "a1-u01")
        session.settled()
        val ui = session.ui.value
        assertTrue(ui.ownKey)
        assertNull(ui.allowance, "no daily limit of ours")
        assertEquals("Hi! I'm Nina.", ui.chat.lines.single().text)
        assertEquals("http://glosso.test/v1/tutor/prompt?course=en&native=es&unit=a1-u01", glosso.single().url.toString())
        assertTrue(glosso.none { r -> r.headers.entries().any { (_, values) -> values.any { "sk-or" in it } } }, "the key never goes to Glosso")
        assertEquals("Bearer sk-or-v1-0123456789abcdef", direct.single().headers["Authorization"])
    }

    @Test
    fun aKeyOpenRouterRefusesIsSaidAtTheDoor() = runTest {
        freshTutorStore()
        TutorStore.saveOwnKey("sk-or-v1-0123456789abcdef")
        val session = session(openRouter = MockEngine { respondError(HttpStatusCode.Unauthorized) }) { json(PROMPT) }
        session.open("en", "es", "a1-u01")
        session.settled()
        assertEquals(TutorStage.RECORDED, session.ui.value.stage)
        assertEquals(TutorProblem.KEY_REJECTED, session.ui.value.rest)
    }

    private fun voiceTurn(voiceError: String?, voiceLeft: Int = 19_000) =
        """{"heard":"","turn":${turnJson("Hi! What's your name?")},"voice":${if (voiceError == null) "\"v\"" else "null"},"voiceError":${voiceError?.let { "\"$it\"" }},"cloudVoice":{"limit":20000,"remaining":$voiceLeft,"resetsAt":1797897600}}"""
            .oneLine().encodeToByteArray()

    @Test
    fun nothingIsAskedOfTheTutorUntilTheLearnerChoosesToTalkOrWrite() = runTest {
        com.glosso.app.tutor.freshTutorStore()
        val seen = mutableListOf<HttpRequestData>()
        val session = session(seen) { request -> if (request.path() == "/v1/tutor") json(STATUS) else json(turnJson("Hi!")) }
        session.open("en", "es", "a1-u01")
        session.ui.first { it.stage == TutorStage.CHOICE }
        assertEquals(listOf("/v1/tutor"), seen.map { it.path() }, "no turn before the choice")
        session.choose(aloud = false)
        session.settled(lines = 1)
        assertEquals("/v1/tutor/chat", seen.last().path())
        assertFalse(session.ui.value.talking)
        assertTrue(TutorStore.settings.value.voiceAsked, "and it is not asked again")
    }

    @Test
    fun aReportCarriesOnlyTheTextItsUnitAndTheReason() = runTest {
        freshTutorStore()
        val seen = mutableListOf<HttpRequestData>()
        var up = true
        val session = session(seen) { request ->
            when (request.path()) {
                "/v1/tutor" -> json(STATUS)
                "/v1/tutor/report" -> if (up) respond("", HttpStatusCode.Accepted) else respondError(HttpStatusCode.ServiceUnavailable)
                else -> json(turnJson("Hi!"))
            }
        }
        session.open("en", "es", "a1-u01")
        session.settled(lines = 1)
        assertTrue(session.report("Hi!", ReportReason.WRONG))
        assertEquals("""{"course":"en","unit":"a1-u01","text":"Hi!","reason":"wrong"}""", (seen.last().body as TextContent).text)
        up = false
        assertFalse(session.report("Hi!", ReportReason.OTHER), "a report that did not arrive is not thanked for")
    }

    @Test
    fun withTheVoiceOnTheTutorOpensAloud() = runTest {
        freshTutorStore()
        TutorStore.setVoiceOn(true)
        TutorStore.setVoice("hexgrad/kokoro-82m|bf_emma")
        val seen = mutableListOf<HttpRequestData>()
        val session = session(seen) { request ->
            if (request.path() == "/v1/tutor") {
                json(STATUS)
            } else {
                respond(voiceTurn(null) + byteArrayOf(7, 7), HttpStatusCode.OK)
            }
        }
        session.open("en", "es", "a1-u01")
        session.settled()
        val ui = session.ui.first { !it.speaking }
        assertEquals("/v1/tutor/voice", seen[1].path())
        assertTrue("\"audioBase64\":\"\"" in (seen[1].body as TextContent).text)
        assertTrue("\"voice\":\"hexgrad/kokoro-82m|bf_emma\"" in (seen[1].body as TextContent).text)
        assertEquals("Hi! What's your name?", ui.chat.lines.single().text)
        assertTrue(ui.talking)
        assertNull(ui.voiceNote)
        assertEquals(19_000, ui.cloudVoice?.allowance?.remaining)
        assertEquals(listOf(7.toByte(), 7.toByte()), spoken.single().toList())
    }

    @Test
    fun aHeldMicrophoneHushesTheTutorAndSendsOnlyWhatWasSaid() = runTest {
        freshTutorStore()
        TutorStore.setVoiceOn(true)
        val seen = mutableListOf<HttpRequestData>()
        val takes = Takes(1_600 to 0.5f, 16_000 to 0f, 16_000 to 0.5f)
        val session = session(seen, mic = takes) { request ->
            if (request.path() == "/v1/tutor") {
                json(STATUS)
            } else {
                respond(voiceTurn(null) + byteArrayOf(7, 7), HttpStatusCode.OK)
            }
        }
        session.open("en", "es", "a1-u01")
        session.settled()

        session.hold(true)
        assertTrue(session.ui.value.recording)
        assertEquals(1, hushed, "the tutor stops talking before the microphone opens")
        session.hold(false)
        assertEquals(TutorProblem.HOLD_TO_TALK, session.ui.first { it.chat.problem != null }.chat.problem, "a tap shows how to talk")

        session.hold(true)
        session.hold(false)
        assertEquals(TutorProblem.NOT_HEARD, session.ui.first { it.chat.problem == TutorProblem.NOT_HEARD }.chat.problem)
        assertEquals(2, seen.size, "neither the tap nor the silence was sent")

        session.hold(true)
        session.hold(false)
        session.ui.first { it.chat.lines.size > 1 && !it.chat.waiting }
        assertEquals("/v1/tutor/voice", seen[2].path())
        assertFalse("\"audioBase64\":\"\"" in (seen[2].body as TextContent).text)
    }

    @Test
    fun whenTheVoiceCannotSpeakTheTurnStillCountsAndTheConversationGoesOnInWriting() = runTest {
        freshTutorStore()
        TutorStore.setVoiceOn(true)
        val session = session { request ->
            if (request.path() == "/v1/tutor") {
                json(STATUS)
            } else {
                respond(voiceTurn("voice_resting"), HttpStatusCode.OK)
            }
        }
        session.open("en", "es", "a1-u01")
        session.settled()
        val ui = session.ui.value
        assertEquals("Hi! What's your name?", ui.chat.lines.single().text)
        assertFalse(ui.talking)
        assertEquals(TutorProblem.VOICE_RESTING, ui.voiceNote)
        assertTrue(spoken.isEmpty())
        assertNull(ui.chat.problem, "the conversation itself is fine")
    }

    @Test
    fun theTextIsReadWhileTheVoiceIsStillOnItsWayAndSpeakingOverItKeepsItSilent() = runTest {
        freshTutorStore()
        TutorStore.setVoiceOn(true)
        val body = ByteChannel(autoFlush = true)
        val session = session(mic = Takes(16_000 to 0.5f)) { request ->
            if (request.path() == "/v1/tutor") json(STATUS) else respond(body, HttpStatusCode.OK)
        }
        session.open("en", "es", "a1-u01")
        body.writeFully(voiceTurn(null))
        val ui = session.ui.first { it.speaking }
        assertEquals("Hi! What's your name?", ui.chat.lines.single().text, "read before any audio exists")
        assertTrue(spoken.isEmpty())

        session.hold(true)
        assertTrue(session.ui.value.recording)
        assertFalse(session.ui.value.speaking)
        testScheduler.advanceUntilIdle()
        assertTrue(spoken.isEmpty(), "the reply spoken over is not said later")
        session.leave()
    }

    @Test
    fun aVoiceThatFailsAfterTheTextLeavesTheTurnStanding() = runTest {
        freshTutorStore()
        TutorStore.setVoiceOn(true)
        val session = session { request -> if (request.path() == "/v1/tutor") json(STATUS) else respond(voiceTurn(null), HttpStatusCode.OK) }
        session.open("en", "es", "a1-u01")
        val ui = session.ui.first { it.voiceNote != null }
        assertEquals(TutorProblem.VOICE_UNAVAILABLE, ui.voiceNote)
        assertEquals("Hi! What's your name?", ui.chat.lines.single().text)
        assertFalse(ui.talking)
        assertFalse(ui.speaking)
    }

    @Test
    fun aTutorThatCouldNotBeReachedIsTriedAgain() = runTest {
        freshTutorStore()
        TutorStore.markKnown(on = true)
        var online = false
        val session = session { request ->
            if (!online) error("no route to host")
            if (request.path() == "/v1/tutor") json(STATUS) else json(turnJson("Hi!"))
        }
        session.open("en", "es", "a1-u01")
        session.settled()
        assertEquals(TutorProblem.OFFLINE, session.ui.value.rest)
        assertTrue(TutorSession.passing(TutorProblem.OFFLINE))
        online = true
        session.retry()
        session.settled()
        assertEquals(TutorStage.CHAT, session.ui.value.stage)
    }

    @Test
    fun whenTheVoiceIsRefusedButTurnsAreLeftTheSceneOpensInWriting() = runTest {
        freshTutorStore()
        TutorStore.setVoiceOn(true)
        val seen = mutableListOf<HttpRequestData>()
        val session = session(seen) { request ->
            when (request.path()) {
                "/v1/tutor" -> json(STATUS)
                "/v1/tutor/voice" -> json("""{"error":"x","code":"install_limit","allowance":{"limit":20000,"remaining":0,"canEarn":0,"patron":false,"resetsAt":1}}""", HttpStatusCode.TooManyRequests)
                else -> json(turnJson("Hi!"))
            }
        }
        session.open("en", "es", "a1-u01")
        session.settled()
        val ui = session.ui.value
        assertEquals(listOf("/v1/tutor", "/v1/tutor/voice", "/v1/tutor", "/v1/tutor/chat"), seen.map { it.path() })
        assertEquals(TutorStage.CHAT, ui.stage)
        assertEquals("Hi!", ui.chat.lines.single().text)
        assertEquals(TutorProblem.OUT_FOR_TODAY, ui.voiceNote)
        assertEquals(22, ui.allowance?.remaining, "turns are what the chat answered, never the voice's money")
    }

    @Test
    fun comingBackToAConversationUnderWayPicksItUp() = runTest {
        freshTutorStore()
        val seen = mutableListOf<HttpRequestData>()
        val session = session(seen) { request -> if (request.path() == "/v1/tutor") json(STATUS) else json(turnJson("Hi!")) }
        session.open("en", "es", "a1-u01")
        session.settled()
        session.open("en", "es", "a1-u01")
        assertEquals(TutorStage.CHAT, session.ui.value.stage, "the conversation is still there")
        session.open("en", "es", "a1-u02")
        assertEquals(TutorStage.CHECKING, session.ui.value.stage, "another unit is another mission")
        session.settled()
        assertEquals(2, seen.count { it.path() == "/v1/tutor/chat" }, "the scene of the first unit was not opened twice")
    }
}
