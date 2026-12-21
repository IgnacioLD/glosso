package com.glosso.app.tutor

import com.glosso.app.Pass
import com.glosso.app.PassOutcome
import com.glosso.app.PassPurchase
import com.glosso.app.PatronPass
import com.glosso.app.api.GlossoApi
import com.glosso.app.appApi
import com.glosso.app.patronPass
import com.glosso.app.platform.PlatformContext

/** How buying or confirming a pass ended, for the screen to say. */
enum class ProOutcome {
    ACTIVE,

    /** Paid later (cash at a shop, a slow bank): Pro starts when the payment completes. */
    PENDING,
    CANCELLED,

    /** Nothing was bought, or the store says the purchase is not valid. */
    FAILED,

    /** Paid, and Glosso could not confirm it yet: it is confirmed at the next start. */
    LATER,
}

/**
 * Pro: the tutor with more time each day and better models, for a pass bought in the app store
 * (docs/BILLING.md). The store only takes the payment; the server confirms it and answers the
 * code that every tutor call then carries. Where no store sells a pass ([patronPass] is null, as
 * in the F-Droid build) there is no Pro and nothing here runs.
 */
object TutorPro {
    /** True in the builds that sell a pass. */
    val offered: Boolean get() = patronPass != null

    suspend fun buy(context: PlatformContext, pass: Pass, shop: PatronPass, api: GlossoApi = appApi): ProOutcome =
        when (val outcome = shop.buy(context, pass)) {
            is PassOutcome.Bought -> confirm(outcome.purchase, api) { shop.finish(context, it) }
            PassOutcome.Pending -> ProOutcome.PENDING
            PassOutcome.Cancelled -> ProOutcome.CANCELLED
            PassOutcome.Failed -> ProOutcome.FAILED
        }

    /** Confirms what the store left open (paid offline, or while the app was closed). Called at every start. */
    suspend fun settle(context: PlatformContext, shop: PatronPass, api: GlossoApi = appApi) {
        TutorStore.init(context)
        shop.unfinished(context).forEach { purchase -> confirm(purchase, api) { shop.finish(context, it) } }
    }

    /**
     * Buy, confirm at the server, keep the code, and only then tell the store the pass was
     * delivered: the store refunds a purchase nobody finished, so one the server never
     * confirmed is never lost to the learner. [finish] is the store's ([PatronPass.finish]).
     */
    internal suspend fun confirm(purchase: PassPurchase, api: GlossoApi, finish: suspend (PassPurchase) -> Unit): ProOutcome =
        when (val answer = api.redeemPass(purchase)) {
            is TutorAnswer.Ok -> if (TutorStore.savePro(answer.value.code, answer.value.lastDay)) {
                finish(purchase)
                ProOutcome.ACTIVE
            } else {
                ProOutcome.LATER
            }
            is TutorAnswer.Refused -> when (answer.problem) {
                // The pass has ended: finishing it lets a new one be bought.
                TutorProblem.PURCHASE_EXPIRED -> ProOutcome.FAILED.also { finish(purchase) }
                TutorProblem.PURCHASE_INVALID -> ProOutcome.FAILED
                TutorProblem.PURCHASE_PENDING -> ProOutcome.PENDING
                else -> ProOutcome.LATER
            }
        }
}
