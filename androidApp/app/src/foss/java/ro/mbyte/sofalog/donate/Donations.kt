package ro.mbyte.sofalog.donate

import androidx.compose.runtime.Composable

/**
 * Settings' "Buy me a coffee", as this build has it (SPEC D-049). The plain APK and a build from source: no Google service, so no payment in the app.
 * The other flavor has an object of the same name; `main` sees only what both declare.
 */
object Donations {
    /** The page a tap on the row opens, given the menu button's action: links to Ko-fi and GitHub Sponsors. */
    val screen: @Composable (onMenu: () -> Unit) -> Unit = { onMenu -> DonateScreen(onMenu) }
}
