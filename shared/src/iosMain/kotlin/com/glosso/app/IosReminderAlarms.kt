package com.glosso.app

import com.glosso.app.platform.PlatformContext
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.dateByAddingTimeInterval
import platform.Foundation.timeIntervalSince1970
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNCalendarNotificationTrigger
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter

/**
 * The daily reminder on iOS: one calendar notification per planned day. Asking
 * for authorization here shows the system prompt once, when the learner turns
 * the reminder on; afterwards iOS answers without asking.
 */
object IosReminderAlarms : ReminderAlarms {

    private const val ID_PREFIX = "glosso.reminder."
    private const val SLOTS = 7
    private const val DAY_SECONDS = 86_400.0

    private val center get() = UNUserNotificationCenter.currentNotificationCenter()

    override fun schedule(context: PlatformContext, minuteOfDay: Int, skipToday: Boolean, days: Int, title: String, body: String) {
        center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { granted, _ ->
            cancel(context)
            if (!granted) return@requestAuthorizationWithOptions
            val calendar = NSCalendar.currentCalendar
            val now = NSDate()
            val units = NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay
            val atDay = { offset: Long ->
                val parts = calendar.components(units, fromDate = now.dateByAddingTimeInterval(offset * DAY_SECONDS))
                parts.hour = (minuteOfDay / 60).toLong()
                parts.minute = (minuteOfDay % 60).toLong()
                parts
            }
            val nowSeconds = now.timeIntervalSince1970
            (0L..days.coerceAtMost(SLOTS).toLong())
                .filter { offset -> !(skipToday && offset == 0L) }
                .map(atDay)
                .filter { (calendar.dateFromComponents(it)?.timeIntervalSince1970 ?: 0.0) > nowSeconds }
                .take(days)
                .forEachIndexed { slot, parts ->
                    val content = UNMutableNotificationContent().apply {
                        setTitle(title)
                        setBody(body)
                        setSound(UNNotificationSound.defaultSound)
                    }
                    val trigger = UNCalendarNotificationTrigger.triggerWithDateMatchingComponents(parts, repeats = false)
                    center.addNotificationRequest(
                        UNNotificationRequest.requestWithIdentifier(ID_PREFIX + slot, content, trigger),
                        withCompletionHandler = null,
                    )
                }
        }
    }

    override fun cancel(context: PlatformContext) {
        center.removePendingNotificationRequestsWithIdentifiers((0 until SLOTS).map { ID_PREFIX + it })
    }
}
