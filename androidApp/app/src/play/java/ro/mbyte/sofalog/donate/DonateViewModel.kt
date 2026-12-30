package ro.mbyte.sofalog.donate

import android.app.Activity
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.android.billingclient.api.AcknowledgePurchaseParams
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
import com.android.billingclient.api.Purchase.PurchaseState
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * The "Buy me a coffee" page's link to Google Play (SPEC D-049) — the one place in the app that
 * touches a Google class. Nothing is stored: the options, an active subscription and a payment
 * still pending are all asked from Google Play each time the page opens or comes back on screen,
 * which is also how a subscription is recognised after a reinstall. The thank-you is set only by
 * a purchase that completes while this page is alive, so an old one never brings it back.
 *
 * A completed purchase is settled here, since there is no server to do it: a subscription is
 * acknowledged, a one-time payment consumed (which is what lets it be bought again). Google Play
 * refunds a purchase that stays unsettled for three days, so every read of the purchases settles
 * what it finds.
 */
class DonateViewModel(context: Context) : ViewModel(), PurchasesUpdatedListener {
    private val _state = MutableStateFlow(DonateState())
    val state: StateFlow<DonateState> = _state

    /** What the purchase sheet needs for each listed option: the store's product and its offer. */
    private var offers: Map<DonateProduct, Pair<ProductDetails, String?>> = emptyMap()

    private val client = BillingClient.newBuilder(context.applicationContext)
        .setListener(this)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    init {
        connect()
    }

    private fun connect() {
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.ok) load() else _state.update { it.copy(store = storeStateOf(emptyList(), true, result.unavailable)) }
            }

            // Auto-reconnection is on: the next call reconnects.
            override fun onBillingServiceDisconnected() = Unit
        })
    }

    /** "Try again", after the store did not answer. */
    fun retry() {
        if (_state.value.store != StoreState.NoResponse) return
        _state.update { it.copy(store = StoreState.Loading) }
        if (client.isReady) load() else connect()
    }

    /**
     * The page is on screen again: the purchase sheet, if one was open, has closed, and the user
     * may be back from cancelling in Google Play.
     */
    fun resumed() {
        _state.update { it.copy(buying = null) }
        if (_state.value.store is StoreState.Ready) viewModelScope.launch { refreshPurchases() }
    }

    fun messageShown() = _state.update { it.copy(message = null) }

    fun dismissThanks() = _state.update { it.copy(thanks = false) }

    private fun load() = viewModelScope.launch {
        val (subsResult, subs) = products(ProductType.SUBS, DonateProduct.entries.filter { it.monthly })
        val (onceResult, once) = products(ProductType.INAPP, DonateProduct.entries.filterNot { it.monthly })
        val found = (subs + once).mapNotNull { details ->
            val product = DonateProduct.of(details.productId) ?: return@mapNotNull null
            offerOf(details)?.let { (option, token) -> Triple(product, DonateOption(product, option.first, option.second), details to token) }
        }
        offers = found.associate { it.first to it.third }
        val results = listOf(subsResult, onceResult)
        val store = storeStateOf(found.map { it.second }, results.any { !it.ok }, results.any { it.unavailable })
        // The purchases are read before the options show: a monthly row must not be tappable
        // while an active subscription is still unknown.
        if (store is StoreState.Ready) refreshPurchases()
        _state.update { it.copy(store = store) }
    }

    /**
     * The price and offer token of one product. A subscription sells its base plan — there is no
     * trial or discount offer to pick, and the last pricing phase is the recurring one.
     */
    private fun offerOf(details: ProductDetails): Pair<Pair<String, Long>, String?>? {
        if (details.productType == ProductType.SUBS) {
            val offers = details.subscriptionOfferDetails.orEmpty()
            val offer = offers.firstOrNull { it.offerId == null } ?: offers.firstOrNull() ?: return null
            val phase = offer.pricingPhases.pricingPhaseList.lastOrNull() ?: return null
            return (phase.formattedPrice to phase.priceAmountMicros) to offer.offerToken
        }
        val offer = details.oneTimePurchaseOfferDetails ?: return null
        return (offer.formattedPrice to offer.priceAmountMicros) to null
    }

    /** Opens Google Play's purchase sheet for one option. Its outcome arrives in [onPurchasesUpdated]. */
    fun buy(activity: Activity, product: DonateProduct) {
        if (_state.value.buying != null) return
        if (product.monthly && !_state.value.canSubscribe) return
        val (details, token) = offers[product] ?: return
        _state.update { it.copy(buying = product) }
        val item = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details)
        token?.let(item::setOfferToken)
        val result = client.launchBillingFlow(activity, BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(item.build())).build())
        if (!result.ok) {
            val failure = if (result.responseCode == BillingResponseCode.USER_CANCELED) null else PurchaseFailure.NOT_STARTED
            _state.update { it.copy(buying = null, message = failure?.text) }
        }
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: List<Purchase>?) {
        val list = purchases.orEmpty()
        val failure = when (result.responseCode) {
            BillingResponseCode.OK, BillingResponseCode.USER_CANCELED -> null
            BillingResponseCode.ITEM_ALREADY_OWNED -> PurchaseFailure.OWNED
            BillingResponseCode.SERVICE_UNAVAILABLE,
            BillingResponseCode.SERVICE_DISCONNECTED,
            BillingResponseCode.NETWORK_ERROR,
            -> PurchaseFailure.UNREACHABLE
            BillingResponseCode.BILLING_UNAVAILABLE,
            BillingResponseCode.FEATURE_NOT_SUPPORTED,
            -> PurchaseFailure.UNAVAILABLE
            else -> PurchaseFailure.FAILED
        }
        _state.update {
            it.copy(
                buying = null,
                thanks = it.thanks || (result.ok && list.any { p -> p.purchaseState == PurchaseState.PURCHASED }),
                pending = it.pending || (result.ok && list.any { p -> p.purchaseState == PurchaseState.PENDING }),
                support = (if (result.ok) supportOf(list) else null) ?: it.support,
                message = failure?.text ?: it.message,
            )
        }
        // A backed-out sheet changed nothing. Anything else is read again: it settles the new
        // purchase, and an "already owned" one-time payment is one left unconsumed, which this fixes.
        if (result.responseCode != BillingResponseCode.USER_CANCELED) viewModelScope.launch { refreshPurchases() }
    }

    /** Reads what the user holds, settles it, and shows the pending card and "Your support" by it. */
    private suspend fun refreshPurchases() {
        val (subsResult, subs) = purchases(ProductType.SUBS)
        val (onceResult, once) = purchases(ProductType.INAPP)
        for (purchase in subs + once) settle(purchase)
        _state.update {
            it.copy(
                pending = if (subsResult.ok && onceResult.ok) (subs + once).any { p -> p.purchaseState == PurchaseState.PENDING } else it.pending,
                support = if (subsResult.ok) supportOf(subs) else it.support,
                supportKnown = it.supportKnown || subsResult.ok,
                // The monthly rows stay disabled until this read succeeds, so say why.
                message = if (!subsResult.ok && !it.supportKnown) it.message ?: PurchaseFailure.UNREACHABLE.text else it.message,
            )
        }
    }

    /** The active monthly support among [purchases], if one is ours and paid. */
    private fun supportOf(purchases: List<Purchase>): Support? = purchases.firstNotNullOfOrNull { purchase ->
        if (purchase.purchaseState != PurchaseState.PURCHASED) return@firstNotNullOfOrNull null
        purchase.products.firstNotNullOfOrNull(DonateProduct::of)?.takeIf { it.monthly }?.let { Support(it, purchase.isAutoRenewing) }
    }

    /** Tells Google Play a paid purchase was received. A failure is retried by the next read. */
    private fun settle(purchase: Purchase) {
        if (purchase.purchaseState != PurchaseState.PURCHASED) return
        val product = purchase.products.firstNotNullOfOrNull(DonateProduct::of) ?: return
        if (!product.monthly) {
            client.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()) { _, _ -> }
        } else if (!purchase.isAcknowledged) {
            client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()) { }
        }
    }

    private suspend fun products(type: String, wanted: List<DonateProduct>): Pair<BillingResult, List<ProductDetails>> =
        suspendCancellableCoroutine { continuation ->
            val params = QueryProductDetailsParams.newBuilder()
                .setProductList(wanted.map { QueryProductDetailsParams.Product.newBuilder().setProductId(it.id).setProductType(type).build() })
                .build()
            client.queryProductDetailsAsync(params) { result, found ->
                if (continuation.isActive) continuation.resume(result to found.productDetailsList)
            }
        }

    private suspend fun purchases(type: String): Pair<BillingResult, List<Purchase>> =
        suspendCancellableCoroutine { continuation ->
            client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(type).build()) { result, found ->
                if (continuation.isActive) continuation.resume(result to found)
            }
        }

    override fun onCleared() {
        client.endConnection()
    }
}

private val BillingResult.ok: Boolean get() = responseCode == BillingResponseCode.OK

/** No usable Play Store here, as against one that did not answer this time. */
private val BillingResult.unavailable: Boolean
    get() = responseCode == BillingResponseCode.BILLING_UNAVAILABLE || responseCode == BillingResponseCode.FEATURE_NOT_SUPPORTED
