package com.glosso.app.course

import com.glosso.engine.lesson.RecallScheduler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CourseReviewTest {

    private val today = 20_000L

    private fun unit(id: String, words: List<Word>, exercises: List<Exercise> = emptyList(), extra: List<Exercise> = emptyList()) =
        parseUnit("""{"id":"$id","focus":{},"episode":{},"sound":{},"rehearsal":{},"fluency":{}}""")
            .copy(vocab = words, exercises = exercises, extra = extra)

    private fun words(n: Int, prefix: String = "w") = List(n) { Word("$prefix$it", "m-$prefix$it") }

    private fun gap(id: String, tag: String) = Exercise(id, "gap", tag, why = "because", text = "I ___ here", answers = listOf("am"))

    private fun word(items: List<ReviewItem>, id: String) = items.first { it.kind == WORD && it.id == id }

    @Test
    fun `the words of a finished unit start their review ten a day from the day after`() {
        val items = scheduleWords(emptyList(), unit("a1-u01", words(25)), from = today + 1)
        assertEquals(25, items.size)
        assertEquals(mapOf(today + 1 to 10, today + 2 to 10, today + 3 to 5), items.groupingBy { it.due }.eachCount())
        assertTrue(dueItems(items, today).isEmpty())
        assertEquals(today + 1, nextDue(items, today))
        assertEquals(10, dueItems(items, today + 1).size)

        // The next unit queues behind the words still waiting, and scheduling a unit twice adds nothing.
        val more = scheduleWords(items, unit("a1-u02", words(8, "x")), from = today + 1)
        assertEquals(mapOf(today + 3 to 5, today + 4 to 3), more.filter { it.unit == "a1-u02" }.groupingBy { it.due }.eachCount())
        assertEquals(more, scheduleWords(more, unit("a1-u02", words(8, "x")), from = today + 1))
    }

    @Test
    fun `a word without a meaning or already brought by another unit is not scheduled`() {
        val first = scheduleWords(emptyList(), unit("a1-u01", listOf(Word("Hello", "hola"))), today)
        val second = scheduleWords(first, unit("a1-u02", listOf(Word("hello", "hola"), Word("bye", null), Word("yes", "sí"))), today)
        assertEquals(listOf("a1-u01" to "Hello", "a1-u02" to "yes"), second.map { it.unit to it.id })
    }

    @Test
    fun `a learner from before reviews gets the words of their finished units spread from today`() {
        val units = listOf(unit("a1-u01", words(12, "a")), unit("a1-u02", words(12, "b")), unit("a1-u03", words(12, "c")))
        val items = units.fold(emptyList<ReviewItem>()) { all, u -> scheduleWords(all, u, from = today) }
        assertEquals(36, items.size)
        assertEquals(listOf(10, 10, 10, 6), (0L..3L).map { day -> items.count { it.due == today + day } })
        // Day one is ten words of the first unit, not a flood.
        assertEquals(List(10) { "a1-u01" }, dueItems(items, today).map { it.unit })
    }

    @Test
    fun `a right answer climbs the ladder and a wrong one comes back tomorrow`() {
        var items = scheduleWords(emptyList(), unit("a1-u01", words(1)), today)
        var day = today
        RecallScheduler.LADDER.forEachIndexed { i, gap ->
            items = answered(items, items.single(), correct = true, unit = null, today = day)
            assertEquals(i + 1, items.single().step)
            assertEquals(day + gap, items.single().due)
            day += gap
        }
        val missed = answered(items, items.single(), correct = false, unit = null, today = day).single()
        assertEquals(Triple(0, day + 1, 1), Triple(missed.step, missed.due, missed.lapses))
        assertEquals(WordState.LEARNING, missed.state)

        // Recalled once more from the top rung, the word is known for good and never due again.
        val known = answered(items, items.single(), correct = true, unit = null, today = day).single()
        assertTrue(known.retired)
        assertTrue(dueItems(listOf(known), day + 10_000).isEmpty())
        assertNull(nextDue(listOf(known), day))
    }

    @Test
    fun `what is due is asked the longest overdue first then the most missed, a session at a time`() {
        val items = listOf(
            ReviewItem("a1-u01", WORD, "fresh", due = today),
            ReviewItem("a1-u01", WORD, "missed", due = today, lapses = 2),
            ReviewItem("a1-u01", GRAMMAR, "e01", due = today - 3),
            ReviewItem("a1-u01", WORD, "later", due = today + 1),
        )
        assertEquals(listOf("e01", "missed", "fresh"), dueItems(items, today).map { it.id })
        assertEquals(listOf("e01"), dueItems(items, today, words = false).map { it.id })
        assertEquals(today + 1, nextDue(items, today))
        assertNull(nextDue(items, today, words = false))
        val many = scheduleWords(emptyList(), unit("a1-u01", words(40)), today, perDay = 40)
        val session = sessionItems(many, today, seed = 5)
        assertEquals(SESSION_SIZE, session.size)
        assertEquals(dueItems(many, today).take(SESSION_SIZE).toSet(), session.toSet())
    }

    @Test
    fun `an exercise failed in practice comes back, leaves after three right answers, and brings its tag when failed again`() {
        val content = unit(
            "a1-u01", words(4),
            exercises = listOf(gap("e01", "be"), gap("e02", "articles"), Exercise("e03", "speak", "be"), gap("e04", "be").copy(audio = "x")),
            extra = listOf(gap("e05", "be"), gap("e06", "be")),
        )
        // Spoken and listening exercises are not asked in review.
        assertTrue(failedInPractice(emptyList(), "a1-u01", content.exercises[2], today).isEmpty())
        assertTrue(failedInPractice(emptyList(), "a1-u01", content.exercises[3], today).isEmpty())

        var items = failedInPractice(emptyList(), "a1-u01", content.exercises[0], today)
        assertEquals(listOf(ReviewItem("a1-u01", GRAMMAR, "e01", due = today + 1, lapses = 1)), items)

        // Failed again in review: back tomorrow, with one more exercise of the same grammar point, then another.
        items = answered(items, items[0], correct = false, unit = content, today = today + 1)
        assertEquals(listOf("e01" to today + 2, "e05" to today + 2), items.map { it.id to it.due })
        items = answered(items, items[0], correct = false, unit = content, today = today + 2)
        assertEquals(listOf("e01", "e05", "e06"), items.map { it.id })
        // The tag has no more exercises to give.
        assertEquals(3, answered(items, items[0], correct = false, unit = content, today = today + 3).size)

        // Answered right three times in a row, an exercise fades out: it stays, retired, and is never due.
        var one = listOf(items[1])
        var day = today + 2
        repeat(GRAMMAR_STEPS - 1) {
            one = answered(one, one.single(), correct = true, unit = content, today = day)
            day = one.single().due
        }
        val faded = answered(one, one.single(), correct = true, unit = content, today = day)
        assertTrue(faded.single().retired)
        assertTrue(dueItems(faded, day + 10_000).isEmpty())
        assertNull(nextDue(faded, day))
        // Failed again in practice, it is back tomorrow.
        assertEquals(day + 1, failedInPractice(faded, "a1-u01", (content.exercises + content.extra).first { it.id == faded.single().id }, day).single().due)
    }

    @Test
    fun `items whose content vanished are dropped quietly`() {
        val items = listOf(
            ReviewItem("a1-u01", WORD, "hello", due = today),
            ReviewItem("a1-u01", WORD, "gone", due = today),
            ReviewItem("a1-u01", GRAMMAR, "e01", due = today),
            ReviewItem("a1-u01", GRAMMAR, "e09", due = today),
            ReviewItem("a1-u02", WORD, "other", due = today),
            ReviewItem("zz-u01", WORD, "lost", due = today),
        )
        val content = unit("a1-u01", listOf(Word("hello", "hola")), listOf(gap("e01", "be")))
        assertEquals(listOf("hello", "e01", "other", "lost"), dropVanished(items, content).map { it.id })
        assertEquals(5, dropMissingUnits(items, setOf("a1-u01", "a1-u02")).size)
        // A unit file or an outline that came empty is a bad publish, not a course without content.
        assertEquals(items, dropVanished(items, unit("a1-u01", emptyList())))
        assertEquals(items, dropMissingUnits(items, emptySet()))
    }

    @Test
    fun `a word is recognised first and produced once it matures`() {
        val content = unit("a1-u01", listOf(Word("hello", "hola"), Word("bye", "adiós"), Word("yes", "sí"), Word("I work as a...", "trabajo de...")))
        val pool = listOf(Word("no", "no"), Word("hi", "hola"), Word("thanks", "gracias"))
        val young = ReviewItem("a1-u01", WORD, "hello", step = PRODUCE_STEP - 1, due = today)

        val recognise = assertIs<ReviewQuestion.Recognise>(question(young, content, pool, seed = 1))
        assertEquals("hello", recognise.word)
        assertEquals(4, recognise.options.distinct().size)
        assertEquals("hola", recognise.options[recognise.answer])

        // Another word of the level with the same meaning is a right answer too.
        val produce = assertIs<ReviewQuestion.Produce>(question(young.copy(step = PRODUCE_STEP), content, pool, seed = 1))
        assertEquals("hola", produce.meaning)
        assertEquals(setOf("hello", "hi"), produce.accepted.toSet())
        assertTrue(matchesLoosely("Hello!", produce.accepted))

        // A pattern is never typed, however mature.
        assertIs<ReviewQuestion.Recognise>(question(ReviewItem("a1-u01", WORD, "I work as a...", step = 4, due = today), content, pool, seed = 1))
        assertFalse(producible("cow, cows"))
        assertTrue(producible("nice to meet you"))

        // Gone from the unit, without a meaning, or with nothing to tell it from: it cannot be asked.
        assertNull(question(young.copy(id = "gone"), content, pool, seed = 1))
        assertNull(question(young, unit("a1-u01", listOf(Word("hello", null))), pool, seed = 1))
        assertNull(question(young, unit("a1-u01", listOf(Word("hello", "hola"))), emptyList(), seed = 1))

        val exercise = gap("e01", "be")
        val grammar = assertIs<ReviewQuestion.Grammar>(question(ReviewItem("a1-u01", GRAMMAR, "e01", due = today), unit("a1-u01", emptyList(), listOf(exercise)), pool, seed = 1))
        assertEquals(exercise, grammar.exercise)
    }

    @Test
    fun `the vocabulary counts what was met and what is known per level`() {
        val items = listOf(
            ReviewItem("a1-u01", WORD, "new", due = today),
            ReviewItem("a1-u01", WORD, "missed", due = today, lapses = 1),
            ReviewItem("a1-u01", WORD, "young", step = KNOWN_STEP - 1, due = today),
            ReviewItem("a1-u01", WORD, "solid", step = KNOWN_STEP, due = today),
            ReviewItem("a2-u01", WORD, "marked", due = today),
            ReviewItem("a1-u01", GRAMMAR, "e01", step = 5, due = today),
            ReviewItem("zz-u01", WORD, "lost", due = today),
        )
        assertEquals(
            listOf(WordState.NEW, WordState.LEARNING, WordState.LEARNING, WordState.KNOWN),
            items.take(4).map { it.state },
        )
        val marked = markKnown(items, items[4])
        assertTrue(marked[4].retired)
        val levels = mapOf("a1-u01" to "A1", "a2-u01" to "A2")
        assertEquals(mapOf("A1" to WordCount(4, 1), "A2" to WordCount(1, 1)), wordCounts(marked, levels::get))

        // Brought back, it is due today and starts over.
        val back = bringBack(marked, marked[4], today)[4]
        assertEquals(Triple(0, today, false), Triple(back.step, back.due, back.retired))
        assertEquals(WordState.NEW, back.state)

        assertTrue(wordMatches("Good morning", "buenos días", "dias"))
        assertTrue(wordMatches("Good morning", "buenos días", " MORN"))
        assertFalse(wordMatches("Good morning", null, "night"))
    }

    @Test
    fun `the stored form reads back, keeps odd words whole and skips a line it cannot read`() {
        val items = listOf(
            ReviewItem("a1-u01", WORD, "I work as a...|or not", step = 2, due = today, lapses = 1),
            ReviewItem("a1-u01", GRAMMAR, "e01", due = NEVER),
        )
        assertEquals(items, decodeReview(encodeReview(items)))
        assertEquals(listOf(items[1]), decodeReview("rubbish\na1-u01|w|x|1|0|bad step\n" + encodeReview(listOf(items[1]))))
        assertTrue(decodeReview(null).isEmpty())
        assertTrue(decodeReview("").isEmpty())
    }
}
