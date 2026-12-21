package com.glosso.app

import com.glosso.app.resources.*
import java.util.Locale
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The account copy exists in every language of the app and keeps the promises
 * the feature rests on: signing in is optional, no password reaches Glosso,
 * signing out leaves the progress on the device, and deleting says what goes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountCopyTest {

    private val locales = listOf("es", "en", "fr", "de", "ru", "hi", "ar").map(Locale::forLanguageTag)

    private val keys = listOf(
        Res.string.settings_account,
        Res.string.settings_recovery,
        Res.string.settings_recovery_subtitle,
        Res.string.recovery_intro,
        Res.string.google_linked,
        Res.string.google_continue,
        Res.string.google_success,
        Res.string.google_error_no_account,
        Res.string.google_error_failed,
        Res.string.google_error_conflict,
        Res.string.sync_row_title,
        Res.string.sync_row_subtitle,
        Res.string.sync_row_signed_in,
        Res.string.sync_intro,
        Res.string.sync_continue_with,
        Res.string.sync_browser_note,
        Res.string.sync_privacy,
        Res.string.sync_signed_in_as,
        Res.string.sync_signed_in_with,
        Res.string.sync_done,
        Res.string.sync_saving,
        Res.string.sync_saved_today,
        Res.string.sync_saved_on,
        Res.string.sync_waiting,
        Res.string.sync_sign_out,
        Res.string.sync_sign_out_note,
        Res.string.sync_signed_out,
        Res.string.sync_error_failed,
        Res.string.sync_error_conflict,
        Res.string.sync_delete_body,
    )

    @Test
    fun `the account copy exists and is localized in every language`() {
        val english = LocalizedStrings(Locale.ENGLISH)
        for (locale in locales) {
            val localized = LocalizedStrings(locale)

            for (key in keys) {
                val value = localized.getString(key)
                assertTrue("$locale: string $key is blank", value.isNotBlank())
                assertFalse("$locale: string $key uses an em dash", value.contains('\u2014'))
            }
            if (locale.language != "en") {
                assertNotEquals("$locale: the intro is not translated", english.getString(Res.string.sync_intro), localized.getString(Res.string.sync_intro))
                assertNotEquals("$locale: the delete warning is not translated", english.getString(Res.string.sync_delete_body), localized.getString(Res.string.sync_delete_body))
            }
            assertTrue("$locale: linked does not name the account", localized.getString(Res.string.google_linked, "ana@example.com").contains("ana@example.com"))
            assertTrue("$locale: signed in does not name the account", localized.getString(Res.string.sync_signed_in_as, "ana@example.com").contains("ana@example.com"))
            assertTrue("$locale: the button does not name the provider", localized.getString(Res.string.sync_continue_with, "Codeberg").contains("Codeberg"))
            assertTrue("$locale: signed in does not name the provider", localized.getString(Res.string.sync_signed_in_with, "Codeberg").contains("Codeberg"))
            assertTrue("$locale: last saved does not say when", localized.getString(Res.string.sync_saved_on, "12 Dec").contains("12 Dec"))
            // The app is named where it promises to work without an account and never to see a password.
            assertTrue("$locale: the intro must name Glosso", localized.getString(Res.string.sync_intro).contains("Glosso"))
            assertTrue("$locale: the privacy line must name Glosso", localized.getString(Res.string.sync_privacy).contains("Glosso"))
        }
    }
}
