package com.glosso.engine.lesson

import com.glosso.engine.model.MatchStatusModel
import com.glosso.engine.model.PhonemeMatchModel
import com.glosso.engine.model.PronunciationFeedback

/**
 * Whether a take said from memory was the phrase that was asked for. A learner
 * who says something else has a recall problem, not a pronunciation one: that
 * take must not be shown as a pronunciation score nor folded into the sound
 * profile, where every expected phone would count as a miss.
 */
enum class RecallVerdict {
    /** The phrase, close enough to judge its pronunciation. */
    RECALLED,

    /** Part of the phrase: some of it was missing or different. */
    PARTIAL,

    /** Another phrase, or too little of this one to judge. */
    NOT_THAT_PHRASE;

    /** Only a recalled or partly recalled phrase says something about the learner's sounds. */
    val judgesPronunciation: Boolean get() = this != NOT_THAT_PHRASE

    companion object {
        const val RECALLED_AT = 0.75
        const val PARTIAL_AT = 0.45

        /** How the aligner writes the missing side of a sound that was added or dropped. */
        private const val GAP = "-"

        /**
         * From the alignment of the take against the phrase: the share of the
         * expected phones that were heard, exactly or as a close sound. Sounds
         * added inside the phrase count against it, because another phrase only
         * matches here and there; those before or after it ("well, ...") do not.
         * The thresholds are a first setting, not calibrated on learner takes.
         */
        fun of(feedback: PronunciationFeedback): RecallVerdict {
            val heard = heardShare(feedback.alignment)
            return when {
                heard >= RECALLED_AT -> RECALLED
                heard >= PARTIAL_AT -> PARTIAL
                else -> NOT_THAT_PHRASE
            }
        }

        /**
         * The best share over every stretch of the take, as a sound added before
         * the phrase can pass for its first one. What the stretch leaves out of
         * the phrase still counts as not heard.
         */
        private fun heardShare(alignment: List<PhonemeMatchModel>): Double {
            val matches = alignment.filter { it.expected.isNotBlank() }
            val phrase = matches.count { it.expected != GAP }
            var best = 0.0
            for (start in matches.indices) {
                var heard = 0
                var added = 0
                for (end in start until matches.size) {
                    val match = matches[end]
                    if (match.expected == GAP) added++ else if (match.status != MatchStatusModel.MISSED) heard++
                    if (heard > 0) best = maxOf(best, heard.toDouble() / (phrase + added))
                }
            }
            return best
        }
    }
}
