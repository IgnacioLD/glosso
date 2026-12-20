package com.glosso.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClient.ProductType
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Tips as consumable in-app products in the Play Console (ids in [PRODUCT_IDS]):
 * consumed once paid, so the same tip can be given again. Nothing is unlocked,
 * so there is no entitlement to keep; the only duty is to consume every paid
 * purchase, or Play refunds it after three days. A purchase paid while the app
 * was closed (a pending one) is consumed on the next connection ([settle]).
 *
 * Products missing from the Console simply do not come back from the query, and
 * with none the support entries hide themselves.
 */
object PlayTipJar : TipJar {

    /** Cheapest first is decided by price, not by this order. */
    val PRODUCT_IDS = listOf("tip_small", "tip_medium", "tip_large")

    private val lock = Mutex()
    private var client: BillingClient? = null
    private var details: Map<String, ProductDetails> = emptyMap()

    /** The purchase sheet now open; Play answers it through [onPurchases]. */
    private var waiting: CancellableContinuation<TipOutcome>? = null

    private val onPurchases = PurchasesUpdatedListener { result, purchases ->
        // Every billing client hears every purchase: a patron pass ([PlayPatronPass]) is not a tip, and must not be consumed here.
        val tips = purchases.orEmpty().filter(::isTip)
        if (result.responseCode == BillingResponseCode.OK && tips.isEmpty()) return@PurchasesUpdatedListener
        tips.forEach(::consume)
        val outcome = when (result.responseCode) {
            BillingResponseCode.OK -> if (tips.any { it.purchaseState == Purchase.PurchaseState.PURCHASED }) {
                TipOutcome.THANKED
            } else {
                TipOutcome.PENDING
            }
            BillingResponseCode.USER_CANCELED -> TipOutcome.CANCELLED
            else -> TipOutcome.FAILED
        }
        waiting?.let { if (it.isActive) it.resume(outcome) }
        waiting = null
    }

    /** Connects and consumes whatever was paid while the app was closed, before Play refunds it. */
    override suspend fun settle(context: Context) {
        connected(context)
    }

    override suspend fun tips(context: Context): List<Tip> {
        val billing = connected(context) ?: return emptyList()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(
                PRODUCT_IDS.map {
                    QueryProductDetailsParams.Product.newBuilder().setProductId(it).setProductType(ProductType.INAPP).build()
                },
            )
            .build()
        val found = suspendCancellableCoroutine { cont ->
            billing.queryProductDetailsAsync(params) { result, query ->
                if (cont.isActive) {
                    cont.resume(if (result.responseCode == BillingResponseCode.OK) query.productDetailsList else emptyList())
                }
            }
        }
        details = found.associateBy { it.productId }
        return found
            .mapNotNull { product -> product.oneTimePurchaseOfferDetails?.let { offer -> product to offer } }
            .sortedBy { (_, offer) -> offer.priceAmountMicros }
            .map { (product, offer) -> Tip(product.productId, offer.formattedPrice) }
    }

    override suspend fun give(context: Context, tip: Tip): TipOutcome {
        val activity = context.findActivity() ?: return TipOutcome.FAILED
        val billing = connected(context) ?: return TipOutcome.FAILED
        val product = details[tip.id] ?: return TipOutcome.FAILED
        val item = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(product)
        product.oneTimePurchaseOfferDetails?.offerToken?.let { item.setOfferToken(it) }
        val flow = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(item.build())).build()
        return suspendCancellableCoroutine { cont ->
            waiting = cont
            cont.invokeOnCancellation { if (waiting === cont) waiting = null }
            val launched = billing.launchBillingFlow(activity, flow)
            if (launched.responseCode != BillingResponseCode.OK && cont.isActive) {
                waiting = null
                cont.resume(TipOutcome.FAILED)
            }
        }
    }

    private suspend fun connected(context: Context): BillingClient? = lock.withLock {
        val billing = client ?: BillingClient.newBuilder(context.applicationContext)
            .setListener(onPurchases)
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .enableAutoServiceReconnection()
            .build()
            .also { client = it }
        if (billing.connectionState == BillingClient.ConnectionState.CONNECTED) return@withLock billing
        val ready = suspendCancellableCoroutine { cont ->
            billing.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (cont.isActive) cont.resume(result.responseCode == BillingResponseCode.OK)
                }

                override fun onBillingServiceDisconnected() = Unit
            })
        }
        if (!ready) return@withLock null
        billing.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(ProductType.INAPP).build()) { result, owned ->
            if (result.responseCode == BillingResponseCode.OK) owned.filter(::isTip).forEach(::consume)
        }
        billing
    }

    private fun isTip(purchase: Purchase): Boolean = purchase.products.any { it in PRODUCT_IDS }

    private fun consume(purchase: Purchase) {
        if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED) return
        val params = ConsumeParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()
        // A failed consume is retried by the next connection's purchase query.
        client?.consumeAsync(params) { _, _ -> }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
