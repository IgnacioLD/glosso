package com.glosso.engine.phonetics

import com.glosso.engine.model.FluencyBandModel
import com.glosso.engine.model.FluencyObservationCode
import com.glosso.engine.model.FluencyStatusModel
import com.glosso.engine.model.PauseLocationModel
import com.glosso.engine.model.PhoneTimingModel
import com.glosso.engine.model.PitchDirectionModel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SentenceFluencyTest {

    private val sampleRate = 16_000

    // Five words, ten syllables, a comma after the third word.
    private val text = "Mama nana lala, mama nana."
    private val ipa = "ˈmɑmə ˈnɑnə ˈlɑlə ˈmɑmə ˈnɑnə"

    private class Take(val pcm: FloatArray, val timings: List<PhoneTimingModel>)

    /**
     * A sung sentence: every phone of [ipa] is a harmonic tone (vowels loud,
     * consonants soft), with 200 ms of silence around it as a trimmed take has.
     * [pauses] puts silence before a phone and splits it between its neighbours'
     * timings, as the aligner does. [finalSemitones] glides the last word's pitch.
     */
    private fun sing(
        ipa: String = this.ipa,
        vowelMs: Int = 120,
        consonantMs: Int = 80,
        pauses: Map<Int, Int> = emptyMap(),
        finalSemitones: Double = 0.0,
        confidence: Float = 0.9f,
    ): Take {
        val words = PhoneticComparator.referenceWords(ipa)
        val phones = words.flatten()
        val lastWordStart = phones.size - words.last().size
        val samples = ArrayList<Float>()
        val timings = ArrayList<PhoneTimingModel>()
        var phase = 0.0
        fun silence(ms: Int) = repeat(sampleRate * ms / 1000) { samples += 0f }
        fun ms() = samples.size * 1000 / sampleRate
        silence(200)
        val lastWordSamples = (lastWordStart until phones.size).sumOf { (if (PhoneticInventory.isVowel(phones[it].phone)) vowelMs else consonantMs) * sampleRate / 1000 }
        var lastWordDone = 0
        for ((i, phone) in phones.withIndex()) {
            pauses[i]?.let { pause ->
                val middle = ms() + pause / 2
                timings[i - 1] = timings[i - 1].copy(endMs = middle)
                silence(pause)
            }
            val start = pauses[i]?.let { ms() - it / 2 } ?: ms()
            val vowel = PhoneticInventory.isVowel(phone.phone)
            repeat((if (vowel) vowelMs else consonantMs) * sampleRate / 1000) {
                val glide = if (i >= lastWordStart) finalSemitones * lastWordDone++ / lastWordSamples else 0.0
                phase += 2.0 * PI * 120.0 * 2.0.pow(glide / 12.0) / sampleRate
                val tone = sin(phase) + 0.5 * sin(2 * phase) + 0.25 * sin(3 * phase)
                samples += ((if (vowel) 0.4 else 0.15) * tone).toFloat()
            }
            timings += PhoneTimingModel(phone.phone, start, ms(), confidence)
        }
        silence(200)
        return Take(samples.toFloatArray(), timings)
    }

    private fun measure(take: Take, text: String = this.text, ipa: String = this.ipa) =
        assertNotNull(SentenceFluency.measure(text, ipa, take.timings, take.pcm, sampleRate))

    private fun assess(take: Take, level: String = "A1", reference: Take? = null, completeness: Int = 100) =
        SentenceFluency.assess(text, ipa, take.timings, take.pcm, sampleRate, level, completeness, reference?.let(::measure))

    // Phone indices: word w starts at phone 4 * w.
    private val insidePhrase = mapOf(4 to 400)
    private val atComma = mapOf(12 to 400)
    private val insideWord = mapOf(6 to 400)

    @Test
    fun `an unbroken sentence is measured and flows`() {
        val m = measure(sing())
        assertEquals(5, m.words)
        assertEquals(10, m.syllables)
        // 10 vowels of 120 ms and 10 consonants of 80 ms.
        assertTrue(abs(m.totalMs - 2000) <= 30, "total ${m.totalMs}")
        assertTrue(abs(m.articulationRate - 5f) < 0.1f, "articulation rate ${m.articulationRate}")
        assertEquals(m.speechRate, m.articulationRate)
        assertEquals(1f, m.phonationTimeRatio)
        assertEquals(10f, m.meanLengthOfRun)
        assertTrue(m.pauses.isEmpty())
        assertEquals(1f, m.confidence)

        val result = assess(sing(), level = "C1")
        assertEquals(FluencyStatusModel.MEASURED, result.status)
        assertEquals(FluencyBandModel.FLOWING, result.band)
        assertTrue(result.observations.isEmpty())
    }

    @Test
    fun `a slower reading lowers the rates and nothing else`() {
        val normal = measure(sing())
        val slow = measure(sing(vowelMs = 160, consonantMs = 107))
        assertTrue(abs(slow.articulationRate / normal.articulationRate - 0.75f) < 0.02f)
        assertTrue(slow.totalMs > normal.totalMs)
        assertEquals(1f, slow.phonationTimeRatio)
        assertTrue(slow.pauses.isEmpty())
    }

    @Test
    fun `a slow careful reading is never halting and only a very slow one is mentioned`() {
        val reference = sing()
        for (level in listOf("A1", "C1")) {
            val careful = assess(sing(vowelMs = 160, consonantMs = 107), level, reference)
            assertEquals(FluencyBandModel.FLOWING, careful.band, level)
            assertTrue(careful.observations.isEmpty(), level)
        }
        val verySlow = assess(sing(vowelMs = 360, consonantMs = 240), "A1", reference)
        assertEquals(FluencyBandModel.STEADY, verySlow.band)
        assertEquals(FluencyObservationCode.SLOWER_THAN_MODEL, verySlow.observations.single().code)
        assertTrue(abs(verySlow.observations.single().ratio!! - 0.333f) < 0.02f)
        assertNull(verySlow.observations.single().wordIndex)

        // Half the model's speed is fine for a beginner and slow for C1.
        assertEquals(FluencyBandModel.FLOWING, assess(sing(vowelMs = 240, consonantMs = 160), "A1", reference).band)
        assertEquals(FluencyBandModel.STEADY, assess(sing(vowelMs = 240, consonantMs = 160), "C1", reference).band)
        // Without a reference the pace is judged against a slow native reading.
        assertEquals(FluencyObservationCode.SLOW_PACE, assess(sing(vowelMs = 480, consonantMs = 320), "A1").observations.single().code)
    }

    @Test
    fun `a pause inside a word group is flagged where it fell`() {
        val take = sing(pauses = insidePhrase)
        val m = measure(take)
        val pause = m.pauses.single()
        assertEquals(PauseLocationModel.WITHIN_PHRASE, pause.location)
        assertEquals(0, pause.wordIndex)
        assertTrue(abs(pause.durationMs - 400) <= 30, "pause ${pause.durationMs}")
        assertTrue(m.speechRate < m.articulationRate)
        assertTrue(abs(m.articulationRate - 5f) < 0.15f, "articulation rate ${m.articulationRate}")
        assertTrue(abs(m.phonationTimeRatio - 2000f / 2400f) < 0.02f)
        assertEquals(5f, m.meanLengthOfRun)

        val result = assess(take, reference = sing())
        assertEquals(FluencyBandModel.STEADY, result.band)
        val observation = result.observations.single()
        assertEquals(FluencyObservationCode.PAUSE_INSIDE_PHRASE, observation.code)
        assertEquals(0, observation.wordIndex)
    }

    @Test
    fun `a pause at punctuation is not a fault`() {
        val take = sing(pauses = atComma)
        val pause = measure(take).pauses.single()
        assertEquals(PauseLocationModel.PHRASE_BOUNDARY, pause.location)
        assertEquals(2, pause.wordIndex)
        val result = assess(take, level = "C1", reference = sing())
        assertEquals(FluencyBandModel.FLOWING, result.band)
        assertTrue(result.observations.isEmpty())
    }

    @Test
    fun `a pause inside a word is flagged on that word`() {
        val take = sing(pauses = insideWord)
        assertEquals(PauseLocationModel.WITHIN_WORD, measure(take).pauses.single().location)
        val observation = assess(take).observations.single()
        assertEquals(FluencyObservationCode.PAUSE_INSIDE_WORD, observation.code)
        assertEquals(1, observation.wordIndex)
    }

    @Test
    fun `a pause the reference also makes is the sentence's`() {
        val result = assess(sing(pauses = insidePhrase), reference = sing(pauses = insidePhrase))
        assertEquals(FluencyBandModel.FLOWING, result.band)
        assertTrue(result.observations.isEmpty())
    }

    @Test
    fun `the band is relative to the level and observations stop at two`() {
        // Two breaks in ten syllables: within what A1 allows, over what B2 allows.
        val two = sing(pauses = insidePhrase + mapOf(16 to 400))
        assertEquals(FluencyBandModel.STEADY, assess(two, "A1").band)
        assertEquals(FluencyBandModel.HALTING, assess(two, "B2").band)
        assertEquals(FluencyBandModel.STEADY, assess(two, "no such level").band)

        val three = assess(sing(pauses = insidePhrase + insideWord + mapOf(16 to 600)), "A1")
        assertEquals(FluencyBandModel.HALTING, three.band)
        assertEquals(2, three.observations.size)
        // The longest break comes first.
        assertEquals(3, three.observations.first().wordIndex)
    }

    @Test
    fun `text that does not pair with the reference words blames no between-word pause`() {
        val take = sing(pauses = insidePhrase)
        val m = assertNotNull(SentenceFluency.measure("Mama nana 3 - lala", ipa, take.timings, take.pcm, sampleRate))
        assertEquals(PauseLocationModel.BETWEEN_WORDS, m.pauses.single().location)
    }

    @Test
    fun `phrase breaks follow punctuation and ignore apostrophes`() {
        assertContentEquals(
            booleanArrayOf(true, false, false, true, false, true),
            SentenceFluency.phraseBreaks("Well, it's the boys' - you know?", 6),
        )
        assertContentEquals(booleanArrayOf(false, true, false, true), SentenceFluency.phraseBreaks("Привет мама - как дела?", 4))
        assertNull(SentenceFluency.phraseBreaks("one two", 3))
    }

    @Test
    fun `the final contour is read and compared with the reference`() {
        val rise = sing(finalSemitones = 6.0)
        val fall = sing(finalSemitones = -6.0)
        assertEquals(PitchDirectionModel.RISE, measure(rise).finalPitch)
        assertEquals(PitchDirectionModel.FALL, measure(fall).finalPitch)
        assertEquals(PitchDirectionModel.LEVEL, measure(sing()).finalPitch)
        assertTrue(measure(rise).pitchRangeSemitones!! > measure(sing()).pitchRangeSemitones!!)

        val observation = assess(fall, reference = rise).observations.single()
        assertEquals(FluencyObservationCode.FINAL_PITCH, observation.code)
        assertEquals(4, observation.wordIndex)
        assertEquals(PitchDirectionModel.RISE, observation.expectedPitch)
        assertEquals(PitchDirectionModel.FALL, observation.actualPitch)
        // A flat ending is never called wrong, and pitch never moves the band.
        assertTrue(assess(sing(), reference = rise).observations.isEmpty())
        assertEquals(FluencyBandModel.FLOWING, assess(fall, reference = rise).band)
        assertTrue(assess(fall).observations.isEmpty())
    }

    @Test
    fun `noise lowers confidence and silences the observations`() {
        val take = sing(pauses = insidePhrase)
        val random = Random(1)
        val noisy = Take(FloatArray(take.pcm.size) { take.pcm[it] + 0.1f * (random.nextFloat() * 2 - 1) }, take.timings)
        val result = assess(noisy, reference = sing())
        assertEquals(FluencyStatusModel.UNRELIABLE, result.status)
        assertNull(result.band)
        assertTrue(result.observations.isEmpty())
        assertTrue(result.confidence < SentenceFluency.MIN_CONFIDENCE)
        assertNotNull(result.measures)
    }

    @Test
    fun `clipping and an unsure alignment are unreliable too`() {
        val take = sing(pauses = insidePhrase)
        val clipped = Take(FloatArray(take.pcm.size) { (take.pcm[it] * 4).coerceIn(-1f, 1f) }, take.timings)
        assertEquals(FluencyStatusModel.UNRELIABLE, assess(clipped).status)
        assertEquals(FluencyStatusModel.UNRELIABLE, assess(sing(pauses = insidePhrase, confidence = 0.3f)).status)
        // An unreliable reference is ignored, not trusted.
        val bad = sing(pauses = insidePhrase, confidence = 0.3f)
        assertEquals(FluencyBandModel.STEADY, assess(take, reference = bad).band)
    }

    @Test
    fun `short answers and unusable takes are not measured`() {
        fun status(ipa: String, text: String): FluencyStatusModel {
            val take = sing(ipa)
            return SentenceFluency.assess(text, ipa, take.timings, take.pcm, sampleRate, "A1").status
        }
        assertEquals(FluencyStatusModel.TOO_SHORT, status("həˈloʊ", "Hello!"))
        assertEquals(FluencyStatusModel.TOO_SHORT, status("ˈθæŋk ˈju", "Thank you."))
        assertEquals(FluencyStatusModel.TOO_SHORT, status("ˈjɛs ˈaɪ ˈæm", "Yes, I am."))
        assertEquals(FluencyStatusModel.MEASURED, status("ˈnaɪs tə ˈmit ju", "Nice to meet you."))

        val take = sing()
        assertEquals(FluencyStatusModel.INCOMPLETE, assess(take, completeness = 40).status)
        assertEquals(FluencyStatusModel.NOT_ALIGNED, assess(Take(take.pcm, take.timings.dropLast(1))).status)
        assertEquals(FluencyStatusModel.NOT_ALIGNED, assess(Take(FloatArray(0), take.timings)).status)
        assertNull(assess(take, completeness = 40).measures)
    }

    @Test
    fun `syllables come from the reference pronunciation of any language`() {
        // English diphthongs count once; Russian soft consonants and plain vowels need nothing special.
        assertEquals(4, measure(sing("ˈnaɪs tə ˈmit ju"), "Nice to meet you.", "ˈnaɪs tə ˈmit ju").syllables)
        val russian = "ˈmamə ˈmɨlə ˈramʊ fʲɪˈvralʲə"
        assertEquals(9, measure(sing(russian), "Мама мыла раму февраля.", russian).syllables)
    }
}
