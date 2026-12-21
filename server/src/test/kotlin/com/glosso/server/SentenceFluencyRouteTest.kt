package com.glosso.server

import com.glosso.engine.model.FluencyBandModel
import com.glosso.engine.model.FluencyObservationCode
import com.glosso.engine.model.FluencyStatusModel
import com.glosso.engine.model.PhoneTimingModel
import com.glosso.engine.model.PronunciationFeedback
import com.glosso.engine.phonetics.AudioAnalysis
import com.glosso.engine.phonetics.ModelState
import com.glosso.engine.phonetics.PhonemeRecognizer
import com.glosso.engine.phonetics.PhoneticComparator
import com.glosso.engine.phonetics.PhoneticInventory
import com.glosso.engine.phonetics.Recognition
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * The sentence fluency on the scoring route, with the model faked as in [CheapScoringRouteTest]:
 * it comes only when the request names a level, and a request from an app without the field
 * gets the answer it always got.
 */
class SentenceFluencyRouteTest {

    private val text = "Mama nana lala, mama nana."
    private val ipa = "ˈmɑmə ˈnɑnə ˈlɑlə ˈmɑmə ˈnɑnə"

    /** The sentence sung phone by phone, with [pauseMs] of silence before the second word. */
    private fun sung(pauseMs: Int): FakeRecognizer {
        val rate = 16_000
        val samples = ArrayList<Float>()
        val timings = ArrayList<PhoneTimingModel>()
        fun silence(ms: Int) = repeat(rate * ms / 1000) { samples += 0f }
        fun ms() = samples.size * 1000 / rate
        silence(200)
        var phase = 0.0
        PhoneticComparator.referenceWords(ipa).flatten().forEachIndexed { i, phone ->
            if (i == 4 && pauseMs > 0) {
                timings[3] = timings[3].copy(endMs = ms() + pauseMs / 2)
                silence(pauseMs)
            }
            val start = if (i == 4) ms() - pauseMs / 2 else ms()
            val vowel = PhoneticInventory.isVowel(phone.phone)
            repeat((if (vowel) 120 else 80) * rate / 1000) {
                phase += 2.0 * PI * 120.0 / rate
                samples += ((if (vowel) 0.4 else 0.15) * (sin(phase) + 0.5 * sin(2 * phase))).toFloat()
            }
            timings += PhoneTimingModel(phone.phone, start, ms(), 0.9f)
        }
        silence(200)
        return FakeRecognizer(samples.toFloatArray(), timings)
    }

    private inner class FakeRecognizer(private val pcm: FloatArray, private val timings: List<PhoneTimingModel>) : PhonemeRecognizer {
        override var error: String? = null
        override val state: ModelState = ModelState.READY
        override fun initialize() = Unit
        override fun recognize(base64Wav: String): String = ipa
        override fun analyze(base64Wav: String, referenceIpa: String?): AudioAnalysis = AudioAnalysis(Recognition(ipa), timings, pcm, 16_000)
    }

    private suspend fun ApplicationTestBuilder.score(recognizer: PhonemeRecognizer, extra: String): io.ktor.client.statement.HttpResponse {
        application { module(Files.createTempDirectory("glosso-fluency-assets").toFile(), null, null, recognizer = recognizer) }
        return createClient { install(ContentNegotiation) { json() } }.post("/v1/score") {
            contentType(ContentType.Application.Json)
            setBody("""{"text":"$text","expectedIpa":"$ipa","audioBase64":"AAAA"$extra}""")
        }
    }

    @Test
    fun `a request with a level is told how the sentence flowed`() = testApplication {
        val response = score(sung(pauseMs = 0), ""","level":"B1"""")
        assertEquals(HttpStatusCode.OK, response.status)
        val fluency = response.body<PronunciationFeedback>().sentenceFluency
        assertEquals(FluencyStatusModel.MEASURED, fluency?.status)
        assertEquals(FluencyBandModel.FLOWING, fluency?.band)
    }

    @Test
    fun `a pause inside a word group is named with its word`() = testApplication {
        val fluency = score(sung(pauseMs = 400), ""","level":"A1"""").body<PronunciationFeedback>().sentenceFluency
        assertEquals(FluencyBandModel.STEADY, fluency?.band)
        assertEquals(FluencyObservationCode.PAUSE_INSIDE_PHRASE, fluency?.observations?.firstOrNull()?.code)
        assertEquals(0, fluency?.observations?.firstOrNull()?.wordIndex)
    }

    @Test
    fun `a request without a level, as older apps send, gets no fluency and the same score`() = testApplication {
        val response = score(sung(pauseMs = 400), "")
        assertEquals(HttpStatusCode.OK, response.status)
        assertFalse("sentenceFluency\":{" in response.bodyAsText())
        val feedback = response.body<PronunciationFeedback>()
        assertNull(feedback.sentenceFluency)
        assertEquals(100, feedback.score)
    }

    @Test
    fun `a field a later app adds is ignored`() = testApplication {
        assertEquals(HttpStatusCode.OK, score(sung(pauseMs = 0), ""","level":"A1","somethingNew":{"a":1}""").status)
    }
}
