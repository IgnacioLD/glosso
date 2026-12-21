package com.glosso.app.course

import androidx.compose.runtime.Composable
import com.glosso.app.resources.*
import com.glosso.engine.model.FluencyBandModel
import com.glosso.engine.model.FluencyObservationCode
import com.glosso.engine.model.FluencyObservationModel
import com.glosso.engine.model.FluencyStatusModel
import com.glosso.engine.model.PitchDirectionModel
import com.glosso.engine.model.PronunciationFeedback
import org.jetbrains.compose.resources.stringResource

/*
 * How a take's fluency (`SentenceFluency`) is said to the learner: its band in plain words
 * and at most one thing to try, under the pronunciation result of a course speaking step.
 */

/** Off: a final pitch read off one take is not evidence enough to tell a learner their intonation was wrong. */
const val FLUENCY_SAYS_FINAL_PITCH = false

/** What is said about a take: its [band], and one [observation] with the [word] it points at, when there is one. */
data class FluencyLine(val band: FluencyBandModel, val observation: FluencyObservationModel? = null, val word: String? = null)

/**
 * What to say about [feedback]'s fluency, or null to say nothing: an older server sent none,
 * or the take was too short, incomplete, not aligned or too unsure to judge.
 */
fun fluencyLine(feedback: PronunciationFeedback, saysFinalPitch: Boolean = FLUENCY_SAYS_FINAL_PITCH): FluencyLine? {
    val fluency = feedback.sentenceFluency?.takeIf { it.status == FluencyStatusModel.MEASURED } ?: return null
    val band = fluency.band ?: return null
    val observation = fluency.observations.firstOrNull { saysFinalPitch || it.code != FluencyObservationCode.FINAL_PITCH }
    val word = observation?.wordIndex?.let(feedback.words::getOrNull)?.text?.trim { !it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() }
    return FluencyLine(band, observation, word)
}

/** The fluency line of a take as the learner reads it, or null when there is nothing to say. */
@Composable
internal fun fluencyText(feedback: PronunciationFeedback): String? {
    val line = fluencyLine(feedback) ?: return null
    val band = stringResource(
        when (line.band) {
            FluencyBandModel.FLOWING -> Res.string.fluency_flowing
            FluencyBandModel.STEADY -> Res.string.fluency_steady
            FluencyBandModel.HALTING -> Res.string.fluency_halting
        },
    )
    val word = line.word
    val observation = when (line.observation?.code) {
        null -> null
        FluencyObservationCode.PAUSE_INSIDE_WORD -> word?.let { stringResource(Res.string.fluency_pause_word, it) }
        FluencyObservationCode.PAUSE_INSIDE_PHRASE ->
            if (word != null) stringResource(Res.string.fluency_pause_after, word) else stringResource(Res.string.fluency_pause_group)
        FluencyObservationCode.SLOWER_THAN_MODEL -> stringResource(Res.string.fluency_slower_than_model)
        FluencyObservationCode.SLOW_PACE -> stringResource(Res.string.fluency_slow)
        FluencyObservationCode.FINAL_PITCH -> when (line.observation.expectedPitch) {
            PitchDirectionModel.RISE -> stringResource(Res.string.fluency_pitch_rise)
            PitchDirectionModel.FALL -> stringResource(Res.string.fluency_pitch_fall)
            else -> null
        }
    }
    return listOfNotNull(band, observation).joinToString(" ")
}
