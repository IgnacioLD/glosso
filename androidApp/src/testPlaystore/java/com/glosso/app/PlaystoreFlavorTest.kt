package com.glosso.app

import com.glosso.app.tutor.TutorPro
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Google Play build keeps Sign in with Google and asks before sending statistics. */
class PlaystoreFlavorTest {

    @Test
    fun `Google sign-in is the account sign-in`() {
        Flavor.install()

        assertSame(GoogleSignIn, accountSignIn)
        assertEquals(BuildConfig.GOOGLE_SERVER_CLIENT_ID.isNotBlank(), accountSignIn.isConfigured)
    }

    @Test
    fun `tips and patron passes go through Play Billing, each with its own products`() {
        Flavor.install()

        assertSame(PlayTipJar, tipJar)
        assertSame(PlayPatronPass, patronPass)
        assertTrue("Pro is the pass, sold through Play Billing only", TutorPro.offered)
        assertEquals(listOf("patron_month", "patron_year"), PlayPatronPass.PRODUCT_IDS)
        assertEquals(emptySet<String>(), PlayTipJar.PRODUCT_IDS.intersect(PlayPatronPass.PRODUCT_IDS.toSet()))
    }

    @Test
    fun `only a paid pass is handed to the server, never a tip or a payment still pending`() {
        val owned = listOf(
            Triple(listOf("tip_small"), "tip-token", true),
            Triple(listOf("patron_month"), "pending-token", false),
            Triple(listOf("patron_year"), "paid-token", true),
        )

        assertEquals(listOf(PassPurchase("patron_year", "paid-token")), paidPasses(PlayPatronPass.PRODUCT_IDS, owned))
    }

    @Test
    fun `usage statistics stay off until the learner accepts the prompt`() {
        assertEquals(false, BuildConfig.USAGE_STATISTICS_DEFAULT)
        assertEquals(true, BuildConfig.USAGE_STATISTICS_ASK)
    }
}
