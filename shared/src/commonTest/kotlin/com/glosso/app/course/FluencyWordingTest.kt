package com.glosso.app.course

import com.glosso.app.api.ScoreRequest
import com.glosso.engine.model.FluencyBandModel
import com.glosso.engine.model.FluencyObservationCode
import com.glosso.engine.model.FluencyObservationModel
import com.glosso.engine.model.FluencyStatusModel
import com.glosso.engine.model.PitchDirectionModel
import com.glosso.engine.model.PronunciationFeedback
import com.glosso.engine.model.SentenceFluencyModel
import com.glosso.engine.model.WordFeedbackModel
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FluencyWordingTest {

    private val words = listOf("I'm", "from", "Spain.").map { WordFeedbackModel(it, 90) }
    private val pause = FluencyObservationModel(FluencyObservationCode.PAUSE_INSIDE_PHRASE, wordIndex = 2, durationMs = 400)
    private val slow = FluencyObservationModel(FluencyObservationCode.SLOW_PACE, ratio = 0.4f)
    private val pitch = FluencyObservationModel(
        FluencyObservationCode.FINAL_PITCH, wordIndex = 2, expectedPitch = PitchDirectionModel.RISE, actualPitch = PitchDirectionModel.FALL,
    )

    private fun feedback(status: FluencyStatusModel, band: FluencyBandModel? = null, vararg observations: FluencyObservationModel) =
        PronunciationFeedback(score = 90, words = words, sentenceFluency = SentenceFluencyModel(status, band, 0.9f, observations = observations.toList()))

    @Test
    fun `nothing is said unless the take was measured`() {
        assertNull(fluencyLine(PronunciationFeedback(score = 90)))
        listOf(FluencyStatusModel.TOO_SHORT, FluencyStatusModel.INCOMPLETE, FluencyStatusModel.NOT_ALIGNED, FluencyStatusModel.UNRELIABLE).forEach {
            assertNull(fluencyLine(feedback(it, FluencyBandModel.STEADY, pause)), it.name)
        }
        assertNull(fluencyLine(feedback(FluencyStatusModel.MEASURED)))
    }

    @Test
    fun `a flowing take gets its band and no observation`() {
        assertEquals(FluencyLine(FluencyBandModel.FLOWING), fluencyLine(feedback(FluencyStatusModel.MEASURED, FluencyBandModel.FLOWING)))
    }

    @Test
    fun `one observation is said, the first, with the word it points at`() {
        val line = fluencyLine(feedback(FluencyStatusModel.MEASURED, FluencyBandModel.HALTING, pause, slow))
        assertEquals(FluencyLine(FluencyBandModel.HALTING, pause, "Spain"), line)
        assertEquals(FluencyLine(FluencyBandModel.STEADY, slow), fluencyLine(feedback(FluencyStatusModel.MEASURED, FluencyBandModel.STEADY, slow)))
    }

    @Test
    fun `the final pitch is not said while its constant is off`() {
        assertFalse(FLUENCY_SAYS_FINAL_PITCH)
        val measured = feedback(FluencyStatusModel.MEASURED, FluencyBandModel.STEADY, pitch, pause)
        assertEquals(pause, fluencyLine(measured)?.observation)
        assertNull(fluencyLine(feedback(FluencyStatusModel.MEASURED, FluencyBandModel.FLOWING, pitch))?.observation)
        assertEquals(pitch, fluencyLine(measured, saysFinalPitch = true)?.observation)
    }

    @Test
    fun `an observation about a word the feedback does not have is said without it`() {
        val beyond = pause.copy(wordIndex = 9)
        assertEquals(FluencyLine(FluencyBandModel.STEADY, beyond), fluencyLine(feedback(FluencyStatusModel.MEASURED, FluencyBandModel.STEADY, beyond)))
    }

    /** The app reads answers as its client does: unknown keys skipped. */
    private val lenient = Json { ignoreUnknownKeys = true }

    @Test
    fun `an answer from a server without the field reads as no fluency`() {
        val old = lenient.decodeFromString(PronunciationFeedback.serializer(), """{"evaluated":true,"score":88,"words":[{"text":"Hi","score":88}]}""")
        assertNull(old.sentenceFluency)
        assertNull(fluencyLine(old))
    }

    @Test
    fun `an answer with the field reads, even with values a later server adds beside it`() {
        val json = """{"score":70,"sentenceFluency":{"status":"MEASURED","band":"STEADY","confidence":0.8,"later":1,
            "observations":[{"code":"SLOW_PACE","ratio":0.4,"later":true}]}}"""
        val line = fluencyLine(lenient.decodeFromString(PronunciationFeedback.serializer(), json))
        assertEquals(FluencyBandModel.STEADY, line?.band)
        assertEquals(FluencyObservationCode.SLOW_PACE, line?.observation?.code)
    }

    @Test
    fun `a request names its level only when it has one`() {
        val plain = Json.encodeToString(ScoreRequest.serializer(), ScoreRequest(text = "Hi"))
        assertFalse("level" in plain, plain)
        assertTrue("\"level\":\"A2\"" in Json.encodeToString(ScoreRequest.serializer(), ScoreRequest(text = "Hi", level = "A2")))
    }
}
