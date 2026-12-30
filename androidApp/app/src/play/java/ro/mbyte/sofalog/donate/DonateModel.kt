package ro.mbyte.sofalog.donate

/*
 * What the "Buy me a coffee" page shows, free of any Google class so the unit tests can run it.
 * A donation unlocks nothing and the app keeps no record of one (SPEC D-049): everything here is
 * rebuilt from what Google Play answers each time the page opens.
 */

/**
 * The five things on offer. [id] is the product id in the Play Console, where the price is set:
 * the three monthly ones are subscriptions with one auto-renewing base plan each, the two others
 * are one-time products, consumed on purchase so they can be bought again.
 */
enum class DonateProduct(val id: String, val monthly: Boolean, val title: String, val subtitle: String) {
    ESPRESSO("coffee_monthly_espresso", true, "An espresso", "A small one, every month"),
    BIG_COFFEE("coffee_monthly_big", true, "A big coffee", "The one that actually wakes me up"),
    PASTRY("coffee_monthly_pastry", true, "Coffee and a pastry", "Now we are talking"),
    ROUND("coffee_once_round", false, "A round of coffees", "A one-off thank you"),
    MONTH("coffee_once_month", false, "A month of coffees", "Very generous of you");

    companion object {
        fun of(id: String): DonateProduct? = entries.firstOrNull { it.id == id }
    }
}

/** One option as the store sells it here: [price] is the store's own text for the user's country. */
data class DonateOption(val product: DonateProduct, val price: String, val micros: Long)

/** The page's main area: exactly one of these at a time. */
sealed interface StoreState {
    data object Loading : StoreState

    /** No usable Play Store on this device. */
    data object Unavailable : StoreState

    /** The store did not answer; the one state with a "Try again". */
    data object NoResponse : StoreState

    /** The store answered with no products. */
    data object Empty : StoreState

    /** Both lists cheapest first. */
    data class Ready(val monthly: List<DonateOption>, val once: List<DonateOption>) : StoreState
}

/** The user's active monthly support; [renewing] is false once they cancelled it. */
data class Support(val product: DonateProduct, val renewing: Boolean)

data class DonateState(
    val store: StoreState = StoreState.Loading,
    /** The option whose purchase sheet is open. */
    val buying: DonateProduct? = null,
    /** A purchase completed while this page was alive. Never set from an old purchase. */
    val thanks: Boolean = false,
    val pending: Boolean = false,
    val support: Support? = null,
    /** Google Play has answered what the user subscribes to; until then [support] says nothing. */
    val supportKnown: Boolean = false,
    val message: String? = null,
) {
    /**
     * Whether a monthly option may be bought: only once Google Play has said there is no active
     * subscription. An unknown answer is not "none" — a second one would be charged beside the first.
     */
    val canSubscribe: Boolean get() = supportKnown && support == null
}

/** Why a purchase did not happen, as Google Play's answer sorts into the page's five messages. */
enum class PurchaseFailure(val text: String) {
    OWNED("You already have this. Thank you."),
    UNREACHABLE("Google Play is unreachable right now. Please try again later."),
    UNAVAILABLE("In-app purchases are not available on this device."),
    FAILED("The purchase did not go through. Nothing has been charged."),
    NOT_STARTED("Google Play could not start the purchase. Please try again."),
}

/** The first row of "Your support". [price] is the monthly option's, when the store listed it. */
fun supportText(support: Support, price: String?): String = when {
    !support.renewing ->
        "Auto-renew is off — your support runs until the end of the current period. Thank you for it."
    price != null -> "You are supporting $APP_NAME with $price a month. Thank you."
    else -> "You are supporting $APP_NAME every month. Thank you."
}

/** What a monthly option says under its title, given the user's support. */
fun monthlySubtitle(product: DonateProduct, support: Support?): String = when {
    support == null -> product.subtitle
    support.product == product -> "Your current support"
    !support.renewing -> "Available when your current support ends"
    else -> "Cancel your current support first to switch"
}

/** The options the store returned, sorted into the page's two lists, cheapest first. */
fun storeStateOf(options: List<DonateOption>, failed: Boolean, unavailable: Boolean): StoreState = when {
    options.isNotEmpty() -> StoreState.Ready(
        options.filter { it.product.monthly }.sortedBy { it.micros },
        options.filterNot { it.product.monthly }.sortedBy { it.micros },
    )
    unavailable -> StoreState.Unavailable
    failed -> StoreState.NoResponse
    else -> StoreState.Empty
}
