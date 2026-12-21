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
        patronPass = PlayPatronPass
    }
}
