package com.glosso.app.course

import com.glosso.app.ProgressSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LevelTestTest {

    private fun ex(id: String, type: String) = when (type) {
        "interpret" -> Exercise(id, type, audio = "Hi $id", options = listOf("a", "b"), answer = 0)
        "dictation" -> Exercise(id, type, audio = "Hi $id", answers = listOf("Hi $id"))
        "gap", "transform", "find_error" -> Exercise(id, type, text = "I ___ here.", answers = listOf("am"))
        "order" -> Exercise(id, type, words = listOf("here", "I'm"), answers = listOf("I'm here."))
        else -> Exercise(id, type)
    }

    /** Four items of each kind per level, from one unit per level. */
    private val pool = COURSE_LEVELS.flatMap { level ->
        listOf("transform", "gap", "find_error", "dictation").flatMap { type -> (1..4).map { TestItem(level, "u-$level", ex("$type$it", type)) } }
    }

    private fun run(seed: Int, rightUpTo: String): LevelTest {
        var test = LevelTest(pool, seed)
        while (!test.finished) {
            val item = assertNotNull(test.current)
            test = test.answered(COURSE_LEVELS.indexOf(item.level) <= COURSE_LEVELS.indexOf(rightUpTo))
        }
        return test
    }

    @Test
    fun `only exercises the app can check join the test`() {
        val unit = CourseUnit(
            id = "a1-u07",
            focus = Focus(),
            episode = Episode(),
            sound = Sound(),
            rehearsal = Rehearsal(),
            fluency = Fluency(),
            exercises = listOf(
                ex("e1", "dictation"),
                ex("e2", "dictation").copy(audio = "No clip"),
                ex("e3", "gap"),
                ex("e4", "order"),
                ex("e5", "speak"),
                ex("e6", "transform"),
                ex("e7", "interpret"),
                ex("e8", "find_error"),
            ),
            clips = mapOf(clipKey("narrator", "Hi e1") to "course/audio/x.mp3"),
        )
        assertEquals(listOf("e1", "e3", "e6", "e8"), testItems("A1", unit).map { it.exercise.id })
    }

    @Test
    fun `the test takes units from the second half of each level`() {
        val units = COURSE_LEVELS.flatMap { level -> (1..12).map { UnitOutline("$level-u$it", level, "") } }
        val picked = levelTestUnits(units)
        assertEquals(COURSE_LEVELS.size * LEVEL_TEST_UNITS_PER_LEVEL, picked.size)
        assertEquals(listOf("A1-u8", "A1-u10", "A1-u12"), picked.filter { it.level == "A1" }.map { it.id })
        val short = listOf(UnitOutline("b1-u01", "B1", ""), UnitOutline("b1-u02", "B1", ""))
        assertEquals(listOf("b1-u02"), levelTestUnits(short).map { it.id })
    }

    @Test
    fun `it starts in the middle, steps up after a right answer and down after a wrong one`() {
        val start = LevelTest(pool, seed = 7)
        assertEquals("B1", start.current?.level)
        assertEquals("B2", start.answered(true).current?.level)
        assertEquals("A2", start.answered(false).current?.level)
        assertEquals("A1", start.answered(false).answered(false).answered(false).current?.level)
        assertEquals("C1", start.answered(true).answered(true).answered(true).current?.level)
    }

    @Test
    fun `the same seed asks the same items, and none twice`() {
        val a = run(seed = 42, rightUpTo = "A2")
        val b = run(seed = 42, rightUpTo = "A2")
        assertEquals(a.answers.map { it.first }, b.answers.map { it.first })
        assertEquals(LEVEL_TEST_QUESTIONS, a.answers.size)
        assertEquals(a.answers.size, a.answers.map { it.first }.distinct().size)
        // The kinds take turns while the level has each of them left.
        assertEquals(listOf("transform", "gap", "find_error", "dictation"), a.answers.take(4).map { it.first.exercise.type })
    }

    @Test
    fun `a learner is placed at the first level they do not master`() {
        assertEquals("A1", run(seed = 1, rightUpTo = "none").result)
        assertEquals("A2", run(seed = 1, rightUpTo = "A1").result)
        assertEquals("B1", run(seed = 1, rightUpTo = "A2").result)
        assertEquals("B2", run(seed = 1, rightUpTo = "B1").result)
        assertEquals("C1", run(seed = 1, rightUpTo = "B2").result)
        assertEquals("C1", run(seed = 1, rightUpTo = "C1").result)
    }

    @Test
    fun `mastering a level takes three right answers and more right than wrong`() {
        assertEquals("A1", placedLevel(emptyList()))
        assertEquals("A1", placedLevel(listOf("B1" to true)))
        assertEquals("A1", placedLevel(listOf("B2" to true, "B2" to true, "B2" to false)))
        assertEquals("C1", placedLevel(listOf("B2" to true, "B2" to true, "B2" to true, "B2" to false)))
        assertEquals("B1", placedLevel(List(3) { "B1" to true } + List(3) { "B1" to false } + List(3) { "A2" to true }))
    }

    @Test
    fun `an empty or used up pool ends the test`() {
        assertTrue(LevelTest(emptyList(), seed = 3).finished)
        val one = LevelTest(pool.take(1), seed = 3)
        assertEquals("A1", one.current?.level)
        assertTrue(one.answered(true).finished)
    }

    @Test
    fun `a learner from before the course starts at the level of their old lessons`() {
        fun snapshot(resume: String? = null, resumeLevel: String? = null, last: String? = null, manual: String? = null) =
            ProgressSnapshot(resume, resumeLevel, last, manual)
        assertEquals("A1", existingLearnerLevel(snapshot()))
        assertEquals("B1", existingLearnerLevel(snapshot(last = "B1")))
        assertEquals("A2", existingLearnerLevel(snapshot(resume = "l1", resumeLevel = "A2", last = "B2")))
        assertEquals("B2", existingLearnerLevel(snapshot(manual = "B2", last = "A1")))
        assertEquals("B2", existingLearnerLevel(snapshot(manual = "ALL", last = "B2")))
        assertEquals("A1", existingLearnerLevel(snapshot(manual = "ALL")))
        assertEquals("C1", existingLearnerLevel(snapshot(last = "C2")))
        assertEquals("A1", existingLearnerLevel(snapshot(last = "x")))
    }

    @Test
    fun `units below the placed level are open and left out of the next step`() {
        val units = listOf(
            UnitOutline("a1-u01", "A1", ""),
            UnitOutline("a1-u02", "A1", ""),
            UnitOutline("a2-u01", "A2", ""),
            UnitOutline("a2-u02", "A2", ""),
        )
        val states = unitStates(units, { _, _ -> false }, start = "A2")
        assertEquals(listOf(true, true, true, false), states.map { it.open })
        assertEquals("a2-u01", nextStep(states)?.first?.unit?.id)
        assertEquals(listOf(true, false, false, false), unitStates(units, { _, _ -> false }).map { it.open })
    }

    private fun stretch(level: String, start: String) = JumpStretch(
        level, start,
        (1..8).map { TestItem(level, start, ex("$start-$it", listOf("transform", "gap", "find_error", "dictation")[it % 4])) },
    )

    /** Runs a jump test answering right in the stretches of [know] and wrong elsewhere. */
    private fun jump(test: JumpTest, know: Set<String>): JumpTest {
        var t = test
        while (!t.finished) t = t.answered(correct = t.stretches[t.at].level in know)
        return t
    }

    @Test
    fun `a jump test goes level by level and keeps what was proved`() {
        val units = (1..3).map { UnitOutline("a1-u0$it", "A1", "") } + (1..3).map { UnitOutline("a2-u0$it", "A2", "") } +
            (1..3).map { UnitOutline("b1-u0$it", "B1", "") }
        val done = { u: String, _: String -> u == "a1-u01" }
        val states = unitStates(units, done)
        // u01 is passed and u02 open: a jump to b1-u02 skips the rest of A1, A2 and the first unit of B1.
        val skipped = unitsToJump(states, "b1-u02", done)
        assertEquals(listOf("a1-u02", "a1-u03", "a2-u01", "a2-u02", "a2-u03", "b1-u01"), skipped.map { it.id })
        assertTrue(unitsToJump(states, "a1-u02", done).isEmpty())
        assertEquals(listOf("A1", "A2", "B1"), jumpStretches(skipped).map { it.first().level })
        assertEquals(listOf("a2-u02", "a2-u03"), jumpTestUnits(jumpStretches(skipped)[1]).map { it.id })
        assertEquals(4, jumpPassMark(5))

        val test = JumpTest("b1-u02", listOf(stretch("A1", "a1-u02"), stretch("A2", "a2-u01"), stretch("B1", "b1-u01")), seed = 7)
        assertEquals(15, test.total)

        // Everything known: the target opens, and a stretch held early asks no more (4 right of 5 is enough).
        val all = jump(test, setOf("A1", "A2", "B1"))
        assertTrue(all.passed)
        assertEquals("b1-u02", all.reached)
        assertEquals(12, all.answers.size)
        assertEquals(12, all.answers.map { it.second.unitId to it.second.exercise.id }.distinct().size)

        // A1 and A2 known, B1 not: the test stops at B1 after two misses and opens its first unit.
        val part = jump(test, setOf("A1", "A2"))
        assertTrue(!part.passed)
        assertEquals("b1-u01", part.reached)
        assertEquals("B1", part.stoppedAt)
        assertEquals(10, part.answers.size)
        assertEquals(0, part.percent)

        // Nothing known: it stops in the first stretch and opens nothing; later levels are never asked.
        val none = jump(test, emptySet())
        assertEquals(null, none.reached)
        assertEquals(2, none.answers.size)

        // What was reached leaves the skipped units open but not proposed.
        val jumped = unitStates(units, done, startUnit = "b1-u01")
        assertEquals(listOf(true, true, true, true, true, true, true, false, false), jumped.map { it.open })
        assertEquals("b1-u01", nextStep(jumped)?.first?.unit?.id)
    }

    @Test
    fun `a review draws from passed units only, asks all its questions and opens nothing`() {
        val units = (1..6).map { UnitOutline("a1-u0$it", "A1", "") }
        val done = { u: String, _: String -> u in setOf("a1-u01", "a1-u02", "a1-u03", "a1-u04") }
        val picked = reviewUnits(units, done, seed = 3)
        assertEquals(REVIEW_UNITS, picked.size)
        assertTrue(picked.all { it.id <= "a1-u04" })
        assertTrue(reviewUnits(units, { _, _ -> false }, seed = 3).isEmpty())
        var review = JumpTest(REVIEW, listOf(stretch("", "").copy(questions = REVIEW_QUESTIONS)), seed = 1)
        while (!review.finished) review = review.answered(correct = review.answers.size == 0)
        assertEquals(REVIEW_QUESTIONS, review.answers.size)
        assertEquals(null, review.reached)
        assertEquals(16, review.percent)
    }
}
