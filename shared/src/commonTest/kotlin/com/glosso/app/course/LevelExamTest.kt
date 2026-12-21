package com.glosso.app.course

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LevelExamTest {

    private fun gap(id: String, tag: String) = Exercise(id, "gap", tag = tag, text = "I ___ here.", answers = listOf("am"), why = "why $id")

    private fun unit(id: String, core: List<Exercise>, extra: List<Exercise> = emptyList()) = CourseUnit(
        id = id, focus = Focus(), episode = Episode(), sound = Sound(), rehearsal = Rehearsal(), fluency = Fluency(),
        exercises = core, extra = extra,
    )

    /** Twelve units of five written exercises, each on a grammar point of its own. */
    private val units = (1..12).map { u -> unit("a1-u$u", (1..5).map { gap("e$it", "u$u-p$it") }) }
    private val pool = units.flatMap { examPool("A1", it) }

    @Test
    fun `the pool takes the extra exercises of the core grammar points only`() {
        val u = unit(
            "a1-u01",
            core = listOf(gap("e1", "be"), Exercise("e2", "interpret", tag = "have", options = listOf("a", "b"), answer = 0)),
            extra = listOf(gap("e3", "be"), gap("e4", "have"), gap("e5", "other")),
        )
        assertEquals(listOf("e1", "e3"), examPool("A1", u).map { it.exercise.id })
    }

    @Test
    fun `a paper asks every unit and no grammar point twice while new ones are left`() {
        val paper = examItems(pool, seed = 7)
        assertEquals(EXAM_QUESTIONS, paper.size)
        assertEquals(paper.size, paper.map { it.exercise.tag }.distinct().size)
        units.forEach { u -> assertTrue(paper.count { it.unitId == u.id } >= EXAM_UNIT_MINIMUM, u.id) }
        assertEquals(paper, examItems(pool, seed = 7))
    }

    @Test
    fun `a small level is asked whole, every grammar point once`() {
        val small = units.take(3).flatMap { examPool("A1", it) }
        val paper = examItems(small, seed = 1)
        assertEquals(15, paper.size)
        assertEquals(small.map { it.exercise.tag }.toSet(), paper.map { it.exercise.tag }.toSet())
    }

    @Test
    fun `a unit whose points other units covered is still asked twice`() {
        val shared = listOf(unit("a", listOf(gap("e1", "p1"), gap("e2", "p2"))), unit("b", listOf(gap("e1", "p1"), gap("e2", "p2"), gap("e3", "p2"))))
        val paper = examItems(shared.flatMap { examPool("A1", it) }, seed = 3)
        assertEquals(2, paper.count { it.unitId == "b" })
        assertEquals(4, paper.size)
    }

    @Test
    fun `the best paper is kept by its share of right answers and the latest always`() {
        fun paper(right: Int, total: Int) = List(total) { ExamAnswer("a1-u01", "e$it", it < right) }
        val first = recorded(null, paper(30, 40))
        assertEquals(30 to 40, first.bestRight to first.bestTotal)
        val worse = recorded(first, paper(20, 40))
        assertEquals(30 to 40, worse.bestRight to worse.bestTotal)
        assertEquals(20, worse.latestRight)
        val better = recorded(worse, paper(31, 39))
        assertEquals(31 to 39, better.bestRight to better.bestTotal)
    }

    @Test
    fun `the result reads the paper unit by unit with one miss per grammar point`() {
        val content = mapOf(
            "a1-u1" to unit("a1-u1", listOf(gap("e1", "be"), gap("e2", "be"), gap("e3", "have"))),
            "a1-u2" to unit("a1-u2", listOf(gap("e1", "can"))),
        )
        val outlines = listOf(UnitOutline("a1-u1", "A1", "One"), UnitOutline("a1-u2", "A1", "Two"), UnitOutline("a1-u3", "A1", "Three"))
        val answers = listOf(
            ExamAnswer("a1-u1", "e1", false), ExamAnswer("a1-u1", "e2", false), ExamAnswer("a1-u1", "e3", true), ExamAnswer("a1-u2", "e1", true),
        )
        val result = examResult(answers, outlines, content)
        assertEquals(listOf("a1-u1", "a1-u2"), result.map { it.unit.id })
        assertEquals(listOf(1, 2), result.map { it.number })
        assertEquals(3 to 1, result[0].asked to result[0].right)
        assertEquals(listOf("e1"), result[0].missed.map { it.id })
        assertTrue(result[1].held)
    }

    @Test
    fun `a gap is shown solved inside its sentence`() {
        assertEquals("I am here.", solved(gap("e1", "be")))
        assertEquals("Yes, I am.", solved(Exercise("e2", "transform", text = "Are you Tom?", answers = listOf("Yes, I am."))))
    }

    @Test
    fun `what a paper got wrong is due in review tomorrow, a dictation through a sibling`() {
        val dictation = Exercise("e1", "dictation", tag = "be", audio = "I am here.", answers = listOf("I am here."))
        val lonely = Exercise("e4", "dictation", tag = "alone", audio = "Hi.", answers = listOf("Hi."))
        val content = mapOf("a1-u1" to unit("a1-u1", listOf(dictation, gap("e2", "have"), lonely), extra = listOf(gap("e3", "be"))))
        val answers = listOf(
            ExamAnswer("a1-u1", "e1", false), ExamAnswer("a1-u1", "e2", false), ExamAnswer("a1-u1", "e4", false),
            ExamAnswer("a1-u1", "e9", false), ExamAnswer("gone", "e1", false),
        )
        val items = failedInExam(emptyList(), answers, content, today = 100)
        assertEquals(listOf("e3", "e2"), items.map { it.id })
        assertTrue(items.all { it.kind == GRAMMAR && it.due == 101L && it.unit == "a1-u1" })
        assertEquals(items.size, failedInExam(items, answers.map { it.copy(correct = true) }, content, 100).size)
    }

    @Test
    fun `records survive the store and a broken line is dropped`() {
        val exams = mapOf(
            examKey("en", "A1") to ExamRecord(3, 4, listOf(ExamAnswer("a1-u01", "e11", true), ExamAnswer("a1-u02", "e12", false))),
            examKey("es", "B1") to ExamRecord(0, 0, emptyList()),
        )
        assertEquals(exams, decodeExams(encodeExams(exams)))
        assertEquals(exams.keys.take(1).toSet(), decodeExams(encodeExams(exams).lineSequence().first() + "\nrubbish|x").keys)
        assertTrue(decodeExams(null).isEmpty())
    }

    @Test
    fun `a paper keeps its answers in order and ends with the last one`() {
        var exam = LevelExam("A1", examItems(pool, seed = 2, size = 3))
        assertNull(exam.answered(true).answered(false).answered(true).current)
        exam = exam.answered(true).answered(false)
        assertEquals(listOf(true, false), exam.record.map { it.correct })
        assertEquals(exam.items.take(2).map { it.exercise.id }, exam.record.map { it.exercise })
        assertEquals(13, examMinutes(40))
    }
}
