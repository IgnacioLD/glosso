package com.glosso.engine.phonetics

/**
 * A sound as a learner of [accent] reads it. Scoring, the profile and the drills
 * are keyed by the dictionary's American-style phones, which a British textbook
 * writes differently. Where one key covers two British vowels (the /ɑ/ of "cot"
 * and "father"), both are shown.
 */
object AccentSymbols {

    private val BRITISH = mapOf(
        "ɑ" to "ɒ, ɑː",
        "ɔ" to "ɔː, ɒ",
        "i" to "iː",
        "u" to "uː",
        "oʊ" to "əʊ",
        "ɛ" to "e",
        "ɹ" to "r",
        "ɝ" to "ɜː",
        "ɚ" to "ə",
    )

    fun shown(phone: String, accent: String): String =
        when (accent) {
            "en-GB" -> BRITISH[phone] ?: phone
            "ru-RU", "ru" -> if (phone == "ʲ") "Cʲ" else russianIpa(phone)
            "de-DE", "de" -> phone.replace("ɜ", "ɐ")
            else -> phone
        }

    // Only at display time. Scoring, history and drill IDs keep the model alphabet.
    // Replace clusters first so that ч and soft л are never rendered as hard sounds.
    private val shortShcha = Regex("(?<!t)ɕ(?!ː)")

    private fun russianIpa(ipa: String): String = ipa
        .replace("tʃʲ", "tɕ").replace("tʃ", "tɕ")
        .replace("ɭʲ", "lʲ").replace('ɭ', 'ɫ')
        .replace('y', 'ɨ').replace('ʃ', 'ʂ').replace('ʒ', 'ʐ')
        .replace("ʑ", "zʲ").replace("ɕʲ", "ɕ").replace(shortShcha, "ɕː")
        .replace('ʌ', 'ɐ').replace('ɑ', 'a')
}
