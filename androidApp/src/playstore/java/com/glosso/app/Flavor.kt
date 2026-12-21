package com.glosso.app

/**
 * What only the Google Play build wires: Sign in with Google for "Change phone",
 * and tips and patron passes through Play Billing (Play allows no other way to pay).
 */
internal object Flavor {
    fun install() {
        GoogleSignIn.serverClientId = BuildConfig.GOOGLE_SERVER_CLIENT_ID
        accountSignIn = GoogleSignIn
        tipJar = PlayTipJar
        patronPass = object : PatronPass { // TEMP-EMULATOR
            override suspend fun passes(context: android.content.Context) = listOf(Pass("patron_month", "4,99 €"), Pass("patron_year", "39,99 €"))
            override suspend fun buy(context: android.content.Context, pass: Pass): PassOutcome = PassOutcome.Pending
            override suspend fun unfinished(context: android.content.Context) = emptyList<PassPurchase>()
            override suspend fun finish(context: android.content.Context, purchase: PassPurchase) = Unit
        }
    }
}
