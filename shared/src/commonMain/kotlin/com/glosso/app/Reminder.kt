package com.glosso.app

import com.glosso.app.platform.KeyValueStore
import com.glosso.app.platform.PlatformContext
import com.glosso.app.platform.keyValueStore
import com.glosso.app.platform.todayEpochDay
import com.glosso.app.resources.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.jetbrains.compose.resources.getString

/**
 * The platform's local notifications for the daily reminder: no server and no
 * Google services, so it works the same on F-Droid. Installed by the Android app
 * and the iOS entry point; null on the web, where the reminder is not offered.
 */
interface ReminderAlarms {
    /**
     * Replaces every planned reminder with one a day at [minuteOfDay] (local
     * time) for the next [days] days, starting tomorrow when [skipToday] or when
     * today's time has passed.
     */
    fun schedule(context: PlatformContext, minuteOfDay: Int, skipToday: Boolean, days: Int, title: String, body: String)

    /** Removes every planned reminder. */
    fun cancel(context: PlatformContext)
}

var reminderAlarms: ReminderAlarms? = null

/** What the learner chose; [answered] is true once the offer on Today got a yes or a no. */
data class ReminderSettings(
    val enabled: Boolean = false,
    val minuteOfDay: Int = REMINDER_DEFAULT_MINUTE,
    val answered: Boolean = false,
)

/**
 * A daily reminder that stays polite: off until the learner says yes, at the time
 * they pick, never on a day they already practised, and only for the next
 * [REMINDER_DAYS_AHEAD] days. Every visit plans those days again, so a learner
 * who stops opening the app gets three reminders and then silence, not a nag
 * every evening forever.
 */
object ReminderNotifications {

    private const val FILE = "glosso_reminder"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_MINUTE = "minute"
    private const val KEY_ANSWERED = "answered"

    private var prefs: KeyValueStore? = null

    // Answered until read, so the offer never flashes in and out on start.
    private val _settings = MutableStateFlow(ReminderSettings(answered = true))
    val settings: StateFlow<ReminderSettings> = _settings.asStateFlow()

    fun ensureInitialized(context: PlatformContext) {
        if (prefs != null) return
        val loaded = keyValueStore(context, FILE)
        prefs = loaded
        _settings.value = ReminderSettings(
            enabled = loaded.getBoolean(KEY_ENABLED, false),
            minuteOfDay = loaded.getString(KEY_MINUTE)?.toIntOrNull() ?: REMINDER_DEFAULT_MINUTE,
            answered = loaded.getBoolean(KEY_ANSWERED, false),
        )
    }

    /** Turns the reminder on at [minuteOfDay]. */
    fun enable(context: PlatformContext, minuteOfDay: Int) =
        save(context, ReminderSettings(enabled = true, minuteOfDay = minuteOfDay, answered = true))

    /** Turns it off; the offer does not come back. */
    fun disable(context: PlatformContext) =
        save(context, _settings.value.copy(enabled = false, answered = true))

    private fun save(context: PlatformContext, value: ReminderSettings) {
        ensureInitialized(context)
        _settings.value = value
        prefs?.edit {
            putBoolean(KEY_ENABLED, value.enabled)
            putString(KEY_MINUTE, value.minuteOfDay.toString())
            putBoolean(KEY_ANSWERED, value.answered)
        }
    }

    /**
     * Plans the next reminders from the saved choice and today's practice. Called
     * on every visit and after every scored answer, so a day already practised
     * is skipped and the three-day window moves with the learner.
     */
    suspend fun replan(context: PlatformContext, practicedToday: Boolean) {
        val alarms = reminderAlarms ?: return
        ensureInitialized(context)
        val current = _settings.value
        if (!current.enabled) {
            alarms.cancel(context)
            return
        }
        alarms.schedule(
            context,
            minuteOfDay = current.minuteOfDay,
            skipToday = practicedToday,
            days = REMINDER_DAYS_AHEAD,
            title = getString(Res.string.reminder_notification_title),
            body = getString(Res.string.reminder_notification_body),
        )
    }
}

internal const val REMINDER_DEFAULT_MINUTE = 19 * 60
internal const val REMINDER_DAYS_AHEAD = 3

/** Whether [progress] has an answer today, which spares today's reminder. */
internal fun practicedToday(progress: ProgressData, today: Long = todayEpochDay()): Boolean =
    (progress.days[today.toString()] ?: 0) > 0

/**
 * Whether Today offers the reminder: where the platform has notifications, after
 * the first finished lesson (Glosso has shown what a session is), until answered.
 */
internal fun reminderOfferDue(settings: ReminderSettings, progress: ProgressData, available: Boolean = reminderAlarms != null): Boolean =
    available && !settings.answered && progress.finishedLessons.isNotEmpty()
