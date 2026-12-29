package com.glosso.app

import androidx.compose.runtime.Composable
import com.glosso.app.resources.*
import com.glosso.engine.model.LanguagePacks
import com.glosso.engine.model.MatchStatusModel
import com.glosso.engine.model.PhonemeErrorModel
import com.glosso.engine.model.PronunciationFeedback
import com.glosso.engine.phonetics.ErrorRules
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Plain-language explanation of a target sound, so the feedback never leaves two
 * bare IPA symbols side by side. The phoneme is the key; the written IPA stays as
 * a support line for the learner who wants it (directriz de feedback: decir que
 * sonido es, como se articula y una palabra ancla, sin tecnicismos).
 *
 * Model symbols are scoped to a target language. Only the interface locale
 * decides which translation of the selected instruction to render.
 */
internal object SoundGuide {
    fun guideFor(phoneme: String, language: String): StringResource? {
        val phone = phoneme.removeSuffix("ː")
        return when (LanguagePacks.byCodeOrNull(language)?.code) {
            "en" -> english(phone)
            "fr" -> french(phone)
            "de" -> german(phoneme)
            "ru" -> russian(phone)
            "es" -> spanish(phone)
            else -> null
        }
    }

    private fun english(phone: String) = when (phone) {
        "θ" -> Res.string.sound_guide_theta
        "ð" -> Res.string.sound_guide_eth
        "s" -> Res.string.sound_guide_s
        "z" -> Res.string.sound_guide_z
        "ʃ" -> Res.string.sound_guide_sh
        "tʃ" -> Res.string.sound_guide_ch
        "dʒ" -> Res.string.sound_guide_j
        "ɹ", "r" -> Res.string.sound_guide_r
        "l" -> Res.string.sound_guide_l
        "w" -> Res.string.sound_guide_w
        "v" -> Res.string.sound_guide_v
        "b" -> Res.string.sound_guide_b
        "ŋ" -> Res.string.sound_guide_ng
        "n" -> Res.string.sound_guide_n
        "ɪ" -> Res.string.sound_guide_ih
        "i" -> Res.string.sound_guide_iy
        "æ" -> Res.string.sound_guide_ae
        "ɛ" -> Res.string.sound_guide_eh
        "ʌ" -> Res.string.sound_guide_ah
        "ɑ" -> Res.string.sound_guide_aa
        "ʊ" -> Res.string.sound_guide_uh
        "u" -> Res.string.sound_guide_uw
        "ɔ" -> Res.string.sound_guide_ao
        "oʊ" -> Res.string.sound_guide_ow
        "eɪ" -> Res.string.sound_guide_ey
        "h" -> Res.string.sound_guide_h
        else -> null
    }

    private fun french(phone: String) = when (phone) {
        "w" -> Res.string.sound_guide_glide
        "ɑ̃" -> Res.string.sound_guide_an
        "ɔ̃" -> Res.string.sound_guide_on
        "ɛ̃" -> Res.string.sound_guide_in
        "œ̃" -> Res.string.sound_guide_un
        "y" -> Res.string.sound_guide_y
        "ø" -> Res.string.sound_guide_eu_closed
        "œ" -> Res.string.sound_guide_eu_open
        "ʁ" -> Res.string.sound_guide_r_fr
        "ʒ" -> Res.string.sound_guide_zh
        "ɲ" -> Res.string.sound_guide_gn
        "ɥ" -> Res.string.sound_guide_ui
        "ə" -> Res.string.sound_guide_schwa
        else -> sharedGuide(phone)
    }

    private fun german(phone: String) = when (phone) {
        "yː", "y" -> Res.string.sound_guide_front_round
        "ʏ" -> Res.string.sound_guide_front_round_short
        "øː", "ø" -> Res.string.sound_guide_de_oe
        "œ" -> Res.string.sound_guide_de_oe_short
        "iː", "uː", "oː", "eː" -> Res.string.sound_guide_long_close
        "ɪ", "ʊ", "ɔ", "ɛ" -> Res.string.sound_guide_short_open
        "ɑː", "aː" -> Res.string.sound_guide_de_long_a
        "a" -> Res.string.sound_guide_de_short_a
        "ɜ", "ɐ" -> Res.string.sound_guide_de_er
        "ə" -> Res.string.sound_guide_de_e
        "ç" -> Res.string.sound_guide_ich
        "h" -> Res.string.sound_guide_air_h
        else -> sharedGuide(phone)
    }

    private fun russian(phone: String) = when (phone) {
        "y", "ɨ" -> Res.string.sound_guide_ru_y
        "ʑ", "ʲ" -> Res.string.sound_guide_ru_soft
        "ʃ", "ʂ" -> Res.string.sound_guide_ru_sh
        "ʒ", "ʐ" -> Res.string.sound_guide_ru_zh
        "ɕ" -> Res.string.sound_guide_ru_shch
        "ɭ", "ɫ" -> Res.string.sound_guide_ru_hard_l
        "ʌ" -> Res.string.sound_guide_ru_reduced
        "ɵ" -> Res.string.sound_guide_ru_yo
        else -> if (phone.endsWith("ʲ")) Res.string.sound_guide_ru_soft else sharedGuide(phone)
    }

    private fun spanish(phone: String) = when (phone) {
        "r" -> Res.string.sound_guide_es_rr
        "ɾ" -> Res.string.sound_guide_es_tap
        "θ" -> Res.string.sound_guide_es_z
        "β" -> Res.string.sound_guide_soft_b
        "ð" -> Res.string.sound_guide_soft_d
        "ɣ" -> Res.string.sound_guide_soft_g
        else -> sharedGuide(phone)
    }

    // Articulation only. These instructions never cite another language's words.
    private fun sharedGuide(phone: String) = when (phone) {
        "b" -> Res.string.sound_guide_lip_stop
        "v" -> Res.string.sound_guide_lip_teeth
        "s" -> Res.string.sound_guide_hiss
        "z" -> Res.string.sound_guide_buzz
        "ʃ" -> Res.string.sound_guide_sh_air
        "x" -> Res.string.sound_guide_back_friction
        "ŋ" -> Res.string.sound_guide_nasal_back
        "n" -> Res.string.sound_guide_nasal_front
        "ɲ" -> Res.string.sound_guide_nasal_palatal
        "i" -> Res.string.sound_guide_high_front
        "u" -> Res.string.sound_guide_high_back
        else -> null
    }

    @Composable
    fun text(phoneme: String, language: String): String? =
        guideFor(phoneme, language)?.let { stringResource(it) }
}

/** Contrast examples are vocabulary aids, never a transcript of the recording. */
internal data class SoundPair(val wrongWord: String?, val rightWord: String?)

/** Resolve locally even for feedback saved or served by an older version. */
internal fun soundPair(error: PhonemeErrorModel, language: String): SoundPair {
    val examples = ErrorRules.ruleFor(error.phoneme, error.actual, language)?.examples.orEmpty()
    return SoundPair(if (error.actual == null) null else examples.getOrNull(1), examples.firstOrNull())
}

/**
 * A soft sign is a feature of the preceding consonant. Older servers return
 * the marker alone and omit word indices from the alignment. Recover the
 * consonant only if there is exactly one missed marker in the whole take.
 */
internal fun PronunciationFeedback.practiceErrors(language: String): List<PhonemeErrorModel> {
    if (language == "fr") return errors.filterNot { it.phoneme == "ə" && it.actual == null }
    if (language != "ru" || errors.none { it.phoneme == "ʲ" }) return errors
    val index = alignment.indices.singleOrNull {
        val match = alignment[it]
        match.expected == "ʲ" && match.actual == "-" && match.status == MatchStatusModel.MISSED
    } ?: return errors
    val consonant = alignment.getOrNull(index - 1) ?: return errors
    val target = consonant.expected + "ʲ"
    if (target !in LanguagePacks.RUSSIAN.phonemeInventory || consonant.actual == "-") return errors
    return errors.map { if (it.phoneme == "ʲ") it.copy(phoneme = target) else it }
}
