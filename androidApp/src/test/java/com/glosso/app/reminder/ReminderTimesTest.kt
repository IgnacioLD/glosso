package com.glosso.app.reminder

import org.junit.Assert.assertEquals
import org.junit.Test

class ReminderTimesTest {
    private val day = 1_000L
    private val atDay = { offset: Long -> offset * day + 500 } // the reminder at mid-day

    @Test
    fun `today counts while its time is ahead`() =
        assertEquals(listOf(500L, 1_500L, 2_500L), reminderTimes(now = 100, atDay = atDay, skipToday = false, days = 3))

    @Test
    fun `a passed time starts tomorrow`() =
        assertEquals(listOf(1_500L, 2_500L, 3_500L), reminderTimes(now = 600, atDay = atDay, skipToday = false, days = 3))

    @Test
    fun `a practised day is spared`() =
        assertEquals(listOf(1_500L, 2_500L, 3_500L), reminderTimes(now = 100, atDay = atDay, skipToday = true, days = 3))
}
