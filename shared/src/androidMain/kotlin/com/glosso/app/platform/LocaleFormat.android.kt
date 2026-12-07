package com.glosso.app.platform

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private fun localeOf(languageTag: String?): Locale =
    languageTag?.let(Locale::forLanguageTag) ?: Locale.getDefault()

/** Arabic defaults to Arabic-Indic digits in some regions; scores and sizes use one digit set. */
private fun westernDigits(locale: Locale): Locale =
    if (locale.language == "ar") Locale.Builder().setLocale(locale).setUnicodeLocaleKeyword("nu", "latn").build() else locale

actual fun formatDecimal(value: Double, decimals: Int, languageTag: String?): String =
    NumberFormat.getNumberInstance(westernDigits(localeOf(languageTag))).apply {
        minimumFractionDigits = decimals
        maximumFractionDigits = decimals
        isGroupingUsed = false
    }.format(value)

actual fun localeLanguage(languageTag: String?): String = localeOf(languageTag).language

actual fun formatWeekdayDayMonth(epochDay: Long, languageTag: String): String {
    val locale = Locale.forLanguageTag(languageTag)
    return LocalDate.ofEpochDay(epochDay)
        .format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale))
}

actual fun formatDayShortMonth(epochDay: Long): String =
    LocalDate.ofEpochDay(epochDay).format(DateTimeFormatter.ofPattern("d MMM"))

actual fun narrowWeekdayNames(): List<String> =
    (1..7).map { day -> DayOfWeek.of(day).getDisplayName(TextStyle.NARROW, Locale.getDefault()) }

@Composable
actual fun currentLocaleTag(): String = LocalConfiguration.current.locales[0].toLanguageTag()

private fun timePattern(): String = DateFormat.getBestDateTimePattern(Locale.getDefault(), "jm")

actual fun formatTimeOfDay(minuteOfDay: Int): String =
    DateTimeFormatter.ofPattern(timePattern(), Locale.getDefault())
        .format(java.time.LocalTime.of(minuteOfDay / 60, minuteOfDay % 60))

actual fun uses24HourClock(): Boolean = 'H' in timePattern() || 'k' in timePattern()
