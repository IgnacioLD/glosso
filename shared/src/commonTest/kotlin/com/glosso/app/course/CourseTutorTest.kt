package com.glosso.app.course

import com.glosso.app.tutor.TutorProblem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CourseTutorTest {

    /** The local day of an instant in a zone [offsetMinutes] from UTC. */
    private fun zone(offsetMinutes: Int): (Long) -> Long = { (it + offsetMinutes * 60_000L).floorDiv(86_400_000L) }

    private val utcMidnight = 20_809L * 86_400_000L

    @Test
    fun theDailyResetIsSaidInTheLearnersOwnTime() {
        assertEquals(0, localMinuteOfDay(utcMidnight, zone(0)) % 1440)
        assertEquals(60, localMinuteOfDay(utcMidnight, zone(60)), "Madrid in winter: 01:00")
        assertEquals(19 * 60, localMinuteOfDay(utcMidnight, zone(-5 * 60)), "New York: 19:00 the evening before")
        assertEquals(5 * 60 + 30, localMinuteOfDay(utcMidnight, zone(5 * 60 + 30)), "India: 05:30")
        assertEquals(5 * 60 + 45, localMinuteOfDay(utcMidnight, zone(5 * 60 + 45)), "Nepal: 05:45")
    }

    @Test
    fun onlyTheDayRunningOutGetsTheCalmCard() {
        assertTrue(isRest(TutorProblem.OUT_FOR_TODAY))
        assertTrue(isRest(TutorProblem.RESTING))
        assertFalse(isRest(TutorProblem.UNAVAILABLE))
        assertFalse(isRest(null))
    }
}
