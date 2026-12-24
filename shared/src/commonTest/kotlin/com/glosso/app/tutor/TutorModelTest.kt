package com.glosso.app.tutor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TutorModelTest {

    private val opened = Chat().sending("").answered(TutorTurn("Hi! I'm Nina. What's your name?"))

    @Test
    fun theTutorOpensTheSceneAndOnlyThenTheLearnerMayWrite() {
        assertFalse(Chat().typing("Hello").canSend, "nothing to answer before the scene opens")
        assertEquals(listOf(ChatLine(tutor = true, text = "Hi! I'm Nina. What's your name?")), opened.lines)
        assertFalse(opened.canSend, "an empty line is not sent")
        assertTrue(opened.typing("I Ana").canSend)
    }

    @Test
    fun aCorrectionSitsUnderTheLearnersLineAndNeverGoesBackToTheServer() {
        val chat = opened.typing("I Ana").sending("I Ana").answered(TutorTurn("Nice to meet you, Ana!", correction = "Se dice 'I am Ana'."))
        assertEquals(ChatLine(tutor = false, text = "I Ana", correction = "Se dice 'I am Ana'."), chat.lines[1])
        assertNull(chat.lines[2].correction)
        assertEquals(
            listOf(TutorLine("tutor", "Hi! I'm Nina. What's your name?"), TutorLine("learner", "I Ana"), TutorLine("tutor", "Nice to meet you, Ana!")),
            chat.history,
        )
    }

    @Test
    fun aRefusedTurnGivesTheLineBackToBeSentAgain() {
        val chat = opened.typing("I from Spain").sending("I from Spain")
        assertTrue(chat.waiting)
        assertEquals("", chat.draft)
        val refused = chat.refused(TutorProblem.OUT_FOR_TODAY)
        assertEquals("I from Spain", refused.draft)
        assertEquals(TutorProblem.OUT_FOR_TODAY, refused.problem)
        assertEquals(opened.lines, refused.lines, "a refused turn adds nothing to the conversation")
        assertNull(refused.sending("I from Spain").problem, "sending again clears the problem")
        assertEquals("I from Spain and", chat.typing("and").refused(TutorProblem.UNAVAILABLE).draft, "what was written while waiting is kept too")
    }

    @Test
    fun theEndCarriesWhatWentWellAndWhatToWorkOn() {
        val going = opened.sending("Bye").answered(TutorTurn("Bye!", didWell = "ignored while it goes on"))
        assertNull(going.didWell)
        assertNull(opened.sending("Bye").answered(TutorTurn("Bye!", passed = true)).passed, "no verdict while it goes on")
        val done = opened.sending("Bye").answered(TutorTurn("Bye, Ana!", done = true, didWell = "Saludaste bien.", workOn = "El verbo to be.", passed = false))
        assertEquals(false, done.passed)
        assertTrue(done.done)
        assertEquals("Saludaste bien.", done.didWell)
        assertEquals("El verbo to be.", done.workOn)
        assertFalse(done.typing("more").canSend, "a finished mission takes no more turns")
    }

    @Test
    fun aSpokenTurnShowsWhatTheServerHeard() {
        val chat = opened.sending("").answered(TutorTurn("Where are you from?"), said = "I Ana")
        assertEquals("I Ana", chat.lines[1].text)
    }

    @Test
    fun theDraftStopsAtTheServersLength() {
        assertEquals(5, Chat(maxChars = 5).typing("123456789").draft.length)
    }

    @Test
    fun everyContractCodeHasAMeaning() {
        assertEquals(TutorProblem.OFF, tutorProblem(503, "tutor_off"))
        assertEquals(TutorProblem.VOICE_OFF, tutorProblem(503, "voice_off"))
        assertEquals(TutorProblem.PRO_OFF, tutorProblem(503, "patron_off"))
        assertEquals(TutorProblem.BUG, tutorProblem(400, "bad_request"))
        assertEquals(TutorProblem.UNKNOWN_UNIT, tutorProblem(404, "unknown_unit"))
        assertEquals(TutorProblem.TOO_LONG, tutorProblem(413, "too_long"))
        assertEquals(TutorProblem.NOT_HEARD, tutorProblem(422, "not_heard"))
        assertEquals(TutorProblem.OUT_FOR_TODAY, tutorProblem(429, "install_limit"))
        assertEquals(TutorProblem.OUT_FOR_TODAY, tutorProblem(429, "ip_limit"))
        assertEquals(TutorProblem.RESTING, tutorProblem(429, "tutor_resting"))
        assertEquals(TutorProblem.VOICE_RESTING, tutorProblem(429, "voice_resting"))
        assertEquals(TutorProblem.UNAVAILABLE, tutorProblem(502, "tutor_unavailable"))
        assertEquals(TutorProblem.VOICE_UNAVAILABLE, tutorProblem(502, "voice_unavailable"))
        assertEquals(TutorProblem.VOICE_UNAVAILABLE, tutorProblem(200, "voice_unsupported"))
        assertEquals(TutorProblem.PURCHASE_INVALID, tutorProblem(403, "purchase_invalid"))
        assertEquals(TutorProblem.PURCHASE_PENDING, tutorProblem(409, "purchase_pending"))
        assertEquals(TutorProblem.PURCHASE_EXPIRED, tutorProblem(410, "purchase_expired"))
    }

    @Test
    fun anAnswerWithoutACodeIsNotTheTutors() {
        assertEquals(TutorProblem.ABSENT, tutorProblem(404, null), "today's production server has no tutor routes")
        assertEquals(TutorProblem.ABSENT, tutorProblem(404, ""))
        assertEquals(TutorProblem.SLOW_DOWN, tutorProblem(429, null), "the rate limiter answers a plain body")
        assertEquals(TutorProblem.UNAVAILABLE, tutorProblem(502, null), "a proxy's page while the server restarts")
        assertEquals(TutorProblem.UNAVAILABLE, tutorProblem(503, "a_code_from_the_future"))
    }

    @Test
    fun theAllowanceBarIsAFraction() {
        assertEquals(0.5f, allowanceFraction(12, 24))
        assertEquals(0f, allowanceFraction(0, 24))
        assertEquals(0f, allowanceFraction(5, 0), "no limit known draws an empty bar, not a crash")
        assertEquals(1f, allowanceFraction(30, 24))
    }

    @Test
    fun aDearListenerIsOneOverTwiceTheCheapest() {
        val listeners = listOf(ListenerChoice("a/cheap", 200), ListenerChoice("b/double", 400), ListenerChoice("c/dear", 3700))
        assertEquals(setOf("c/dear"), costlyListeners(listeners))
        assertEquals(emptySet(), costlyListeners(emptyList()))
    }

    @Test
    fun aModelIdReadsAsAName() {
        assertEquals("Emily", voiceName("microsoft/mai-voice-2.1-flash|en-GB-Emily:MAI-Voice-2.1-Flash"))
        assertEquals("Emma", voiceName("hexgrad/kokoro-82m|bf_emma"))
        assertEquals("George", voiceName("elevenlabs/eleven-flash-v2.5|george"))
        assertNull(voiceName("fish-audio/s3-pro"))
        assertEquals("Whisper", listenerName("openai/whisper-large-v3-turbo"))
        assertEquals("GPT", listenerName("openai/gpt-4o-mini-transcribe"))
    }

    @Test
    fun anIsoDateIsADay() {
        assertEquals(0, isoEpochDay("1970-01-01"))
        assertEquals(20_838, isoEpochDay("2027-01-20"))
        assertEquals(19_782, isoEpochDay("2024-02-29"))
        assertNull(isoEpochDay("soon"))
        assertNull(isoEpochDay("2027-13-01"))
    }
}
