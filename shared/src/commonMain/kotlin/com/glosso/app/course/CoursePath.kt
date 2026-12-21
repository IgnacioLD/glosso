package com.glosso.app.course

/** A unit's steps, in teaching order (Glossaria's PEDAGOGIA.md). */
val COURSE_STEPS = listOf("episode", "discover", "explanation", "practice", "sound", "rehearsal", "task", "fluency")

/** Steps a unit offers but never asks for: eight in a row is too much to face. */
val EXTRA_STEPS = listOf("discover", "fluency", "task")

/** The steps that make the unit: what Today proposes and what its progress counts. */
val CORE_STEPS = COURSE_STEPS - EXTRA_STEPS.toSet()

/**
 * What the learner says aloud in the mission while there is no tutor to talk to: their
 * own lines of the rehearsal, as modelled (the first wording when a line offers two).
 */
fun missionLines(unit: CourseUnit): List<String> = unit.rehearsal.lines
    .filter { it.speaker == "you" }
    .mapNotNull { it.model?.substringBefore(" / ")?.trim()?.takeIf(String::isNotEmpty) }
    .distinct()

/** The step [step] leads on to: the next core one; an extra, or the last core step, leads back to the unit. */
fun stepAfter(step: String): String? = CORE_STEPS.getOrNull(CORE_STEPS.indexOf(step) + 1).takeIf { step in CORE_STEPS }

/**
 * Where a unit stands for this learner: [number] within its level, [done] of [total] core steps, the first step left.
 * [skipped] is a unit below the level the learner was placed at: open, but not proposed.
 */
data class UnitState(
    val unit: UnitOutline,
    val number: Int,
    val done: Int,
    val total: Int,
    val open: Boolean,
    val next: String?,
    val skipped: Boolean = false,
) {
    val finished: Boolean get() = done >= total
}

/** A unit is passed when every core step is done: the rehearsal alone, reached by a tap, does not open the next one. */
fun unitPassed(unit: String, done: (unit: String, step: String) -> Boolean): Boolean = CORE_STEPS.all { done(unit, it) }

/**
 * Units open in order: the first always, each next one once the one before is passed.
 * Every unit below [start], the level the learner was placed at, counts as passed for that,
 * and so does every unit before [startUnit], the one a jump test opened.
 */
fun unitStates(
    units: List<UnitOutline>,
    done: (unit: String, step: String) -> Boolean,
    start: String? = null,
    startUnit: String? = null,
): List<UnitState> {
    // The levels are the syllabus's own, in its order; a start level it does not have is its beginning.
    val levels = units.map { it.level }.distinct()
    val startIndex = levels.indexOf(start).coerceAtLeast(0)
    val jumped = units.indexOfFirst { it.id == startUnit }
    var previousPassed = true
    val numbers = HashMap<String, Int>()
    return units.mapIndexed { i, unit ->
        val number = (numbers[unit.level] ?: 0) + 1
        numbers[unit.level] = number
        val below = levels.indexOf(unit.level) < startIndex || i < jumped
        UnitState(
            unit, number, CORE_STEPS.count { done(unit.id, it) }, CORE_STEPS.size, open = previousPassed || below,
            next = CORE_STEPS.firstOrNull { !done(unit.id, it) },
            skipped = below,
        )
            .also { previousPassed = below || unitPassed(unit.id, done) }
    }
}

/** What Today proposes: the first open unit with a step left, and that step; units placed past are left out. Null when the course is done. */
fun nextStep(states: List<UnitState>): Pair<UnitState, String>? =
    states.firstNotNullOfOrNull { s -> s.next?.takeIf { s.open && !s.skipped }?.let { s to it } }

/** The asset path of a unit's file inside its language folder: "a1-u01" of A1 is "A1/u01.json". */
fun unitFile(unit: UnitOutline): String = "${unit.level}/${unit.id.substringAfterLast('-')}.json"

/**
 * The course folders to try, in order: the interface language, then English.
 * A learner whose language has no course gets the English one.
 */
fun courseLanguages(uiLanguage: String): List<String> = listOf(baseLanguage(uiLanguage), FALLBACK_LANGUAGE).distinct()

const val FALLBACK_LANGUAGE = "en"

private fun baseLanguage(tag: String): String = tag.substringBefore('-').lowercase()

/** The course Glosso had first. Its files and keys carry no course name, so an install from before the others keeps what it has. */
const val FIRST_COURSE = "en"

/** The languages taught as a course, each served under its own content folder; any other keeps Glosso's themed lessons. */
val COURSES = setOf(FIRST_COURSE, "ru")

/**
 * The course a learner of [target] gets under the interface [uiLanguage], or null: the themed lessons.
 * Only the English course is also written in the language it teaches, so a Russian speaker
 * who picks Russian has no course to follow.
 */
fun courseFor(target: String, uiLanguage: String): String? =
    target.takeIf { it in COURSES && (it == FIRST_COURSE || it != baseLanguage(uiLanguage)) }

/** Whether [typed] comes from the wrong keyboard for [course]: Russian is written in Cyrillic, and this has Latin letters and not one Cyrillic. */
fun needsCyrillic(course: String, typed: String): Boolean =
    course == "ru" && typed.any { it in 'a'..'z' || it in 'A'..'Z' } && typed.none { it in '\u0400'..'\u04FF' }

/** The store key [name] as [course] keeps it: the first course's as it always was. */
fun courseKey(name: String, course: String): String = if (course == FIRST_COURSE) name else "${name}_$course"

/** The key of a clip in [CourseUnit.clips]; [slow] is the 0.75 reading only episodes have. */
fun clipKey(speaker: String, text: String, slow: Boolean = false): String = "$speaker|${if (slow) "0.75" else "1"}|$text"

/** A diagram row read as one sentence: "What" + "'s" + "your name?" is "What's your name?". */
fun sentence(row: List<Piece>): String = row.joinToString(" ") { it.text }.replace(" '", "'")

/** How an exercise is answered. */
enum class ExerciseKind { CHOICE, WRITTEN, ORDER, SPOKEN }

fun kindOf(e: Exercise): ExerciseKind = when (e.type) {
    "interpret", "discriminate" -> ExerciseKind.CHOICE
    "order" -> ExerciseKind.ORDER
    "shadow", "speak" -> ExerciseKind.SPOKEN
    else -> ExerciseKind.WRITTEN
}

/** The competence an answer counts for in the learner's profile (a `SkillDimension` name). */
fun skillOf(e: Exercise): String? = when (e.type) {
    "interpret", "discriminate", "dictation" -> "COMPREHENSION"
    "gap", "transform", "find_error", "order" -> "GRAMMAR"
    "trap" -> "VOCABULARY"
    else -> null
}

/**
 * The practice step's queue: the core ladder, plus one extra exercise of the same
 * tag right after each mistake. Nothing else is added: a learner who gets it right
 * does only the core. Spoken items are never graded, so never chosen as an extra.
 */
data class Ladder(val queue: List<Exercise>, val index: Int = 0) {
    val current: Exercise get() = queue[index]
    val last: Boolean get() = index == queue.lastIndex

    /** The queue after the current item was answered. */
    fun answered(correct: Boolean, extra: List<Exercise>): Ladder {
        if (correct) return this
        val served = queue.map { it.id }.toSet()
        val next = extra.firstOrNull { it.tag == current.tag && it.id !in served && kindOf(it) != ExerciseKind.SPOKEN }
            ?: return this
        return copy(queue = queue.toMutableList().apply { add(index + 1, next) })
    }

    fun advanced(): Ladder = if (last) this else copy(index = index + 1)

    companion object {
        fun of(unit: CourseUnit) = Ladder(unit.exercises)
    }
}

/** A keyboard without accents is not a mistake: "cafe" is "café". Nor is a Russian "е" for "ё", as Russians write it. */
private val UNACCENTED: Map<Char, Char> =
    "áàâäãåÁÀÂÄÃÅ".associateWith { 'a' } + "éèêëÉÈÊË".associateWith { 'e' } + "íìîïÍÌÎÏ".associateWith { 'i' } +
        "óòôöõÓÒÔÖÕ".associateWith { 'o' } + "úùûüÚÙÛÜ".associateWith { 'u' } + "ñÑ".associateWith { 'n' } + "çÇ".associateWith { 'c' } +
        "ёЁ".associateWith { 'е' }

/** The acute accent Russian teaching texts put on the stressed vowel: a reading aid, never typed. */
private const val STRESS_MARK = "\u0301"

/**
 * Whether a typed answer is one of the accepted ones. Case, spacing, accents, curly apostrophes and
 * punctuation do not count; apostrophes do, they are spelling ("I'm", "don't").
 */
fun matches(typed: String, accepted: List<String>): Boolean {
    val mine = normalizeAnswer(typed)
    return mine.isNotEmpty() && accepted.any { normalizeAnswer(it) == mine }
}

fun normalizeAnswer(text: String): String = text
    .replace('’', '\'').replace('‘', '\'')
    .replace(STRESS_MARK, "")
    .map { UNACCENTED[it] ?: it }.joinToString("")
    .replace(Regex("[.,;:!?¿¡\"“”«»]"), " ")
    .lowercase()
    .replace(Regex("\\s+"), " ")
    .trim()

/*
 * A test asks what the learner knows, not how they type: there "I am" and "I'm" are the
 * same answer, a forgotten apostrophe ("dont") is not a mistake, and a hyphen is spacing.
 * Practice stays with [matches]: a unit that teaches the short forms must be able to ask for them.
 */

private val NOT_FORMS = mapOf("can't" to "can not", "cannot" to "can not", "won't" to "will not", "shan't" to "shall not")
private val ENDINGS = mapOf("'m" to " am", "'re" to " are", "'ve" to " have", "'ll" to " will")

/** Short forms typed without their apostrophe; words that are also something else ("ill", "were", "well", "id") are left alone. */
private val BARE = listOf(
    "im", "ive", "youre", "youve", "youll", "theyre", "theyve", "theyll", "weve", "hes", "shes", "thats", "whats", "theres",
    "dont", "doesnt", "didnt", "isnt", "arent", "wasnt", "werent", "havent", "hasnt", "hadnt", "wouldnt", "shouldnt", "couldnt",
    "mustnt", "cant",
).associateWith { word ->
    when {
        word.endsWith("nt") -> word.dropLast(1) + "'t"
        word == "im" -> "i'm"
        word.endsWith("ve") -> word.dropLast(2) + "'ve"
        word.endsWith("re") -> word.dropLast(2) + "'re"
        word.endsWith("ll") -> word.dropLast(2) + "'ll"
        else -> word.dropLast(1) + "'s"
    }
}

/**
 * The ways one word can be read written out in full: "it's" is "it is" or "it has", "Tom's" may also be Tom's own.
 * These are English short forms: a word with no Latin letter (Russian) is read as written.
 */
private fun readings(word: String): List<String> {
    if (word.none { it in 'a'..'z' }) return listOf(word)
    val w = BARE[word] ?: word
    NOT_FORMS[w]?.let { return listOf(it) }
    if (w == "let's") return listOf("let us")
    if (w == "its") return listOf("its", "it is", "it has")
    if (w.endsWith("n't")) return listOf(w.dropLast(3) + " not")
    ENDINGS.forEach { (short, long) -> if (w.endsWith(short)) return listOf(w.dropLast(short.length) + long) }
    if (w.endsWith("'s")) return w.dropLast(2).let { listOf("$it is", "$it has", w) }
    if (w.endsWith("'d")) return w.dropLast(2).let { listOf("$it would", "$it had") }
    return listOf(w)
}

/** Every full reading of [text], short forms written out; capped, a sentence has few of them. */
internal fun fullReadings(text: String): Set<String> {
    val words = normalizeAnswer(text.replace(Regex("[-\u2010-\u2015]"), " ")).split(" ").filter { it.isNotEmpty() }
    return words.fold(listOf("")) { soFar, word ->
        soFar.flatMap { head -> readings(word).map { if (head.isEmpty()) it else "$head $it" } }.take(64)
    }.toSet()
}

/** [matches] for a test: short and long forms, a missing apostrophe and hyphens do not count. */
fun matchesLoosely(typed: String, accepted: List<String>): Boolean {
    val mine = fullReadings(typed)
    return normalizeAnswer(typed).isNotEmpty() && accepted.any { answer -> fullReadings(answer).any { it in mine } }
}

/**
 * The order the word chips of an order exercise are offered in: the content lists
 * them in a fixed order that is sometimes close to the answer, so pick, among a few
 * shuffles, one that keeps the fewest neighbours of the first accepted answer
 * together and never reads as an accepted answer.
 */
fun scrambledOrder(words: List<String>, answers: List<String>, random: kotlin.random.Random = kotlin.random.Random): List<Int> {
    if (words.size < 2) return words.indices.toList()
    val answer = normalizeAnswer(answers.firstOrNull().orEmpty()).split(" ")
    val pairs = answer.zipWithNext().toSet()
    fun score(order: List<Int>): Int {
        if (matches(order.joinToString(" ") { words[it] }, answers)) return Int.MAX_VALUE
        return order.zipWithNext().count { (a, b) -> normalizeAnswer(words[a]) to normalizeAnswer(words[b]) in pairs }
    }
    return List(24) { words.indices.shuffled(random) }.minBy(::score)
}
