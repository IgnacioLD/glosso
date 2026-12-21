package com.glosso.engine.model

import kotlinx.serialization.Serializable

/** Where a silent pause fell, read off the forced alignment and the text's punctuation. */
@Serializable
enum class PauseLocationModel {
    /** Between two sounds of the same word. */
    WITHIN_WORD,

    /** Between two words with no punctuation between them: inside a word group. */
    WITHIN_PHRASE,

    /** Between two words separated by punctuation: where a speaker may breathe. */
    PHRASE_BOUNDARY,

    /** Between two words, but the text could not be matched to the reference words. */
    BETWEEN_WORDS,
}

/** One silent pause. [wordIndex] is the word it is inside, or the word it follows. */
@Serializable
data class FluencyPauseModel(
    val startMs: Int,
    val durationMs: Int,
    val location: PauseLocationModel,
    val wordIndex: Int,
)

@Serializable
enum class PitchDirectionModel { RISE, FALL, LEVEL }

/**
 * What was measured on one recording of a sentence (a learner's take or the
 * reference). Syllables are the reference pronunciation's vowel nuclei, not
 * detected ones, so two recordings of one sentence share the count. Times are
 * measured from the first to the last sound: leading and trailing silence is
 * never part of them.
 */
@Serializable
data class FluencyMeasuresModel(
    val words: Int,
    val syllables: Int,
    /** First sound to last sound, pauses included, in ms. */
    val totalMs: Int,
    /** [totalMs] minus the silent pauses, in ms. */
    val phonationMs: Int,
    /** Syllables per second of [totalMs]. */
    val speechRate: Float,
    /** Syllables per second of [phonationMs]. */
    val articulationRate: Float,
    /** [phonationMs] / [totalMs], 0..1. */
    val phonationTimeRatio: Float,
    /** Mean syllables between silent pauses: [syllables] / (pauses + 1). */
    val meanLengthOfRun: Float,
    /** Silent stretches of at least `SentenceFluency.MIN_PAUSE_MS`, in time order. */
    val pauses: List<FluencyPauseModel> = emptyList(),
    /** Normalised pairwise variability of successive vowel-nucleus durations (nPVI-V, 0..200); null under 3 nuclei. */
    val rhythmNpvi: Float? = null,
    /** 10th to 90th percentile of the voiced pitch, in semitones; null without enough voicing. */
    val pitchRangeSemitones: Float? = null,
    /** Pitch at the end of the last word minus pitch at its start, in semitones; null without enough voicing. */
    val finalPitchChangeSemitones: Float? = null,
    /** Pitch at the very end relative to the take's median pitch, in semitones. */
    val finalPitchLevelSemitones: Float? = null,
    /** Direction of the final contour; null when it could not be read. */
    val finalPitch: PitchDirectionModel? = null,
    /** Speech peak over the noise floor in dB, capped at 60. */
    val snrDb: Float,
    /** Share of samples at full scale, 0..1. */
    val clippedRatio: Float,
    /** Mean aligner probability of the reference phones, 0..1. */
    val alignmentConfidence: Float,
    /** How far the numbers above can be trusted, 0..1: the weakest of noise, clipping and alignment. */
    val confidence: Float,
)

/** Overall judgement, relative to the unit's level and to the reference recording. */
@Serializable
enum class FluencyBandModel {
    /** One unbroken delivery at an acceptable pace. */
    FLOWING,

    /** Understandable flow: a break or a slow pace, within what the level allows. */
    STEADY,

    /** Broken up by more pauses inside word groups than the level allows. */
    HALTING,
}

@Serializable
enum class FluencyStatusModel {
    MEASURED,

    /** Too few words or syllables for fluency to exist. */
    TOO_SHORT,

    /** Too much of the sentence was not said for its timing to mean anything. */
    INCOMPLETE,

    /** No usable alignment or audio. */
    NOT_ALIGNED,

    /** Measured, but noise, clipping or an unsure alignment make a judgement unsafe. */
    UNRELIABLE,
}

@Serializable
enum class FluencyObservationCode {
    /** A pause inside word [FluencyObservationModel.wordIndex], [FluencyObservationModel.durationMs] long. */
    PAUSE_INSIDE_WORD,

    /** A pause inside a word group, after word `wordIndex`, `durationMs` long. */
    PAUSE_INSIDE_PHRASE,

    /** Articulation rate is `ratio` times the reference recording's, below what the level asks. */
    SLOWER_THAN_MODEL,

    /** No reference recording: articulation rate is `ratio` times a slow native pace. */
    SLOW_PACE,

    /** The voice went `actualPitch` on word `wordIndex` where the reference goes `expectedPitch`. */
    FINAL_PITCH,
}

/** One thing the learner can act on. The app words it; unused parameters are null. */
@Serializable
data class FluencyObservationModel(
    val code: FluencyObservationCode,
    /** Index into the sentence's words (as in `PronunciationFeedback.words`); null for the whole sentence. */
    val wordIndex: Int? = null,
    val durationMs: Int? = null,
    val ratio: Float? = null,
    val expectedPitch: PitchDirectionModel? = null,
    val actualPitch: PitchDirectionModel? = null,
)

/** The fluency of one take: [band] and [observations] only when [status] is MEASURED. */
@Serializable
data class SentenceFluencyModel(
    val status: FluencyStatusModel,
    val band: FluencyBandModel? = null,
    val confidence: Float = 0f,
    val measures: FluencyMeasuresModel? = null,
    val observations: List<FluencyObservationModel> = emptyList(),
)
