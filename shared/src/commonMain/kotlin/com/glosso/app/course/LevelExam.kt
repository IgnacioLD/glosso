package com.glosso.app.course

import kotlin.random.Random

/*
 * The exam that closes a level: one paper over every unit of it, drawn from the written
 * exercises the other tests ask ([testItems]). It gates nothing: its result says what the
 * learner holds and what to go over, unit by unit, and sends what was missed to the
 * spaced review. A paper asks each unit at least [EXAM_UNIT_MINIMUM] times and then
 * goes for grammar points not asked yet, up to [EXAM_QUESTIONS]. Pure, and the same
 * paper for a given pool and seed.
 */

/** The most questions a paper asks: about thirteen minutes of writing. */
const val EXAM_QUESTIONS = 40

/** How many questions every unit gets before the paper only looks for new grammar points. */
const val EXAM_UNIT_MINIMUM = 2

/** The minutes a paper of [questions] takes, at twenty seconds a question. */
fun examMinutes(questions: Int): Int = (questions + 1) / 3

/**
 * What one unit lends the exam: its written core exercises, and the extra ones on the
 * same grammar points, so a retake is not the same paper.
 */
fun examPool(level: String, unit: CourseUnit): List<TestItem> {
    val core = testItems(level, unit)
    val points = core.mapTo(HashSet()) { it.exercise.tag }
    return core + testItems(level, unit.copy(exercises = unit.extra)).filter { it.exercise.tag in points }
}

/**
 * The paper: rounds over the units in course order, each giving one question on a grammar
 * point not asked yet; in the first [EXAM_UNIT_MINIMUM] rounds a unit with no new point
 * still gives a question. It ends at [size] or when no unit has a new point left.
 */
fun examItems(pool: List<TestItem>, seed: Int, size: Int = EXAM_QUESTIONS): List<TestItem> {
    val units = pool.map { it.unitId }.distinct()
    val left = pool.shuffled(Random(seed)).toMutableList()
    val asked = ArrayList<TestItem>()
    val covered = HashSet<String>()
    var round = 0
    while (asked.size < size) {
        val before = asked.size
        for (unit in units) {
            if (asked.size >= size) break
            val mine = left.filter { it.unitId == unit }
            val item = mine.firstOrNull { it.exercise.tag !in covered }
                ?: mine.firstOrNull().takeIf { round < EXAM_UNIT_MINIMUM }
                ?: continue
            left -= item
            asked += item
            covered += item.exercise.tag
        }
        if (asked.size == before) break
        round++
    }
    return asked
}

/** A paper in progress: no verdict between questions, as in the other tests. */
data class LevelExam(val level: String, val items: List<TestItem>, val answers: List<Boolean> = emptyList()) {
    val current: TestItem? get() = items.getOrNull(answers.size)
    val finished: Boolean get() = current == null

    fun answered(correct: Boolean): LevelExam = if (finished) this else copy(answers = answers + correct)

    /** The paper as it is kept. */
    val record: List<ExamAnswer> get() = items.zip(answers) { item, correct -> ExamAnswer(item.unitId, item.exercise.id, correct) }
}

/** One answer of a paper as it is kept: enough to show the result again later. */
data class ExamAnswer(val unit: String, val exercise: String, val correct: Boolean)

/** A level's exam on record: the best mark and the latest paper, answer by answer. */
data class ExamRecord(val bestRight: Int, val bestTotal: Int, val latest: List<ExamAnswer>) {
    val latestRight: Int get() = latest.count { it.correct }
}

/** The record after the paper [answers]: it is the latest, and the best when its share of right answers is at least the old best's. */
fun recorded(old: ExamRecord?, answers: List<ExamAnswer>): ExamRecord {
    val right = answers.count { it.correct }
    val better = old == null || old.bestTotal == 0 || right * old.bestTotal >= old.bestRight * answers.size
    return if (better) ExamRecord(right, answers.size, answers) else old!!.copy(latest = answers)
}

/** The right answer of [e] as a whole sentence: a gap is shown filled in. */
fun solved(e: Exercise): String {
    val answer = e.answers.firstOrNull().orEmpty()
    val text = e.text
    return if (e.type == "gap" && text != null && GAP.containsMatchIn(text)) text.replaceFirst(GAP, answer) else answer
}

/** How one unit came out of a paper; [missed] holds one exercise per grammar point got wrong. */
data class ExamUnitResult(val unit: UnitOutline, val number: Int, val asked: Int, val right: Int, val missed: List<Exercise>) {
    val held: Boolean get() = right == asked
}

/**
 * A paper read unit by unit, in course order, over the level's [outlines]. [units] gives the
 * content the missed exercises are shown from; one that is not at hand still counts.
 */
fun examResult(answers: List<ExamAnswer>, outlines: List<UnitOutline>, units: Map<String, CourseUnit>): List<ExamUnitResult> =
    outlines.mapIndexedNotNull { i, outline ->
        val mine = answers.filter { it.unit == outline.id }
        if (mine.isEmpty()) return@mapIndexedNotNull null
        val exercises = units[outline.id]?.let { it.exercises + it.extra }.orEmpty().associateBy { it.id }
        val missed = mine.filter { !it.correct }.mapNotNull { exercises[it.exercise] }.distinctBy { it.tag }
        ExamUnitResult(outline, i + 1, mine.size, mine.count { it.correct }, missed)
    }

/**
 * [items] with what a paper got wrong due tomorrow: the exercise itself, or, when review
 * cannot ask it (a dictation), another one of its grammar point in the same unit.
 */
fun failedInExam(items: List<ReviewItem>, answers: List<ExamAnswer>, units: Map<String, CourseUnit>, today: Long): List<ReviewItem> =
    answers.filter { !it.correct }.fold(items) { all, answer ->
        val exercises = units[answer.unit]?.let { it.exercises + it.extra } ?: return@fold all
        val failed = exercises.firstOrNull { it.id == answer.exercise } ?: return@fold all
        val asked = failed.takeIf(::reviewable) ?: exercises.firstOrNull { it.tag == failed.tag && reviewable(it) } ?: return@fold all
        failedInPractice(all, answer.unit, asked, today)
    }

/** The store key of a level's record: unit ids repeat from one course to the next, so the course language is part of it. */
fun examKey(language: String, level: String): String = "$language|$level"

/** One record a line: "<language>|<level>|<best right>|<best total>|<unit>:<exercise>:<1 or 0>,...". A line that does not read is left out. */
internal fun encodeExams(exams: Map<String, ExamRecord>): String = exams.entries.joinToString("\n") { (key, r) ->
    "$key|${r.bestRight}|${r.bestTotal}|" + r.latest.joinToString(",") { "${it.unit}:${it.exercise}:${if (it.correct) 1 else 0}" }
}

internal fun decodeExams(saved: String?): Map<String, ExamRecord> = saved.orEmpty().lineSequence().mapNotNull { line ->
    val p = line.split('|')
    if (p.size != 5) return@mapNotNull null
    val latest = p[4].split(',').mapNotNull { a ->
        val q = a.split(':')
        if (q.size == 3) ExamAnswer(q[0], q[1], q[2] == "1") else null
    }
    examKey(p[0], p[1]) to ExamRecord(p[2].toIntOrNull() ?: return@mapNotNull null, p[3].toIntOrNull() ?: return@mapNotNull null, latest)
}.toMap()
