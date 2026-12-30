package ro.mbyte.sofalog.donate

import androidx.compose.runtime.Composable

/**
 * Settings' "Buy me a coffee", as this build has it (SPEC D-049). The Google Play build: the one place Google Play's billing may be used.
 * The other flavor has an object of the same name; `main` sees only what both declare.
 */
object Donations {
    /** The page a tap on the row opens, given the menu button's action: the donation through Google Play. */
    val screen: @Composable (onMenu: () -> Unit) -> Unit = { onMenu -> DonateScreen(onMenu) }
}
