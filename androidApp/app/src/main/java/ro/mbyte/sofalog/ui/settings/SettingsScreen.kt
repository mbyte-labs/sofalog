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
import ro.mbyte.sofalog.donate.Donations
import ro.mbyte.sofalog.ui.common.ActionCard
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
 * Settings: the web app's sections, as far as they exist on a device. There is no Log out: a
 * device has a link, not a session, and unlinking is on the Server page. Users is not here: a
 * device token is refused on every
 * `/auth/` route (D-040), so the phone can never manage accounts; Jellyfin is a server-side scan
 * and has no place here either.
 */
@Composable
fun SettingsScreen(
    onMenu: () -> Unit,
    onAbout: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
    onServices: () -> Unit,
    onAccount: () -> Unit,
    onServer: () -> Unit,
) {
    val server by serverLink().status.collectAsStateWithLifecycle()
    val status by tmdbAccount().status.collectAsStateWithLifecycle(TmdbLinkStatus())
    var message by remember { mutableStateOf<String?>(null) }
    SettingsPage("Settings", onMenu, message, { message = null }) {
        ActionCard(
            DetailIcons.Person,
            "Account",
            "Your time zone, the country for where-to-watch listings, and whether your copies are shown.",
            onAccount,
        )
        ActionCard(
            DetailIcons.Box,
            "Backup & Restore",
            "Restore your library from a sofalog backup, a Ticket Box backup or a Trakt export, or create a backup of what is on this device.",
            onRestore,
        )
        // The TMDB account and IMDb ratings sit one tap in; a link that broke still shows here.
        ActionCard(
            DetailIcons.Star,
            "External services",
            "Your TMDB account and IMDb ratings, each connected with your own account or key.",
            onServices,
            badge = if (status.broken) "TMDB: link again needed" else null,
        )
        ActionCard(
            DetailIcons.Server,
            "Server",
            if (server.linked) {
                "Linked to your sofalog server. Sync now or unlink this phone."
            } else {
                "Link this phone to your own sofalog server by signing in on it in your browser."
            },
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
            "Delete data",
            "Remove your movies and shows, or everything sofalog keeps on this device.",
            onDelete,
        )
        // A donation and nothing more: it unlocks nothing. What a tap does is the build's own.
        ActionCard(
            DetailIcons.Coffee,
            "Buy me a coffee",
            "The app stays free either way",
            { message = Donations.TAP_MESSAGE },
        )
        ActionCard(
            DetailIcons.Globe,
            "About",
            "The story behind sofalog, where your data lives, and where to find the community.",
            onAbout,
        )
    }
}
