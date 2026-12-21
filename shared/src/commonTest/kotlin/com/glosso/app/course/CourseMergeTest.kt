package com.glosso.app.course

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** How two devices' copies of the course become one: the rules a learner's progress depends on. */
class CourseMergeTest {

    private fun both(a: CourseProgressState, b: CourseProgressState): CourseProgressState {
        val merged = mergeCourseProgress(a, b)
        assertEquals(merged, mergeCourseProgress(b, a), "the merge depends on who does it")
        assertEquals(merged, mergeCourseProgress(merged, a), "merging again changes it")
        return merged
    }

    @Test
    fun `steps done on either device are done and none is ever undone`() {
        val phone = CourseProgressState(done = setOf("a1-u01:story", "a1-u01:words"))
        val tablet = CourseProgressState(done = setOf("a1-u01:words", "a1-u02:story"))
        assertEquals(setOf("a1-u01:story", "a1-u01:words", "a1-u02:story"), both(phone, tablet).done)
        // A blank device takes nothing away, in either direction.
        assertEquals(phone, both(phone, CourseProgressState()))
    }

    @Test
    fun `the start chosen last stands on both devices even when it is lower`() {
        val placed = CourseProgressState(start = "B1", startUnit = "b1-u04", placedAt = 100)
        // A retake on the other device, later, that places the learner lower: level and jump go together.
        val retaken = CourseProgressState(start = "A2", placedAt = 200)
        assertEquals(retaken, both(placed, retaken))
        // And a jump made after that stands in its turn.
        val jumped = CourseProgressState(start = "A2", startUnit = "a2-u05", placedAt = 300)
        assertEquals(jumped, both(retaken, jumped))
        assertEquals(jumped, both(placed, jumped))
    }

    @Test
    fun `a start nobody chose or from before placements had a time yields to one that was chosen`() {
        val chosen = CourseProgressState(start = "A2", placedAt = 100)
        // A new phone whose onboarding was skipped starts at A1 with no time: signing in does not drag the account there.
        assertEquals("A2", both(CourseProgressState(start = "A1"), chosen).start)
        assertEquals("A2", both(CourseProgressState(start = "C1", startUnit = "c1-u02"), chosen).start)
        assertEquals(chosen, both(CourseProgressState(), chosen))
        // Two old records: every device picks the same one, the further.
        val old = both(CourseProgressState(start = "A2", startUnit = "a2-u03"), CourseProgressState(start = "B1"))
        assertEquals("B1" to null, old.start to old.startUnit)
        assertEquals("a2-u05", both(CourseProgressState(start = "A2", startUnit = "a2-u03"), CourseProgressState(start = "A2", startUnit = "a2-u05")).startUnit)
        assertEquals(null, both(CourseProgressState(), CourseProgressState()).start)
    }

    @Test
    fun `any order of merging any starts gives the same result and steps only add up`() {
        val states = listOf(
            CourseProgressState(setOf("a1-u01:story"), "B1", "b1-u04", 100),
            CourseProgressState(setOf("a1-u02:story"), "A2", null, 200),
            CourseProgressState(setOf("a1-u03:story"), "A2", "a2-u05", 200),
            CourseProgressState(setOf("a1-u04:story"), "C1"),
            CourseProgressState(setOf("a1-u05:story")),
            CourseProgressState(emptySet(), "A1", null, 200),
        )
        for (a in states) for (b in states) for (c in states) {
            assertEquals(mergeCourseProgress(mergeCourseProgress(a, b), c), mergeCourseProgress(a, mergeCourseProgress(b, c)), "grouping matters for $a, $b, $c")
            assertEquals(mergeCourseProgress(a, b), mergeCourseProgress(b, a))
        }
        val all = states.reduce(::mergeCourseProgress)
        assertEquals(all, states.reversed().reduce(::mergeCourseProgress))
        assertEquals(5, all.done.size)
        assertEquals(Triple("A2", "a2-u05", 200L), Triple(all.start, all.startUnit, all.placedAt))
    }

    @Test
    fun `a record from before placements had a time still reads`() {
        val old = kotlinx.serialization.json.Json.decodeFromString<CourseProgressState>("""{"done":["a1-u01:story"],"start":"A2","startUnit":"a2-u02"}""")
        assertEquals(CourseProgressState(setOf("a1-u01:story"), "A2", "a2-u02", placedAt = 0), old)
    }

    private val day = 20_000L
    private fun word(id: String, step: Int = 0, due: Long = day, lapses: Int = 0, at: Long = 0, back: Long = 0) =
        ReviewItem("a1-u01", WORD, id, step, due, lapses, at, back)

    /** The one copy both devices end with, whoever merges. */
    private fun winner(a: ReviewItem, b: ReviewItem): ReviewItem {
        val merged = mergeReview(listOf(a), listOf(b)).single()
        assertEquals(merged, mergeReview(listOf(b), listOf(a)).single(), "the merge depends on who does it")
        return merged
    }

    @Test
    fun `the copy with the later activity wins`() {
        val morning = word("tea", step = 1, due = day + 1, at = 100)
        val evening = word("tea", step = 2, due = day + 3, at = 200)
        assertEquals(evening, winner(morning, evening))
        // Later is later even when it is a step back: a wrong answer in the evening.
        val missed = word("tea", step = 0, due = day + 1, lapses = 1, at = 300)
        assertEquals(missed, winner(evening, missed))
        // A copy from before the sync existed has no time: any activity since wins.
        assertEquals(morning, winner(word("tea", step = 4, due = day + 30), morning))
    }

    @Test
    fun `a word marked known on one device stays known`() {
        val known = markKnown(listOf(word("tea", at = 100)), word("tea", at = 100)).single().copy(at = 150)
        // The other device answered it later, without having heard.
        val answered = word("tea", step = 2, due = day + 3, at = 900)
        assertTrue(winner(known, answered).retired)
        assertTrue(winner(known, word("tea")).retired)
        // Known on both: still known.
        assertTrue(winner(known, known.copy(at = 400)).retired)
    }

    @Test
    fun `a word brought back after it was known comes back and known again after that stays known`() {
        val known = word("tea", step = 5, due = NEVER, at = 100)
        val back = word("tea", step = 0, due = day, at = 200, back = 200)
        assertFalse(winner(known, back).retired)
        val knownAgain = word("tea", step = 5, due = NEVER, at = 300, back = 200)
        assertTrue(winner(back, knownAgain).retired)
        // Marked known on the other device, after this one brought it back and without having heard of it.
        assertTrue(winner(back, word("tea", step = 5, due = NEVER, at = 250)).retired)
    }

    @Test
    fun `items only one device has are kept in either direction`() {
        val phone = listOf(word("tea", at = 10), word("milk", at = 10))
        val tablet = listOf(word("milk", step = 1, at = 20), ReviewItem("a1-u02", GRAMMAR, "e01", due = day, at = 5))
        val onPhone = mergeReview(phone, tablet)
        val onTablet = mergeReview(tablet, phone)
        assertEquals(onPhone.toSet(), onTablet.toSet())
        assertEquals(listOf("tea", "milk", "e01"), onPhone.map { it.id })
        assertEquals(1, onPhone.first { it.id == "milk" }.step)
        // Nothing local is lost to an empty server, and an empty device takes everything.
        assertEquals(phone, mergeReview(phone, emptyList()))
        assertEquals(phone, mergeReview(emptyList(), phone))
    }

    @Test
    fun `an exercise answered out of review on one device does not come back from the other`() {
        val content = Exercise("e01", "gap", "be", why = "because", text = "I ___ here", answers = listOf("am"))
        val unit = parseUnit("""{"id":"a1-u01","focus":{},"episode":{},"sound":{},"rehearsal":{},"fluency":{}}""").copy(exercises = listOf(content))
        var phone = listOf(ReviewItem("a1-u01", GRAMMAR, "e01", step = GRAMMAR_STEPS - 1, due = day, lapses = 1, at = 100))
        val tablet = phone
        phone = answered(phone, phone.single(), correct = true, unit = unit, today = day).map { it.copy(at = 200) }
        val merged = mergeReview(tablet, phone)
        assertTrue(merged.single().retired)
        assertTrue(dueItems(merged, day + 1_000).isEmpty())
    }

    @Test
    fun `any order of merging any copies gives the same result`() {
        val copies = listOf(
            word("tea", step = 1, due = day + 1, at = 100),
            word("tea", step = 5, due = NEVER, at = 150),
            word("tea", step = 0, due = day, at = 200, back = 200),
            word("tea", step = 2, due = day + 3, at = 900),
            word("tea", step = 5, due = NEVER, at = 250, back = 0),
            word("tea", step = 3, due = day + 7, lapses = 2),
            word("tea", step = 2, due = day + 3, lapses = 1, at = 900),
        )
        fun merge(order: List<ReviewItem>) = order.fold(emptyList<ReviewItem>()) { all, copy -> mergeReview(all, listOf(copy)) }.single()
        val expected = merge(copies)
        for (a in copies) for (b in copies) for (c in copies) {
            val left = mergeReview(mergeReview(listOf(a), listOf(b)), listOf(c))
            val right = mergeReview(listOf(a), mergeReview(listOf(b), listOf(c)))
            assertEquals(left, right, "grouping matters for $a, $b, $c")
            assertEquals(mergeReview(listOf(a), listOf(b)), mergeReview(listOf(b), listOf(a)))
        }
        assertEquals(expected, merge(copies.reversed()))
        assertEquals(expected, merge(copies.shuffled(kotlin.random.Random(7))))
        assertEquals(listOf(expected), mergeReview(listOf(expected), listOf(expected)))
    }

    @Test
    fun `two devices used in turn and offline for a while end the same`() {
        // The server's copy is whatever the last device to sync left: a sync is "merge with the server, then the server takes the result".
        var server = emptyList<ReviewItem>()
        var phone = listOf(word("tea", at = 10), word("milk", at = 10), word("jam", at = 10))
        var tablet = emptyList<ReviewItem>()
        fun sync(device: List<ReviewItem>): List<ReviewItem> = mergeReview(device, server).also { server = it }

        phone = sync(phone)
        tablet = sync(tablet)
        assertEquals(phone.toSet(), tablet.toSet())

        // Offline on both: the phone answers tea and marks milk known; the tablet answers tea later and milk too.
        phone = phone.map { if (it.id == "tea") it.copy(step = 1, due = day + 1, at = 100) else if (it.id == "milk") it.copy(step = 5, due = NEVER, at = 110) else it }
        tablet = tablet.map { if (it.id == "tea") it.copy(step = 0, due = day + 1, lapses = 1, at = 200) else if (it.id == "milk") it.copy(step = 1, due = day + 1, at = 210) else it }
        tablet = tablet + ReviewItem("a1-u02", GRAMMAR, "e07", due = day + 1, lapses = 1, at = 220)

        // Back online one after the other, then each once more.
        tablet = sync(tablet)
        phone = sync(phone)
        tablet = sync(tablet)

        assertEquals(phone.toSet(), tablet.toSet())
        assertEquals(server.toSet(), phone.toSet())
        val tea = phone.first { it.id == "tea" }
        assertEquals(1 to 200L, tea.lapses to tea.at)
        assertTrue(phone.first { it.id == "milk" }.retired)
        assertTrue(phone.any { it.id == "e07" })
        assertEquals(0, phone.first { it.id == "jam" }.step)
    }

    @Test
    fun `the stored form carries the stamps and still reads a line from before them`() {
        val items = listOf(word("I work as a...|or not", step = 2, lapses = 1, at = 1_800_000_000, back = 1_700_000_000), word("plain", lapses = 3))
        assertEquals(items, decodeReview(encodeReview(items)))
        assertEquals("a1-u01|w|0|$day|3|plain", encodeReview(listOf(items[1])))
        assertEquals(word("old", step = 2, lapses = 1), decodeReview("a1-u01|w|2|$day|1|old").single())
    }

    @AfterTest
    fun reset() {
        CourseReview.now = { 0 }
        CourseReview.onChange = {}
        CourseProgress.onChange = {}
        CourseProgress.now = { 0 }
    }

    @Test
    fun `what the learner changes is stamped and told and what a merge brings is not`() {
        var told = 0
        var clock = 1_000L
        CourseReview.now = { clock }
        CourseReview.onChange = { told++ }
        CourseReview.use("merge-test-stamps")
        CourseReview.update { listOf(word("tea"), word("milk")) }
        assertEquals(listOf(1_000L, 1_000L), CourseReview.items.value.map { it.at })

        clock = 2_000
        CourseReview.update { markKnown(it, it.first()) }
        val (tea, milk) = CourseReview.items.value
        assertEquals(listOf(2_000L, 0L, 1_000L), listOf(tea.at, tea.back, milk.at))

        clock = 3_000
        CourseReview.update { bringBack(it, it.first(), day) }
        assertEquals(3_000L to 3_000L, CourseReview.items.value.first().let { it.at to it.back })
        // A change that changes nothing is not a change.
        CourseReview.update { it }
        assertEquals(3, told)

        val merged = CourseReview.mergeIn("merge-test-stamps", listOf(word("jam", at = 50), word("milk", step = 1, at = 5_000)))
        assertEquals(3, told)
        assertEquals(merged, CourseReview.items.value)
        assertEquals(listOf("tea", "milk", "jam"), merged.map { it.id })
        assertEquals(5_000L, merged[1].at)
        // Another course's items merge without touching the one on screen.
        assertEquals(listOf("té"), CourseReview.mergeIn("merge-test-other", listOf(word("té", at = 1))).map { it.id })
        assertEquals(merged, CourseReview.items.value)
    }
}
