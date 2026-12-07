package com.glosso.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReminderOfferTest {
    private val fresh = ProgressData()
    private val oneLesson = ProgressData(finishedLessons = listOf("l1"))

    @Test
    fun offeredOnceAFirstLessonIsDone() {
        assertFalse(reminderOfferDue(ReminderSettings(), fresh, available = true))
        assertTrue(reminderOfferDue(ReminderSettings(), oneLesson, available = true))
    }

    @Test
    fun neverAgainOnceAnsweredOrWithoutNotifications() {
        assertFalse(reminderOfferDue(ReminderSettings(answered = true), oneLesson, available = true))
        assertFalse(reminderOfferDue(ReminderSettings(), oneLesson, available = false))
    }

    @Test
    fun todayIsPractisedOnlyWithAnAnswerToday() {
        assertTrue(practicedToday(ProgressData(days = mapOf("20000" to 3)), today = 20_000))
        assertFalse(practicedToday(ProgressData(days = mapOf("19999" to 3)), today = 20_000))
    }
}
