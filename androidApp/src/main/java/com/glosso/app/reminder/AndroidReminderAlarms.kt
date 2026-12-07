package com.glosso.app.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import androidx.core.content.getSystemService
import com.glosso.app.ReminderAlarms
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * The daily reminder on Android: one inexact alarm per planned day, which needs
 * no exact-alarm permission and lets the system batch the wake-up (a reminder a
 * few minutes late is fine). The plan is saved so a reboot, which clears every
 * alarm, can restore it ([ReminderReceiver]).
 */
object AndroidReminderAlarms : ReminderAlarms {

    private const val PREFS = "glosso_reminder_plan"
    private const val KEY_TIMES = "times"
    internal const val KEY_TITLE = "title"
    internal const val KEY_BODY = "body"
    private const val SLOTS = 7
    private const val REQUEST_BASE = 4_200

    /** Inexact, but never more than this late. */
    private const val WINDOW_MS = 15 * 60 * 1000L

    override fun schedule(context: Context, minuteOfDay: Int, skipToday: Boolean, days: Int, title: String, body: String) {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val times = reminderTimes(
            now = System.currentTimeMillis(),
            atDay = { offset -> today.plusDays(offset).atTime(LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)).atZone(zone).toInstant().toEpochMilli() },
            skipToday = skipToday,
            days = days.coerceAtMost(SLOTS),
        )
        prefs(context).edit {
            putString(KEY_TIMES, times.joinToString(","))
            putString(KEY_TITLE, title)
            putString(KEY_BODY, body)
        }
        arm(context, times)
    }

    override fun cancel(context: Context) {
        prefs(context).edit { remove(KEY_TIMES) }
        arm(context, emptyList())
    }

    /** Re-arms the saved times still ahead: after a reboot or an app update. */
    fun restore(context: Context) {
        val now = System.currentTimeMillis()
        arm(context, savedTimes(context).filter { it > now })
    }

    internal fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun savedTimes(context: Context): List<Long> =
        prefs(context).getString(KEY_TIMES, null).orEmpty().split(',').mapNotNull { it.toLongOrNull() }

    private fun arm(context: Context, times: List<Long>) {
        val alarms = context.getSystemService<AlarmManager>() ?: return
        repeat(SLOTS) { slot ->
            val pending = alarmIntent(context, slot)
            val at = times.getOrNull(slot)
            if (at == null) alarms.cancel(pending) else alarms.setWindow(AlarmManager.RTC_WAKEUP, at, WINDOW_MS, pending)
        }
    }

    private fun alarmIntent(context: Context, slot: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_BASE + slot,
        Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.ACTION_REMIND),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

/**
 * The next [days] reminder times: [atDay] gives the reminder's time on the day
 * [offset] days from today. Today is left out once its time has passed or when
 * [skipToday] (already practised).
 */
internal fun reminderTimes(now: Long, atDay: (offset: Long) -> Long, skipToday: Boolean, days: Int): List<Long> =
    (0L..days.toLong())
        .filter { offset -> !(skipToday && offset == 0L) }
        .map(atDay)
        .filter { it > now }
        .take(days)
