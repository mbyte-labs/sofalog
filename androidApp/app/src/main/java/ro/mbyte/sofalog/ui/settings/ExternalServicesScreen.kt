package ro.mbyte.sofalog.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.mbyte.sofalog.R
import ro.mbyte.sofalog.data.tmdbaccount.TmdbLinkStatus
import ro.mbyte.sofalog.ui.common.ActionCard
import ro.mbyte.sofalog.ui.common.imdbRepository
import ro.mbyte.sofalog.ui.common.tmdbAccount
import ro.mbyte.sofalog.ui.common.tmdbKeys
import ro.mbyte.sofalog.ui.details.parts.DetailIcons
import ro.mbyte.sofalog.ui.details.parts.ImdbYellow

/**
 * Settings → External services: the outside services the user connects with their own account or
 * key — the TMDB account link, the OMDb key behind IMDb ratings and a TMDB key of their own. Each card says where its
 * service stands and opens its page. The sofalog server is not here: it is the user's own.
 */
@Composable
fun ExternalServicesScreen(onMenu: () -> Unit, onTmdb: () -> Unit, onImdb: () -> Unit, onTmdbKey: () -> Unit) {
    val status by tmdbAccount().status.collectAsStateWithLifecycle(TmdbLinkStatus())
    val imdbKey by imdbRepository().hasKey.collectAsStateWithLifecycle(false)
    val ownTmdbKey by tmdbKeys().maskedOwn.collectAsStateWithLifecycle(null)
    SettingsPage("External services", onMenu) {
        SettingsNote("Optional services you connect with your own account or key. Sofalog works without them.")
        // Each card wears its service's own logo, bare, in the space the usual icon disc takes.
        ActionCard(
            "TMDB account",
            "Link your own TMDB account: import what it holds once, and keep your ratings, watchlist and favorites in sync.",
            onTmdb,
            badge = when {
                status.broken -> "Link again needed"
                status.linked -> "Linked as @${status.account?.tmdbUsername}"
                else -> "Not linked"
            },
        ) {
            // TMDB's official square logo, the form meant for small sizes: never tinted.
            Image(painterResource(R.drawable.tmdb_logo_square), contentDescription = null, modifier = Modifier.size(40.dp))
        }
        ActionCard(
            "IMDb ratings",
            "Show IMDb scores on movie, show and episode pages, using your own free OMDb key.",
            onImdb,
            badge = if (imdbKey) "Key saved" else "Not set up",
        ) {
            // IMDb's mark in its own yellow, as the detail pages draw it beside a score.
            Icon(DetailIcons.Imdb, contentDescription = null, modifier = Modifier.size(40.dp), tint = ImdbYellow)
        }
        ActionCard(
            "TMDB key",
            "Use your own free TMDB key for titles and search instead of the one in the app.",
            onTmdbKey,
            badge = when {
                ownTmdbKey != null -> "Your key"
                tmdbKeys().hasBuiltIn -> "App's key"
                else -> "Needed"
            },
        ) {
            Image(painterResource(R.drawable.tmdb_logo_square), contentDescription = null, modifier = Modifier.size(40.dp))
        }
    }
}
