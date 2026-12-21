package com.glosso.app

import com.glosso.app.platform.PlatformContext

/** A patron pass the store sells: its product id and the price as the store formats it. */
data class Pass(val id: String, val price: String)

/** A paid pass, not yet handed to the server: what `POST /v1/tutor/patron/play` takes. */
data class PassPurchase(val productId: String, val purchaseToken: String)

sealed interface PassOutcome {
    /** Paid: redeem [purchase] at the server, then call [PatronPass.finish]. */
    data class Bought(val purchase: PassPurchase) : PassOutcome

    /** Accepted but paid later (cash at a shop, a slow bank): it shows up in [PatronPass.unfinished] once paid. */
    data object Pending : PassOutcome
    data object Cancelled : PassOutcome
    data object Failed : PassOutcome
}

/**
 * Patron passes through the app store's own billing: supporting Glosso gives a
 * higher daily tutor allowance (docs/BILLING.md). A pass is a one-time purchase
 * that never renews. The store is only the till: the server checks the purchase
 * with the store and answers the patron code (docs/TUTOR-CHAT-CONTRACT.md).
 *
 * The order matters, because the store refunds a purchase nobody finished within
 * three days: buy, redeem at the server, then [finish]. A purchase the server could
 * not be reached for stays in [unfinished] and is redeemed at the next start.
 */
interface PatronPass {
    /** The passes on sale, cheapest first. Empty when the store cannot sell them now (or none are set up). */
    suspend fun passes(context: PlatformContext): List<Pass>

    /** Opens the store's payment sheet for [pass]. On Android [context] must be an Activity's. */
    suspend fun buy(context: PlatformContext, pass: Pass): PassOutcome

    /** Paid passes the server has not confirmed yet (bought offline, or paid while the app was closed). */
    suspend fun unfinished(context: PlatformContext): List<PassPurchase>

    /** Tells the store the pass was delivered, so it can be bought again later. Only after the server answered a code. */
    suspend fun finish(context: PlatformContext, purchase: PassPurchase)
}

/** Set by the Google Play build at startup; null where the store sells nothing (F-Droid, the web), which use a patron code instead. */
var patronPass: PatronPass? = null

/** The purchases among [owned] that are paid passes: (product ids, token, paid) triples as the store lists them. */
fun paidPasses(passIds: Collection<String>, owned: List<Triple<List<String>, String, Boolean>>): List<PassPurchase> =
    owned.filter { (_, _, paid) -> paid }.mapNotNull { (products, token, _) ->
        products.firstOrNull { it in passIds }?.let { PassPurchase(it, token) }
    }
