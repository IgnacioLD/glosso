package com.glosso.app.course

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoursePathTest {

    private val units = listOf(
        UnitOutline("a1-u01", "A1", "One"),
        UnitOutline("a1-u02", "A1", "Two"),
        UnitOutline("a2-u01", "A2", "Three"),
    )

    private fun doneOf(vararg keys: String): (String, String) -> Boolean = { u, s -> stepKey(u, s) in keys.toSet() }

    @Test
    fun `units open in order, each once every core step of the one before is done`() {
        val fresh = unitStates(units, doneOf())
        assertEquals(listOf(true, false, false), fresh.map { it.open })
        assertEquals(listOf(1, 2, 1), fresh.map { it.number })

        val rehearsed = unitStates(units, doneOf("a1-u01:episode", "a1-u01:rehearsal"))
        // The rehearsal alone does not open the next unit: the whole core does, extras or not.
        assertEquals(listOf(true, false, false), rehearsed.map { it.open })
        assertEquals(2, rehearsed[0].done)
        val whole = unitStates(units, doneOf(*CORE_STEPS.map { "a1-u01:$it" }.toTypedArray()))
        assertEquals(listOf(true, true, false), whole.map { it.open })
    }

    @Test
    fun `the next step is the first one left in the first unit not finished`() {
        assertEquals("a1-u01" to "episode", nextStep(unitStates(units, doneOf()))?.let { it.first.unit.id to it.second })

        // Extras are offered, never asked for: discover is skipped, and the core steps alone finish a unit.
        assertEquals("explanation", nextStep(unitStates(units, doneOf("a1-u01:episode")))?.second)
        assertEquals("explanation", stepAfter("episode"))
        assertNull(stepAfter("rehearsal"))
        assertNull(stepAfter("discover"))

        val first = CORE_STEPS.map { "a1-u01:$it" }.toTypedArray()
        val afterFirst = doneOf(*first)
        assertEquals("a1-u02" to "episode", nextStep(unitStates(units, afterFirst))?.let { it.first.unit.id to it.second })

        val all = doneOf(*units.flatMap { u -> COURSE_STEPS.map { "${u.id}:$it" } }.toTypedArray())
        assertNull(nextStep(unitStates(units, all)))
    }

    @Test
    fun `a step done out of order does not skip the ones before it`() {
        val skipped = doneOf("a1-u01:practice")
        assertEquals("episode", nextStep(unitStates(units, skipped))?.second)
    }

    private fun ex(id: String, tag: String, type: String = "gap") = Exercise(id = id, type = type, tag = tag)

    @Test
    fun `a right answer adds nothing to the ladder`() {
        val ladder = Ladder(listOf(ex("e1", "be"), ex("e2", "have")))
        val after = ladder.answered(correct = true, extra = listOf(ex("x1", "be")))
        assertEquals(listOf("e1", "e2"), after.queue.map { it.id })
    }

    @Test
    fun `a mistake brings one extra of the same tag right after it`() {
        val ladder = Ladder(listOf(ex("e1", "be"), ex("e2", "have")))
        val extra = listOf(ex("x0", "have"), ex("x1", "be"), ex("x2", "be"))
        val after = ladder.answered(correct = false, extra = extra)
        assertEquals(listOf("e1", "x1", "e2"), after.queue.map { it.id })
        assertFalse(after.last)

        // A second mistake on the extra brings the next unused one, never the same twice.
        val again = after.advanced().answered(correct = false, extra = extra)
        assertEquals(listOf("e1", "x1", "x2", "e2"), again.queue.map { it.id })
        val third = again.advanced().answered(correct = false, extra = extra)
        assertEquals(again.queue, third.queue)
    }

    @Test
    fun `no extra of that tag, or only a spoken one, adds nothing`() {
        val ladder = Ladder(listOf(ex("e1", "be")))
        assertEquals(1, ladder.answered(false, listOf(ex("x1", "other"))).queue.size)
        assertEquals(1, ladder.answered(false, listOf(ex("x1", "be", type = "shadow"))).queue.size)
        assertTrue(ladder.answered(false, emptyList()).last)
    }

    @Test
    fun `typed answers ignore case, spacing and punctuation but keep apostrophes`() {
        assertTrue(matches("hi i'm tom  nice to meet you", listOf("Hi, I'm Tom. Nice to meet you.")))
        assertTrue(matches("I’m a cook", listOf("I'm a cook.")))
        assertTrue(matches("nina works in a cafe", listOf("Nina works in a café.")))
        assertFalse(matches("Im a cook", listOf("I'm a cook.")))
        assertFalse(matches("  ", listOf("")))
    }

    @Test
    fun `a test takes short and long forms, a missing apostrophe and stray punctuation as the same answer`() {
        assertTrue(matchesLoosely("I am from Spain", listOf("I'm from Spain.")))
        assertTrue(matchesLoosely("i'm from spain!!", listOf("I am from Spain.")))
        assertTrue(matchesLoosely("Im a cook", listOf("I'm a cook.")))
        assertTrue(matchesLoosely("I dont like it", listOf("I don't like it.")))
        assertTrue(matchesLoosely("I do not like it", listOf("I don't like it.")))
        assertTrue(matchesLoosely("I cannot swim", listOf("I can't swim.")))
        assertTrue(matchesLoosely("She will not come", listOf("She won't come.")))
        assertTrue(matchesLoosely("He has gone", listOf("He's gone.")))
        assertTrue(matchesLoosely("He is a cook", listOf("He's a cook.")))
        assertTrue(matchesLoosely("I would go", listOf("I'd go.")))
        assertTrue(matchesLoosely("Tom is a cook", listOf("Tom's a cook.")))
        assertTrue(matchesLoosely("its cold", listOf("It's cold.")))
        assertTrue(matchesLoosely("twenty one", listOf("twenty-one")))
        assertTrue(matchesLoosely("Yes I am", listOf("Yes, I am.")))
        // What it must still tell apart: the grammar itself.
        assertFalse(matchesLoosely("He go to work", listOf("He goes to work.")))
        assertFalse(matchesLoosely("I am not", listOf("I am.")))
        assertFalse(matchesLoosely("She will come", listOf("She won't come.")))
        assertFalse(matchesLoosely("  ", listOf("")))
        // Practice keeps asking for the form the unit teaches.
        assertFalse(matches("I am a cook", listOf("I'm a cook.")))
    }

    @Test
    fun `files, clips and language folders are named as the build names them`() {
        assertEquals("A1/u01.json", unitFile(units[0]))
        assertEquals("tom|1|Hello!", clipKey("tom", "Hello!"))
        assertEquals("tom|0.75|Hello!", clipKey("tom", "Hello!", slow = true))
        assertEquals(listOf("fr", "en"), courseLanguages("fr"))
        assertEquals(listOf("pt", "en"), courseLanguages("pt-BR"))
        assertEquals(listOf("en"), courseLanguages("en"))
    }

    @Test
    fun `done steps survive a round trip through the store`() {
        val steps = setOf("a1-u01:episode", "a1-u02:task")
        assertEquals(steps, decodeSteps(encodeSteps(steps)))
        assertEquals(emptySet(), decodeSteps(null))
        assertEquals(setOf("a:b"), decodeSteps("a:b,,junk"))
    }

    @Test
    fun `order chips never come out as the answer and split its neighbours`() {
        val words = listOf("If", "were", "I", "you,", "I'd", "complain")
        val answers = listOf("If I were you, I'd complain.")
        repeat(50) { seed ->
            val order = scrambledOrder(words, answers, kotlin.random.Random(seed))
            assertEquals(words.indices.toSet(), order.toSet())
            assertFalse(matches(order.joinToString(" ") { words[it] }, answers))
            val together = order.zipWithNext().count { (a, b) -> normalizeAnswer(words[a]) to normalizeAnswer(words[b]) in
                listOf("if" to "i", "i" to "were", "were" to "you", "you" to "i'd", "i'd" to "complain") }
            assertTrue(together <= 1, "seed $seed kept $together pairs")
        }
        val two = scrambledOrder(listOf("Hello", "there"), listOf("Hello there."))
        assertEquals(listOf(1, 0), two)
    }
}
