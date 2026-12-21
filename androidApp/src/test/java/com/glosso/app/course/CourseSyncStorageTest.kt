package com.glosso.app.course

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * What a sync brings in is on the device for good: it survives the app being
 * closed, for the course on screen and for the others, and an install from
 * before the sync keeps what it had.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CourseSyncStorageTest {

    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val day = 20_000L

    /** Robolectric keeps the singletons across tests but gives each fresh app data: read the files again, as a new process would. */
    private fun newProcess() {
        for (store in listOf(CourseProgress, CourseReview)) {
            store.javaClass.getDeclaredField("prefs").apply { isAccessible = true }.set(store, null)
        }
        CourseReview.javaClass.getDeclaredField("language").apply { isAccessible = true }.set(CourseReview, null)
        CourseProgress.init(app)
        CourseReview.init(app)
    }

    @After
    fun reset() {
        CourseReview.onChange = {}
        CourseProgress.onChange = {}
    }

    @Test
    fun `progress merged in from another device is stored and never shrinks what was here`() {
        newProcess()
        CourseProgress.place("A2")
        CourseProgress.complete("a2-u01", "story")

        val merged = CourseProgress.mergeIn(CourseProgressState(setOf("a1-u01:story"), start = "A1", startUnit = "a2-u03"))

        assertEquals(CourseProgressState(setOf("a1-u01:story", "a2-u01:story"), "A2", "a2-u03"), merged)
        newProcess()
        assertEquals(setOf("a1-u01:story", "a2-u01:story"), CourseProgress.done.value)
        assertEquals("A2" to "a2-u03", CourseProgress.start.value to CourseProgress.startUnit.value)
        // A blank device on the other side changes nothing.
        assertEquals(merged, CourseProgress.mergeIn(CourseProgressState()))
    }

    @Test
    fun `review items merged in are stored per course and found again by the sync`() {
        newProcess()
        CourseReview.use("en")
        CourseReview.update { listOf(ReviewItem("a1-u01", WORD, "tea", due = day)) }

        CourseReview.mergeIn("en", listOf(ReviewItem("a1-u01", WORD, "milk", due = day, at = 5)))
        CourseReview.mergeIn("es", listOf(ReviewItem("a1-u01", WORD, "té", step = 2, due = day, at = 7, back = 3)))

        assertEquals(listOf("tea", "milk"), CourseReview.items.value.map { it.id })
        newProcess()
        assertEquals(setOf("en", "es"), CourseReview.languages)
        assertEquals(listOf(ReviewItem("a1-u01", WORD, "té", step = 2, due = day, at = 7, back = 3)), CourseReview.stored("es"))
        CourseReview.use("es")
        assertEquals(listOf("té"), CourseReview.items.value.map { it.id })
        CourseReview.use("en")
        assertEquals(listOf("tea", "milk"), CourseReview.items.value.map { it.id })
    }

    @Test
    fun `an install from before the sync keeps its items and has them synced once the course opens`() {
        // What the app wrote before: no stamps, no list of languages.
        app.getSharedPreferences(CourseReview.FILE, Context.MODE_PRIVATE).edit()
            .putString(CourseReview.ITEMS + "en", "a1-u01|w|2|$day|1|tea").commit()
        newProcess()
        var told = 0
        CourseReview.onChange = { told++ }
        assertTrue(CourseReview.languages.isEmpty())

        CourseReview.use("en")

        assertEquals(listOf(ReviewItem("a1-u01", WORD, "tea", step = 2, due = day, lapses = 1)), CourseReview.items.value)
        assertEquals(setOf("en"), CourseReview.languages)
        assertEquals(1, told)
    }
}
