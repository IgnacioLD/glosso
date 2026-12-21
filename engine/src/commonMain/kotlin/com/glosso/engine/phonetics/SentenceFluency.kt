package com.glosso.engine.phonetics

import com.glosso.engine.model.FluencyBandModel
import com.glosso.engine.model.FluencyMeasuresModel
import com.glosso.engine.model.FluencyObservationCode
import com.glosso.engine.model.FluencyObservationModel
import com.glosso.engine.model.FluencyPauseModel
import com.glosso.engine.model.FluencyStatusModel
import com.glosso.engine.model.PauseLocationModel
import com.glosso.engine.model.PhoneTimingModel
import com.glosso.engine.model.PitchDirectionModel
import com.glosso.engine.model.SentenceFluencyModel
import com.glosso.engine.phonetics.cheap.CheapDsp
import com.glosso.engine.phonetics.cheap.CheapSegmenter
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Whether a whole sentence flowed: pace, pauses, rhythm and the final pitch
 * movement, from the audio and the forced alignment a take already has. No
 * model of its own and nothing language-specific beyond the reference
 * pronunciation: syllables are its vowel nuclei, phrase boundaries are the
 * text's punctuation.
 *
 * The measures are the temporal ones the second-language fluency literature
 * ties to how fluent a listener finds the speech (speed: articulation rate;
 * breakdown: silent pauses, their place, mean length of run, phonation time
 * ratio), with the 250 ms pause threshold of de Jong and Bosker (2013). The
 * place of a pause carries the judgement: pauses at phrase boundaries are what
 * fluent speakers do, pauses inside a word group are what listeners hear as
 * disfluent. Rhythm and pitch are measured and reported, and never move the band.
 *
 * [measure] describes one recording; [assess] judges a learner's take against
 * the unit's level and, when given, the [measure] of the reference recording.
 */
object SentenceFluency {

    /** Shortest silence counted as a pause; shorter ones are stop closures and articulation. */
    const val MIN_PAUSE_MS = 250

    /** Below either, a take is a word or a short answer: there is no flow to measure. */
    const val MIN_WORDS = 3
    const val MIN_SYLLABLES = 4

    /** Below this confidence nothing is judged. */
    const val MIN_CONFIDENCE = 0.5f

    const val MAX_OBSERVATIONS = 2

    /** A frame is silent this far under the speech peak, or this close to the noise floor. */
    private const val SILENCE_BELOW_PEAK_DB = 35.0
    private const val SILENCE_ABOVE_NOISE_DB = 8.0

    /** The noise floor is the level the quietest 100 ms of the take stay under. */
    private const val NOISE_FLOOR_FRAMES = 10

    /** Signal-to-noise range over which confidence goes from 0 to 1: under it pauses cannot be told from speech. */
    private const val SNR_NONE_DB = 20.0
    private const val SNR_FULL_DB = 35.0

    /** Share of full-scale samples over which confidence goes from 1 to 0. */
    private const val CLIP_FREE = 0.001
    private const val CLIP_NONE = 0.01
    private const val CLIP_LEVEL = 0.99f

    /** Mean aligner probability over which confidence goes from 0 to 1; clean native readings sit at 0.35 to 0.8. */
    private const val ALIGNMENT_NONE = 0.25
    private const val ALIGNMENT_FULL = 0.45

    /** Fewest voiced frames a final contour can be read from. */
    private const val MIN_CONTOUR_FRAMES = 6

    /** A rise climbs this much and ends this far above the take's median pitch. */
    private const val RISE_CHANGE_SEMITONES = 2.0
    private const val RISE_LEVEL_SEMITONES = 1.0

    /** A fall drops this much and ends this far below the take's median pitch. */
    private const val FALL_CHANGE_SEMITONES = -1.0
    private const val FALL_LEVEL_SEMITONES = -2.0

    /** A frame this far from its neighbours' median pitch is a tracker octave error. */
    private const val OCTAVE_OUTLIER_SEMITONES = 9.0

    private val LEVELS = listOf("A1", "A2", "B1", "B2", "C1")

    /** Pauses inside a word or a word group tolerated per 10 syllables before the take is HALTING. */
    private val BREAKS_PER_10_SYLLABLES = floatArrayOf(2.0f, 1.5f, 1.0f, 0.7f, 0.5f)

    /** Slowest acceptable articulation rate as a share of the reference recording's: never its full speed. */
    private val PACE_FLOOR = floatArrayOf(0.45f, 0.50f, 0.55f, 0.60f, 0.65f)

    /** Stand-in for the reference's articulation rate when there is none: a slow, careful native reading. */
    const val GENERIC_ARTICULATION_RATE = 4.0f

    private class Nucleus(val startMs: Int, val endMs: Int)

    /**
     * The measures of one recording, or null when it cannot be measured: the
     * [timings] are not the alignment of [expectedIpa], or there is no audio.
     * [pcm] is the audio the timings were measured on (`AudioAnalysis.pcm`).
     */
    fun measure(
        text: String,
        expectedIpa: String,
        timings: List<PhoneTimingModel>,
        pcm: FloatArray,
        sampleRate: Int,
    ): FluencyMeasuresModel? {
        val words = PhoneticComparator.referenceWords(expectedIpa)
        val phoneCount = words.sumOf { it.size }
        if (phoneCount == 0 || phoneCount != timings.size || pcm.isEmpty() || sampleRate <= 0) return null
        val nuclei = nuclei(words, timings)
        if (nuclei.isEmpty()) return null

        val tracks = CheapSegmenter.Tracks(DoubleArray(pcm.size) { pcm[it].toDouble() }, sampleRate)
        val frameMs = tracks.hopSeconds * 1000.0
        fun frameOf(ms: Int) = (ms / frameMs).roundToInt().coerceIn(0, tracks.nFrames)

        // A count, not a share: a long unbroken take has only its edges to show the floor.
        val noiseDb = tracks.rmsDb.sortedArray()[min(NOISE_FLOOR_FRAMES, tracks.nFrames) - 1]
        val snrDb = (tracks.peakDb - noiseDb).coerceIn(0.0, 60.0)
        val silenceDb = max(tracks.peakDb - SILENCE_BELOW_PEAK_DB, noiseDb + SILENCE_ABOVE_NOISE_DB)
        fun silent(frame: Int) = tracks.rmsDb[frame] < silenceDb

        // The aligner's first and last frames can sit in silence: the take starts and ends at sound.
        var lo = frameOf(timings.first().startMs)
        var hi = frameOf(timings.last().endMs)
        while (lo < hi && silent(lo)) lo++
        while (hi > lo && silent(hi - 1)) hi--
        if (hi <= lo) return null

        val wordOfPhone = words.flatMapIndexed { w, phones -> List(phones.size) { w } }
        val breaks = phraseBreaks(text, words.size)
        val pauses = ArrayList<FluencyPauseModel>()
        var run = lo
        for (frame in lo..hi) {
            if (frame < hi && silent(frame)) continue
            val startMs = (run * frameMs).roundToInt()
            val endMs = (frame * frameMs).roundToInt()
            if (endMs - startMs >= MIN_PAUSE_MS) pauses += locate(startMs, endMs, timings, wordOfPhone, breaks)
            run = frame + 1
        }

        val totalMs = ((hi - lo) * frameMs).roundToInt()
        val pauseMs = pauses.sumOf { it.durationMs }
        val phonationMs = (totalMs - pauseMs).coerceAtLeast(1)

        val voiced = (lo until hi).filter { tracks.voiced[it] && tracks.f0[it] > 0 }
        val medianHz = if (voiced.isEmpty()) 0.0 else CheapDsp.percentile(DoubleArray(voiced.size) { tracks.f0[voiced[it]] }, 50.0)
        fun semitones(frame: Int) = 12.0 * log2(tracks.f0[frame] / medianHz)
        val pitch = DoubleArray(voiced.size) { semitones(voiced[it]) }
        val range = if (voiced.size < 2 * MIN_CONTOUR_FRAMES) null else CheapDsp.percentile(pitch, 90.0) - CheapDsp.percentile(pitch, 10.0)

        // The last word carries the final movement; a last word with too little voicing borrows the one before.
        val lastWordStart = frameOf(timings[timings.size - words.last().size].startMs)
        val previousWordStart = if (words.size < 2) lastWordStart else frameOf(timings[timings.size - words.last().size - words[words.size - 2].size].startMs)
        val contour = contour(voiced.filter { it >= lastWordStart }.map(::semitones))
            ?: contour(voiced.filter { it >= previousWordStart }.map(::semitones))

        val clipped = pcm.count { abs(it) >= CLIP_LEVEL }.toDouble() / pcm.size
        val alignment = timings.map { it.confidence.toDouble() }.average()
        val confidence = minOf(
            ramp(snrDb, SNR_NONE_DB, SNR_FULL_DB),
            1.0 - ramp(clipped, CLIP_FREE, CLIP_NONE),
            ramp(alignment, ALIGNMENT_NONE, ALIGNMENT_FULL),
        )

        return FluencyMeasuresModel(
            words = words.size,
            syllables = nuclei.size,
            totalMs = totalMs,
            phonationMs = phonationMs,
            speechRate = nuclei.size * 1000f / totalMs,
            articulationRate = nuclei.size * 1000f / phonationMs,
            phonationTimeRatio = phonationMs.toFloat() / totalMs,
            meanLengthOfRun = nuclei.size.toFloat() / (pauses.size + 1),
            pauses = pauses,
            rhythmNpvi = npvi(nuclei, pauses)?.toFloat(),
            pitchRangeSemitones = range?.toFloat(),
            finalPitchChangeSemitones = contour?.first?.toFloat(),
            finalPitchLevelSemitones = contour?.second?.toFloat(),
            finalPitch = contour?.let { direction(it.first, it.second) },
            snrDb = snrDb.toFloat(),
            clippedRatio = clipped.toFloat(),
            alignmentConfidence = alignment.toFloat(),
            confidence = confidence.toFloat(),
        )
    }

    /**
     * Judges a learner's take. [level] is the unit's CEFR level ("A1".."C1"; an
     * unknown one is judged as A1, the most lenient). [completeness] is the
     * take's `ScoringResult.completeness`. [reference] is [measure] of the
     * reference recording of the same sentence; without it pace is judged
     * against [GENERIC_ARTICULATION_RATE] and the final pitch is not judged.
     */
    fun assess(
        text: String,
        expectedIpa: String,
        timings: List<PhoneTimingModel>,
        pcm: FloatArray,
        sampleRate: Int,
        level: String,
        completeness: Int = 100,
        reference: FluencyMeasuresModel? = null,
    ): SentenceFluencyModel {
        val words = PhoneticComparator.referenceWords(expectedIpa)
        if (words.size < MIN_WORDS || syllables(words) < MIN_SYLLABLES) return SentenceFluencyModel(FluencyStatusModel.TOO_SHORT)
        if (completeness < ProsodyBonus.MIN_COMPLETENESS) return SentenceFluencyModel(FluencyStatusModel.INCOMPLETE)
        val measures = measure(text, expectedIpa, timings, pcm, sampleRate)
            ?: return SentenceFluencyModel(FluencyStatusModel.NOT_ALIGNED)
        if (measures.confidence < MIN_CONFIDENCE) {
            return SentenceFluencyModel(FluencyStatusModel.UNRELIABLE, confidence = measures.confidence, measures = measures)
        }

        val tier = LEVELS.indexOf(level.trim().uppercase()).coerceAtLeast(0)
        val model = reference?.takeIf { it.confidence >= MIN_CONFIDENCE && it.syllables == measures.syllables }

        // A pause the reference makes at the same place is the sentence's, not the learner's.
        val breaks = measures.pauses
            .filter { it.location == PauseLocationModel.WITHIN_WORD || it.location == PauseLocationModel.WITHIN_PHRASE }
            .filter { pause -> model?.pauses.orEmpty().none { it.location == pause.location && it.wordIndex == pause.wordIndex } }
            .sortedByDescending { it.durationMs }
        val paceRatio = measures.articulationRate / (model?.articulationRate ?: GENERIC_ARTICULATION_RATE)
        val slow = paceRatio < PACE_FLOOR[tier]

        val band = when {
            breaks.size * 10f / measures.syllables > BREAKS_PER_10_SYLLABLES[tier] -> FluencyBandModel.HALTING
            breaks.isNotEmpty() || slow -> FluencyBandModel.STEADY
            else -> FluencyBandModel.FLOWING
        }

        fun pause(p: FluencyPauseModel) = FluencyObservationModel(
            code = if (p.location == PauseLocationModel.WITHIN_WORD) FluencyObservationCode.PAUSE_INSIDE_WORD else FluencyObservationCode.PAUSE_INSIDE_PHRASE,
            wordIndex = p.wordIndex,
            durationMs = p.durationMs,
        )
        val observations = listOfNotNull(
            breaks.getOrNull(0)?.let(::pause),
            if (!slow) null else FluencyObservationModel(
                code = if (model != null) FluencyObservationCode.SLOWER_THAN_MODEL else FluencyObservationCode.SLOW_PACE,
                ratio = paceRatio,
            ),
            finalPitchObservation(measures, model),
            breaks.getOrNull(1)?.let(::pause),
        ).take(MAX_OBSERVATIONS)

        return SentenceFluencyModel(FluencyStatusModel.MEASURED, band, measures.confidence, measures, observations)
    }

    /** Only a clear opposite movement is an observation: a level ending is never called wrong. */
    private fun finalPitchObservation(measures: FluencyMeasuresModel, model: FluencyMeasuresModel?): FluencyObservationModel? {
        val expected = model?.finalPitch ?: return null
        val actual = measures.finalPitch ?: return null
        if (expected == PitchDirectionModel.LEVEL || actual == PitchDirectionModel.LEVEL || expected == actual) return null
        return FluencyObservationModel(
            code = FluencyObservationCode.FINAL_PITCH,
            wordIndex = measures.words - 1,
            expectedPitch = expected,
            actualPitch = actual,
        )
    }

    /**
     * Where a pause fell. The aligner splits the silence between two sounds at
     * its middle, so the boundary a pause belongs to is the one inside it, or
     * failing that the nearest. The learner gets the benefit of the doubt: a
     * word boundary wins, and so does one a single sound away, because the
     * aligner often hears a word's first or last sound on the far side of a
     * pause. A pause is inside a word only with two of its sounds on each side,
     * and inside a word group only more than two sounds away from punctuation.
     */
    private fun locate(
        startMs: Int,
        endMs: Int,
        timings: List<PhoneTimingModel>,
        wordOfPhone: List<Int>,
        breaks: BooleanArray?,
    ): FluencyPauseModel {
        val boundaries = 0 until timings.size - 1
        val middle = (startMs + endMs) / 2
        val inside = boundaries.filter { timings[it].endMs in startMs..endMs }
            .ifEmpty { listOfNotNull(boundaries.minByOrNull { abs(timings[it].endMs - middle) }) }
        val between = inside.firstNotNullOfOrNull { k ->
            when {
                wordOfPhone[k] != wordOfPhone[k + 1] -> k
                k > 0 && wordOfPhone[k - 1] != wordOfPhone[k] -> k - 1
                k + 2 < timings.size && wordOfPhone[k + 2] != wordOfPhone[k + 1] -> k + 1
                else -> null
            }
        }
        // A one- or two-sound word beside punctuation is often heard on the wrong side of the pause.
        val punctuated = between?.let { gap ->
            (gap - 2..gap + 2).firstOrNull { it in boundaries && wordOfPhone[it] != wordOfPhone[it + 1] && breaks?.get(wordOfPhone[it]) == true }
        }
        val word = wordOfPhone[punctuated ?: between ?: inside.firstOrNull() ?: 0]
        val location = when {
            between == null -> PauseLocationModel.WITHIN_WORD
            breaks == null -> PauseLocationModel.BETWEEN_WORDS
            breaks[word] -> PauseLocationModel.PHRASE_BOUNDARY
            else -> PauseLocationModel.WITHIN_PHRASE
        }
        return FluencyPauseModel(startMs, endMs - startMs, location, word)
    }

    /**
     * For each word, whether punctuation follows it. Words are the text's tokens
     * with a letter or digit, as in [FeedbackAssembler]; null when they do not
     * pair one to one with the reference's words.
     */
    internal fun phraseBreaks(text: String, wordCount: Int): BooleanArray? {
        val spans = Regex("\\S+").findAll(text).filter { span -> span.value.any { it.isLetterOrDigit() } }.toList()
        if (spans.size != wordCount) return null
        return BooleanArray(wordCount) { i ->
            if (i == wordCount - 1) return@BooleanArray true
            val from = spans[i].range.first + spans[i].value.indexOfLast { it.isLetterOrDigit() } + 1
            val to = spans[i + 1].range.first + spans[i + 1].value.indexOfFirst { it.isLetterOrDigit() }
            text.substring(from, to).any { !it.isWhitespace() && it != '\'' && it != '’' }
        }
    }

    /** Vowel nuclei in order: one per vowel, a diphthong the model knows counting once. */
    private fun nuclei(words: List<List<PhoneticComparator.ReferencePhone>>, timings: List<PhoneTimingModel>): List<Nucleus> {
        val out = ArrayList<Nucleus>()
        var offset = 0
        for (word in words) {
            var k = 0
            while (k < word.size) {
                if (!PhoneticInventory.isVowel(word[k].phone)) {
                    k++
                    continue
                }
                val last = if (k + 1 < word.size && word[k].phone + word[k + 1].phone in PhoneticComparator.DIPHTHONGS) k + 1 else k
                out += Nucleus(timings[offset + k].startMs, timings[offset + last].endMs)
                k = last + 1
            }
            offset += word.size
        }
        return out
    }

    private fun syllables(words: List<List<PhoneticComparator.ReferencePhone>>): Int =
        nuclei(words, List(words.sumOf { it.size }) { PhoneTimingModel("", 0, 0, 0f) }).size

    /** nPVI of successive nucleus durations, pause time taken out of the nuclei it was split into. */
    private fun npvi(nuclei: List<Nucleus>, pauses: List<FluencyPauseModel>): Double? {
        if (nuclei.size < 3) return null
        val durations = nuclei.map { n ->
            val paused = pauses.sumOf { max(0, min(n.endMs, it.startMs + it.durationMs) - max(n.startMs, it.startMs)) }
            (n.endMs - n.startMs - paused).coerceAtLeast(0).toDouble()
        }
        val terms = durations.zipWithNext { a, b -> if (a + b <= 0.0) 0.0 else abs(a - b) / ((a + b) / 2) }
        return 100.0 * terms.average()
    }

    /** (change across the stretch, level of its end), in semitones, from voiced frames in order. */
    private fun contour(semitones: List<Double>): Pair<Double, Double>? {
        if (semitones.size < MIN_CONTOUR_FRAMES) return null
        val median = semitones.sorted()[semitones.size / 2]
        val clean = semitones.filter { abs(it - median) <= OCTAVE_OUTLIER_SEMITONES }
        if (clean.size < MIN_CONTOUR_FRAMES) return null
        val third = clean.size / 3
        val end = clean.takeLast(third).average()
        return end - clean.take(third).average() to end
    }

    private fun direction(change: Double, level: Double): PitchDirectionModel = when {
        change >= RISE_CHANGE_SEMITONES && level >= RISE_LEVEL_SEMITONES -> PitchDirectionModel.RISE
        change <= FALL_CHANGE_SEMITONES && level <= FALL_LEVEL_SEMITONES -> PitchDirectionModel.FALL
        else -> PitchDirectionModel.LEVEL
    }

    private fun ramp(value: Double, zero: Double, one: Double): Double = ((value - zero) / (one - zero)).coerceIn(0.0, 1.0)
}
