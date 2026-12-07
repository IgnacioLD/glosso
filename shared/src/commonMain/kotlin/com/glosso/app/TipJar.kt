package com.glosso.app

import com.glosso.app.platform.PlatformContext

/** A tip the store sells: its product id and the price as the store formats it. */
data class Tip(val id: String, val price: String)

enum class TipOutcome {
    /** Paid. */
    THANKED,

    /** Accepted but paid later (cash at a shop, a slow bank): it still counts as a yes. */
    PENDING,
    CANCELLED,
    FAILED,
}

/**
 * Tips through the app store's own billing. Google Play lets an app take money
 * for its developer only through Play Billing: a link to an outside donation
 * page (Ko-fi) is a "call to action" to another payment method and can get an
 * update rejected. So the Play build sets [tipJar] and every support entry sells
 * tips here instead; builds where an outside link is fine (F-Droid, the web)
 * leave it null and link to [KOFI_URL].
 */
interface TipJar {
    /** The tips on sale, cheapest first. Empty when the store cannot sell them now (or none are set up). */
    suspend fun tips(context: PlatformContext): List<Tip>

    /** Opens the store's payment sheet for [tip]. On Android [context] must be an Activity's. */
    suspend fun give(context: PlatformContext, tip: Tip): TipOutcome

    /** Finishes tips the store left open (paid while the app was closed); called at startup. */
    suspend fun settle(context: PlatformContext)
}

/** Set by the Google Play build at startup; null where an outside donation link is allowed. */
var tipJar: TipJar? = null
