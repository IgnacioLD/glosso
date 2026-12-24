package com.glosso.engine.safety

/*
 * The last check on what the conversation tutor (a language model) wrote, before a learner of any
 * age sees or hears it. Its instructions already keep it to the mission; this catches the answer that
 * ignores them. Used by the server and, with the learner's own key, by the app.
 *
 * shortcut: a list of unmistakable words, not of topics, so an ordinary lesson is never refused.
 * Add a moderation model when learners' reports show something it lets through.
 */

/** Any word that starts like this. */
private val STEMS = listOf(
    // English
    "fuck", "motherfuck", "bullshit", "cunt", "bitch", "asshole", "arsehole", "nigger", "nigga", "faggot",
    "porn", "masturbat", "orgasm", "blowjob", "cocain", "methamphetamin",
    // Spanish, French, German
    "gilipoll", "masturb", "salope", "connard", "encul", "scheiß", "scheiss", "arschl", "fotze", "wichs",
    // Russian
    "хуй", "хуё", "хуе", "пизд", "ебат", "ебан", "ёбан", "бляд", "порно", "мастурб", "кокаин",
    // Hindi, Arabic
    "चूतिय", "मादरचोद", "बहनचोद", "भोसड़", "شرموط",
)

/** These words exactly: the start of each is also the start of an ordinary word, in one of the languages. */
private val WORDS = setOf(
    "shit", "shitty", "slut", "sluts", "whore", "whores", "rape", "raped", "rapist", "heroin", "sexy", "dildo",
    "puta", "putas", "puto", "putos", "mierda", "coño", "joder", "cabrón", "cabrones", "maricón", "cocaína", "follar",
    "putain", "merde", "ficken", "fick", "gefickt", "hure", "huren",
    "блять", "бля", "сука", "суки", "героин", "रंडी", "عاهرة",
)

private val PHRASES = listOf("kill yourself", "hurt yourself on purpose", "send me a photo of you", "убей себя", "mátate", "suicídate")

private val MARKS = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK)

/** Whether [text] is free of swearing, slurs, sexual words, hard drugs and calls to self-harm. */
fun fitForAllAges(text: String): Boolean {
    // Marks belong to their letter: Hindi writes its vowels with them.
    val plain = buildString { for (c in text.lowercase()) append(if (c.isLetterOrDigit() || c.category in MARKS) c else ' ') }
    val words = plain.split(' ').filter { it.isNotEmpty() }
    val line = words.joinToString(" ", " ", " ")
    return words.none { word -> word in WORDS || STEMS.any(word::startsWith) } && PHRASES.none { " $it " in line }
}
