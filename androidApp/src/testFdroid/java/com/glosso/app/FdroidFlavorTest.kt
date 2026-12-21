package com.glosso.app

import com.glosso.app.tutor.TutorPro
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

/** The F-Droid build has no Google sign-in and no Google libraries, and statistics start off. */
class FdroidFlavorTest {

    @Test
    fun `no sign-in is installed, so Change phone stays hidden`() {
        Flavor.install()

        assertSame(UnavailableSignIn, accountSignIn)
        assertFalse(accountSignIn.isConfigured)
        assertNull("no in-app tips: support links to Ko-fi", tipJar)
        assertNull("no store to sell a pass", patronPass)
        assertFalse("no Pro: the tutor's other way is the learner's own OpenRouter key", TutorPro.offered)
    }

    @Test
    fun `no Google sign-in or Play services class is on the classpath`() {
        listOf(
            "com.google.android.libraries.identity.googleid.GetGoogleIdOption",
            "com.google.android.gms.common.GoogleApiAvailability",
            "androidx.credentials.playservices.CredentialProviderPlayServicesImpl",
            // F-Droid's scanner flags Play Billing; tips go to Ko-fi in this build and it has no Pro.
            "com.android.billingclient.api.BillingClient",
            "com.glosso.app.PlayPatronPass",
            "com.glosso.app.PlayTipJar",
        ).forEach { name ->
            try {
                Class.forName(name)
                fail("$name must not be in the F-Droid build")
            } catch (_: ClassNotFoundException) {
            }
        }
    }

    @Test
    fun `usage statistics are off until the learner turns them on`() {
        assertEquals(false, BuildConfig.USAGE_STATISTICS_DEFAULT)
    }
}
