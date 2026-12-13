package ro.mbyte.sofalog.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.mbyte.sofalog.data.tmdbaccount.TmdbLinkStatus
import ro.mbyte.sofalog.ui.common.ActionCard
import ro.mbyte.sofalog.ui.common.imdbRepository
import ro.mbyte.sofalog.ui.common.serverLink
import ro.mbyte.sofalog.ui.common.tmdbAccount
import ro.mbyte.sofalog.ui.details.DetailScaffold
import ro.mbyte.sofalog.ui.details.parts.DetailIcons

/**
 * The frame every settings page shares: the menu bar over one scrolling column, kept to a readable
 * width and centred so a tablet does not stretch the rows edge to edge. [side] is the gap to the
 * screen's edges, which only a phone ever reaches.
 */
@Composable
fun SettingsPage(
    title: String,
    onMenu: () -> Unit,
    message: String? = null,
    onMessageShown: () -> Unit = {},
    side: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    DetailScaffold(title, onMenu, message, onMessageShown) { modifier ->
        Box(modifier.verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = side, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

/** A paragraph of explanation, in the dim tone the settings pages use for it. */
@Composable
fun SettingsNote(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The heading over one section of a settings page that holds more than one. */
@Composable
fun SettingsSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
}

/**
 * Settings: the web app's sections, as far as they exist on a device. Log out is the Server page's
 * unlink, offered here while linked. Users is not here: a device token is refused on every
 * `/auth/` route (D-040), so the phone can never manage accounts; Jellyfin is a server-side scan
 * and has no place here either.
 */
@Composable
fun SettingsScreen(
    onMenu: () -> Unit,
    onAbout: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
    onTmdb: () -> Unit,
    onImdb: () -> Unit,
    onAccount: () -> Unit,
    onServer: () -> Unit,
) {
    val link = serverLink()
    val server by link.status.collectAsStateWithLifecycle()
    val status by tmdbAccount().status.collectAsStateWithLifecycle(TmdbLinkStatus())
    val imdbKey by imdbRepository().hasKey.collectAsStateWithLifecycle(false)
    // Unlinking from Log out says how it went here, as the Server page would.
    val message by link.message.collectAsStateWithLifecycle()
    var confirmUnlink by remember { mutableStateOf(false) }
    SettingsPage("Settings", onMenu, message, { link.message.value = null }) {
        ActionCard(
            DetailIcons.Box,
            "Backup & Restore",
            "Restore your library from a sofalog backup, a Ticket Box backup or a Trakt export, or create a backup of what is on this device.",
            onRestore,
        )
        ActionCard(
            DetailIcons.Close,
            "Delete data",
            "Remove your movies and shows, or everything sofalog keeps on this device.",
            onDelete,
        )
        ActionCard(
            DetailIcons.Star,
            "TMDB account",
            "Link your own TMDB account: import what it holds once, and keep your ratings, watchlist and favorites in sync.",
            onTmdb,
            badge = when {
                status.broken -> "Link again needed"
                status.linked -> "Linked as @${status.account?.tmdbUsername}"
                else -> "Not linked"
            },
        )
        ActionCard(
            DetailIcons.Imdb,
            "IMDb ratings",
            "Show IMDb scores on movie, show and episode pages, using your own free OMDb key.",
            onImdb,
            badge = if (imdbKey) "Key saved" else "Not set up",
        )
        ActionCard(
            DetailIcons.Person,
            "Account",
            "Your time zone and the country for where-to-watch listings.",
            onAccount,
        )
        ActionCard(
            DetailIcons.Server,
            "Server",
            "Link this phone to your own sofalog server by signing in on it in your browser.",
            onServer,
            badge = when {
                !server.loaded -> null
                server.linked -> "Linked"
                server.awaiting -> "Waiting for the browser"
                else -> "Not linked"
            },
        )
        ActionCard(
            DetailIcons.Close,
            "Log out",
            "Remove this app's link to a sofalog server. What is on this device stays.",
            onClick = { confirmUnlink = true },
            enabled = server.linked,
            badge = if (server.loaded && !server.linked) "Not linked to a server" else null,
        )
        ActionCard(
            DetailIcons.Globe,
            "About",
            "The story behind sofalog, where your data lives, and where to find the community.",
            onAbout,
        )
    }

    if (confirmUnlink) {
        UnlinkSheet(server.address.orEmpty()) { confirmUnlink = false }
    }
}
