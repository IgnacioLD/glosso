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
 * Patron passes as consumable one-time products in the Play Console (ids in
 * [PRODUCT_IDS], the same the server lists in `GLOSSO_TUTOR_PATRON_PRODUCTS`).
 * A pass never renews; it is consumed only after the server has verified it
 * with Google and answered the patron code ([finish]), so it can be bought
 * again when it ends. Until then it stays owned and comes back from [unfinished].
 * Unlike a tip, nothing here is consumed on sight.
 */
object PlayPatronPass : PatronPass {

    val PRODUCT_IDS = listOf("patron_month", "patron_year")

    private val lock = Mutex()
    private var client: BillingClient? = null
    private var details: Map<String, ProductDetails> = emptyMap()

    /** The purchase sheet now open; Play answers it through [onPurchases]. */
    private var waiting: CancellableContinuation<PassOutcome>? = null

    private val onPurchases = PurchasesUpdatedListener { result, purchases ->
        // Every billing client hears every purchase: a tip's is not ours to answer.
        val ours = purchases.orEmpty().filter { purchase -> purchase.products.any { it in PRODUCT_IDS } }
        if (result.responseCode == BillingResponseCode.OK && ours.isEmpty()) return@PurchasesUpdatedListener
        val outcome = when (result.responseCode) {
            BillingResponseCode.OK -> paidPasses(PRODUCT_IDS, ours.map(::asOwned)).firstOrNull()?.let { PassOutcome.Bought(it) }
                ?: PassOutcome.Pending
            BillingResponseCode.USER_CANCELED -> PassOutcome.Cancelled
            else -> PassOutcome.Failed
        }
        waiting?.let { if (it.isActive) it.resume(outcome) }
        waiting = null
    }

    override suspend fun passes(context: Context): List<Pass> {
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
            .map { (product, offer) -> Pass(product.productId, offer.formattedPrice) }
    }

    override suspend fun buy(context: Context, pass: Pass): PassOutcome {
        val activity = context.findActivity() ?: return PassOutcome.Failed
        val billing = connected(context) ?: return PassOutcome.Failed
        val product = details[pass.id] ?: return PassOutcome.Failed
        val item = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(product)
        product.oneTimePurchaseOfferDetails?.offerToken?.let { item.setOfferToken(it) }
        val flow = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(item.build())).build()
        return suspendCancellableCoroutine { cont ->
            waiting = cont
            cont.invokeOnCancellation { if (waiting === cont) waiting = null }
            val launched = billing.launchBillingFlow(activity, flow)
            if (launched.responseCode != BillingResponseCode.OK && cont.isActive) {
                waiting = null
                cont.resume(PassOutcome.Failed)
            }
        }
    }

    override suspend fun unfinished(context: Context): List<PassPurchase> {
        val billing = connected(context) ?: return emptyList()
        val owned = suspendCancellableCoroutine { cont ->
            billing.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(ProductType.INAPP).build()) { result, purchases ->
                if (cont.isActive) cont.resume(if (result.responseCode == BillingResponseCode.OK) purchases else emptyList())
            }
        }
        return paidPasses(PRODUCT_IDS, owned.map(::asOwned))
    }

    override suspend fun finish(context: Context, purchase: PassPurchase) {
        val billing = connected(context) ?: return
        val params = ConsumeParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()
        // A failed consume leaves the pass in [unfinished]; the next start redeems (the same code) and finishes it.
        suspendCancellableCoroutine { cont -> billing.consumeAsync(params) { _, _ -> if (cont.isActive) cont.resume(Unit) } }
    }

    private fun asOwned(purchase: Purchase): Triple<List<String>, String, Boolean> =
        Triple(purchase.products, purchase.purchaseToken, purchase.purchaseState == Purchase.PurchaseState.PURCHASED)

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
        billing.takeIf { ready }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
