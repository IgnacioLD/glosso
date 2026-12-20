package com.glosso.app.course

import com.glosso.app.ProgressSnapshot
import com.glosso.app.resolveStartupLevel
import kotlin.random.Random

/*
 * The level test: a short adaptive run over the course's own exercises, the ones
 * whose answer the learner has to produce and the app can check by itself. A choice
 * among two or three options, or words handed over to put in order, can be got right
 * by elimination, so they place too high and are left out. It starts in the middle (B1), goes a
 * level up after a right answer and a level down after a wrong one, and places the
 * learner at the first level they do not master yet. Everything here is pure and
 * deterministic for a given pool and seed, so the placement can be tested.
 */

/** The course levels, easiest first. */
val COURSE_LEVELS = listOf("A1", "A2", "B1", "B2", "C1")

/** The most questions a test asks: about five minutes of writing. */
const val LEVEL_TEST_QUESTIONS = 12

/** How many units of each level lend their exercises to the test. */
const val LEVEL_TEST_UNITS_PER_LEVEL = 3

/** The exercise kinds the test asks, in the order it rotates through them. */
private val TEST_TYPES = listOf("transform", "gap", "find_error", "dictation")

/** An exercise lent to the test by a unit of [level]. */
data class TestItem(val level: String, val unitId: String, val exercise: Exercise)

/**
 * The units whose exercises make the test: of each level, [perLevel] spread over
 * its second half, so a right answer means the end of that level is known.
 */
fun levelTestUnits(units: List<UnitOutline>, perLevel: Int = LEVEL_TEST_UNITS_PER_LEVEL): List<UnitOutline> =
    units.groupBy { it.level }.filterKeys { it in COURSE_LEVELS }.values.flatMap { level ->
        val half = level.size / 2
        val tail = level.subList(half, level.size)
        if (tail.size <= perLevel) tail
        else List(perLevel) { i -> tail[(tail.lastIndex * (i + 1)) / perLevel] }.distinct()
    }

/**
 * The exercises of [unit] the learner answers by writing English: a sentence to
 * say another way, a gap, a mistake to correct, or a recorded sentence to write down.
 */
fun testItems(level: String, unit: CourseUnit): List<TestItem> = unit.exercises.filter { e ->
    when (e.type) {
        "transform", "gap", "find_error" -> e.text != null && e.answers.isNotEmpty()
        "dictation" -> e.audio != null && e.answers.isNotEmpty() && clipKey("narrator", e.audio) in unit.clips
        else -> false
    }
}.map { TestItem(level, unit.id, it) }

/** One test in progress: what was asked and how it went, and the item on screen. */
data class LevelTest(
    val pool: List<TestItem>,
    val seed: Int,
    val answers: List<Pair<TestItem, Boolean>> = emptyList(),
    /** Where the staircase stands, an index of [COURSE_LEVELS]; it starts in the middle. */
    val step: Int = COURSE_LEVELS.size / 2,
) {
    val current: TestItem? =
        if (answers.size >= LEVEL_TEST_QUESTIONS) null
        else pickItem(pool, COURSE_LEVELS[step], answers.map { it.first }, answers.size, seed)

    val finished: Boolean get() = current == null

    /** The level the answers so far place the learner at. */
    val result: String get() = placedLevel(answers.map { it.first.level to it.second })

    fun answered(correct: Boolean): LevelTest {
        val item = current ?: return this
        val next = (step + if (correct) 1 else -1).coerceIn(0, COURSE_LEVELS.lastIndex)
        return copy(answers = answers + (item to correct), step = next)
    }
}

/**
 * The item to ask as question [n] at [level]: one not asked yet, of that level if
 * any is left (else the nearest level), of the kind whose turn it is if possible.
 * Ties are broken by [seed], so a test is varied but repeatable.
 */
fun pickItem(pool: List<TestItem>, level: String, asked: List<TestItem>, n: Int, seed: Int): TestItem? {
    val target = COURSE_LEVELS.indexOf(level)
    val type = TEST_TYPES[n % TEST_TYPES.size]
    val left = pool.filter { item -> asked.none { it.unitId == item.unitId && it.exercise.id == item.exercise.id } }
    if (left.isEmpty()) return null
    val rank = { item: TestItem ->
        val distance = kotlin.math.abs(COURSE_LEVELS.indexOf(item.level) - target)
        distance * 2 + if (item.exercise.type == type) 0 else 1
    }
    val best = left.minOf(rank)
    val choices = left.filter { rank(it) == best }
    return choices[Random(seed * 31 + n).nextInt(choices.size)]
}

/**
 * The level to start at, from (level, right?) answers: the one after the highest
 * level the learner masters (three right answers or more, and more right than wrong),
 * C1 at most; A1 when none is mastered.
 */
fun placedLevel(answers: List<Pair<String, Boolean>>): String {
    val mastered = COURSE_LEVELS.indices.lastOrNull { i ->
        val at = answers.filter { it.first == COURSE_LEVELS[i] }
        val right = at.count { it.second }
        right >= 3 && right > at.size - right
    } ?: return COURSE_LEVELS.first()
    return COURSE_LEVELS[(mastered + 1).coerceAtMost(COURSE_LEVELS.lastIndex)]
}

/*
 * The jump test: a learner who already knows what comes before a shut unit proves it
 * on the exercises of the units they would skip. It goes level by level, easiest
 * first, and stops at the first level they do not hold: a jump from A1 to C1 that
 * fails at B2 still opens B2, so nothing proved is lost and nothing more is asked.
 * Same written kinds as the level test.
 */

/** The questions one stretch of a jump test asks at most. */
const val JUMP_STRETCH_QUESTIONS = 5

/** How many units of a stretch lend their exercises: a level is sampled, not read through. */
const val JUMP_STRETCH_UNITS = 2

/** The share of right answers a stretch asks for. */
const val JUMP_PASS_PERCENT = 80

/** The right answers a stretch of [total] questions asks for: [JUMP_PASS_PERCENT], rounded up. */
fun jumpPassMark(total: Int): Int = (total * JUMP_PASS_PERCENT + 99) / 100

/**
 * The units a jump to [target] would skip: every one before it the learner has
 * neither passed nor been placed past. Empty when [target] is already open.
 */
fun unitsToJump(states: List<UnitState>, target: String, done: (unit: String, step: String) -> Boolean): List<UnitOutline> {
    val at = states.indexOfFirst { it.unit.id == target }
    if (at < 0 || states[at].open) return emptyList()
    return states.take(at).filter { !it.skipped && !unitPassed(it.unit.id, done) }.map { it.unit }
}

/** The units to skip as stretches, one per level, in course order. */
fun jumpStretches(skipped: List<UnitOutline>): List<List<UnitOutline>> =
    skipped.groupBy { it.level }.values.toList()

/** Of a stretch, the units the test draws from: [max] spread evenly, the last one always in. */
fun jumpTestUnits(stretch: List<UnitOutline>, max: Int = JUMP_STRETCH_UNITS): List<UnitOutline> =
    if (stretch.size <= max) stretch
    else List(max) { i -> stretch[(stretch.lastIndex * (i + 1)) / max] }.distinct()

/** The questions of a review, and the units it draws them from. */
const val REVIEW_QUESTIONS = 6
const val REVIEW_UNITS = 3

/** The [JumpTest.target] of a review: the same quiz over units already passed, with nothing to open. */
const val REVIEW = ""

/** The units a review asks about: [max] of the passed ones, picked by [seed]. */
fun reviewUnits(units: List<UnitOutline>, done: (unit: String, step: String) -> Boolean, seed: Int, max: Int = REVIEW_UNITS): List<UnitOutline> =
    units.filter { unitPassed(it.id, done) }.shuffled(Random(seed)).take(max)

/** One stretch of a jump: the level it covers, its first unit (where a learner who fails it starts) and its questions. */
data class JumpStretch(val level: String, val start: String, val pool: List<TestItem>, val questions: Int = JUMP_STRETCH_QUESTIONS) {
    val total: Int = minOf(questions, pool.size)
}

/**
 * A jump test in progress towards the unit [target], over [stretches] in course order.
 * [answers] carry the stretch each was asked in. A review ([REVIEW]) is one stretch
 * asked whole: there is nothing to open, so nothing ends it early.
 */
data class JumpTest(
    val target: String,
    val stretches: List<JumpStretch>,
    val seed: Int,
    val answers: List<Triple<Int, TestItem, Boolean>> = emptyList(),
) {
    private val whole: Boolean get() = target == REVIEW

    private fun right(stretch: Int) = answers.count { it.first == stretch && it.third }
    private fun asked(stretch: Int) = answers.count { it.first == stretch }
    private fun held(stretch: Int) = right(stretch) >= jumpPassMark(stretches[stretch].total)

    /** A stretch is over once it is held, can no longer be, or has no question left. */
    private fun over(stretch: Int): Boolean {
        val total = stretches[stretch].total
        if (whole) return asked(stretch) >= total
        val wrong = asked(stretch) - right(stretch)
        return held(stretch) || wrong > total - jumpPassMark(total) || asked(stretch) >= total
    }

    /** The stretch being asked, or the one the test stopped at; `stretches.size` when all are held. */
    val at: Int = stretches.indices.firstOrNull { !over(it) || !held(it) } ?: stretches.size

    val current: TestItem? =
        if (at >= stretches.size || over(at)) null
        else pickJumpItem(stretches[at].pool, answers.filter { it.first == at }.map { it.second }, asked(at), seed + at)

    val finished: Boolean get() = current == null

    /** The most questions the test can still come to, for the progress line. */
    val total: Int get() = answers.size + if (finished) 0 else stretches.drop(at).sumOf { it.total } - asked(at)

    /**
     * The unit the test opens: [target] when every stretch is held, the first unit of
     * the stretch it stopped at when an earlier one was held, null when none was.
     */
    val reached: String? get() = when {
        !finished || whole -> null
        at >= stretches.size -> target
        at > 0 -> stretches[at].start
        else -> null
    }

    val passed: Boolean get() = finished && reached == target && !whole

    /** The level the learner did not hold, when the test stopped short. */
    val stoppedAt: String? get() = stretches.getOrNull(at)?.level?.takeIf { finished }

    /** Right answers as the learner reads them, a whole percentage: of the stretch the test stopped at, or of all of it. */
    val percent: Int get() {
        val mine = if (finished && at < stretches.size && !whole) answers.filter { it.first == at } else answers
        return if (mine.isEmpty()) 0 else mine.count { it.third } * 100 / mine.size
    }

    fun answered(correct: Boolean): JumpTest {
        val item = current ?: return this
        return copy(answers = answers + Triple(at, item, correct))
    }
}

/**
 * The item to ask as question [n] of a stretch: one not asked yet, from the unit whose
 * turn it is (they take turns, so every sampled unit is asked about), of the kind whose
 * turn it is if possible. Ties are broken by [seed].
 */
fun pickJumpItem(pool: List<TestItem>, asked: List<TestItem>, n: Int, seed: Int): TestItem? {
    val units = pool.map { it.unitId }.distinct()
    val left = pool.filter { item -> asked.none { it.unitId == item.unitId && it.exercise.id == item.exercise.id } }
    if (left.isEmpty()) return null
    val unit = units[n % units.size]
    val type = TEST_TYPES[n % TEST_TYPES.size]
    val rank = { item: TestItem -> (if (item.unitId == unit) 0 else 2) + if (item.exercise.type == type) 0 else 1 }
    val best = left.minOf(rank)
    val choices = left.filter { rank(it) == best }
    return choices[Random(seed * 31 + n).nextInt(choices.size)]
}

/**
 * Where a learner who used Glosso before the course starts: the level their old
 * lessons were at ([resolveStartupLevel]'s answer), read as a course level. "ALL",
 * blank or unknown is A1; anything above C1 is C1.
 */
fun levelFromLessons(lessonLevel: String?): String {
    val level = lessonLevel?.trim()?.uppercase().orEmpty()
    return when {
        level in COURSE_LEVELS -> level
        level.startsWith("C") -> COURSE_LEVELS.last()
        else -> COURSE_LEVELS.first()
    }
}

/**
 * The course level of a learner from before the course, from their old lesson progress.
 * A hand-picked "ALL" says nothing about their level: the last finished lesson does.
 */
fun existingLearnerLevel(snapshot: ProgressSnapshot): String {
    val level = resolveStartupLevel(snapshot.resumeLessonId, snapshot.resumeLevel, snapshot.lastCompletedLevel, snapshot.manualLevel)
    return levelFromLessons(if (level.equals("ALL", ignoreCase = true)) snapshot.lastCompletedLevel else level)
}
