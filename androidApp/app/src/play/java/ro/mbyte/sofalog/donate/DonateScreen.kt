package ro.mbyte.sofalog.donate

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ro.mbyte.sofalog.BuildConfig
import ro.mbyte.sofalog.ui.common.SurfaceCard
import ro.mbyte.sofalog.ui.details.parts.DetailIcons
import ro.mbyte.sofalog.ui.details.parts.open
import ro.mbyte.sofalog.ui.settings.SettingsNote
import ro.mbyte.sofalog.ui.settings.SettingsPage
import ro.mbyte.sofalog.ui.theme.StatUp

/** Google Play's own subscriptions screen: every subscription, or one of this app's by [product]. */
private fun manageUrl(product: DonateProduct? = null): String =
    "https://play.google.com/store/account/subscriptions" +
        (product?.let { "?sku=${it.id}&package=${BuildConfig.APPLICATION_ID}" } ?: "")

/**
 * Settings → Buy me a coffee, in the Google Play build (SPEC D-049): a donation through Google
 * Play's billing that unlocks nothing. Top to bottom: the cup, why, the cards that only show after
 * something happened (thank you, a payment in progress, the active monthly support), then the
 * store's answer — a spinner, one of three explanations, or the monthly and one-time options.
 */
@Composable
fun DonateScreen(onMenu: () -> Unit) {
    val context = LocalContext.current
    val vm: DonateViewModel = viewModel(factory = viewModelFactory { initializer { DonateViewModel(context) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val uri = LocalUriHandler.current
    LifecycleResumeEffect(vm) {
        vm.resumed()
        onPauseOrDispose { }
    }

    val store = state.store
    val ready = store as? StoreState.Ready
    SettingsPage(DONATE_TITLE, onMenu, state.message, vm::messageShown) {
        DonateIntro()

        if (state.thanks) ThanksCard(vm::dismissThanks)
        if (state.pending) PendingCard()
        state.support?.let { support ->
            SupportCard(
                supportText(support, ready?.monthly?.firstOrNull { it.product == support.product }?.price),
                onManage = { uri.open(manageUrl(support.product)) },
            )
        }

        when (store) {
            StoreState.Loading -> Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            StoreState.Unavailable -> DonateSection("Support") {
                NoticeCard(
                    "In-app purchases are not available on this device — the Google Play Store is " +
                        "either missing or out of date. Nothing is lost; the app works exactly the same.",
                )
            }
            StoreState.NoResponse -> DonateSection("Support") {
                NoticeCard(
                    "Google Play did not respond. Make sure the Play Store is up to date and you " +
                        "are signed in, then try again.",
                ) {
                    FilledTonalButton(onClick = vm::retry) { Text("Try again") }
                }
            }
            StoreState.Empty -> DonateSection("Support") {
                NoticeCard("Support options are not available right now. Please try again later.")
            }
            is StoreState.Ready -> {
                val busy = state.buying != null
                val buy = { product: DonateProduct -> activity?.let { vm.buy(it, product) } ?: Unit }
                if (store.monthly.isNotEmpty()) {
                    DonateSection("Every month", "Renews every month until you cancel. Cancel any time in Google Play.") {
                        DonateRowsCard(store.monthly) { option ->
                            val current = state.support?.product == option.product
                            OptionRow(
                                option,
                                subtitle = monthlySubtitle(option.product, state.support),
                                price = "${option.price} / mo",
                                current = current,
                                buying = state.buying == option.product,
                                enabled = !busy && state.canSubscribe,
                                onClick = { buy(option.product) },
                            )
                        }
                    }
                }
                if (store.once.isNotEmpty()) {
                    DonateSection("Just once", "A one-off thank you, as many times as you like.") {
                        DonateRowsCard(store.once) { option ->
                            OptionRow(
                                option,
                                subtitle = option.product.subtitle,
                                price = option.price,
                                current = false,
                                buying = state.buying == option.product,
                                enabled = !busy,
                                onClick = { buy(option.product) },
                            )
                        }
                    }
                }
            }
        }

        DonateFooter("Payments are handled by Google Play. $APP_NAME never sees your card details.") {
            // For someone who subscribed on another device or account: nothing here shows it.
            if (state.support == null) {
                TextButton(
                    onClick = { uri.open(manageUrl()) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                ) {
                    Text("Manage subscriptions in Google Play", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------- cards

/** After a purchase completes: it stays until dismissed, unlike a snackbar. */
@Composable
private fun ThanksCard(onDismiss: () -> Unit) {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(DetailIcons.Heart, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(
                "Thank you — genuinely. It means a lot. Enjoy the app.",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            IconButton(onClick = onDismiss) {
                Icon(DetailIcons.Close, "Close", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PendingCard() {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(DonateIcons.Hourglass, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            SettingsNote(
                "Google Play is still processing your payment. There is nothing you need to do — " +
                    "this can take a little while.",
                Modifier.weight(1f),
            )
        }
    }
}

/** The active monthly support, and the way to Google Play's screen that manages or cancels it. */
@Composable
private fun SupportCard(text: String, onManage: () -> Unit) {
    DonateSection("Your support") {
        SurfaceCard(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(DonateIcons.CheckCircle, contentDescription = null, tint = StatUp)
                Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            }
            HorizontalDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onManage)
                    .padding(start = 56.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Manage or cancel", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Opens Google Play",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    OpenExternalIcon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** What the main area says when there are no options to show, with an optional action under it. */
@Composable
private fun NoticeCard(text: String, action: (@Composable () -> Unit)? = null) {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsNote(text)
            action?.invoke()
        }
    }
}

// ---------------------------------------------------------------------------------- options

/**
 * One option. Its right side is the price, a spinner while its own purchase sheet is open, or a
 * check on the user's [current] monthly support — which keeps its full colour but cannot be tapped.
 */
@Composable
private fun OptionRow(
    option: DonateOption,
    subtitle: String,
    price: String,
    current: Boolean,
    buying: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    DonateRow(
        option.product.icon,
        option.product.title,
        subtitle,
        onClick = onClick,
        tint = if (current) StatUp else MaterialTheme.colorScheme.primary,
        clickable = enabled && !current,
        faded = !(enabled || current || buying),
    ) {
        when {
            buying -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            current -> Icon(DetailIcons.Check, "Your current support", tint = StatUp)
            else -> Text(
                price,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private val DonateProduct.icon: ImageVector
    get() = when (this) {
        DonateProduct.ESPRESSO -> DonateIcons.CupOutline
        DonateProduct.BIG_COFFEE -> DetailIcons.Coffee
        DonateProduct.PASTRY -> DonateIcons.Croissant
        DonateProduct.ROUND -> DetailIcons.Coffee
        DonateProduct.MONTH -> DonateIcons.CafeCup
    }
