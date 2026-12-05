package ro.mbyte.sofalog.ui.details

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch
import ro.mbyte.sofalog.ui.details.parts.DetailIcons

/**
 * A page under the app's plain top bar: the menu button, as on every page, and a title. There is
 * no Back button anywhere in the app — going back is the system gesture.
 *
 * A [message] is cleared through [onMessageShown] the moment it is taken for display, not when its
 * snackbar ends: a message shared by two pages (the Server link service's, shown by Server and
 * Settings) would otherwise be shown again by the other page when the user leaves mid-snackbar.
 * The snackbar runs in the page's scope, so clearing the key does not cut it short.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScaffold(
    title: String,
    onMenu: () -> Unit,
    message: String?,
    onMessageShown: () -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(message) {
        message?.let {
            onMessageShown()
            scope.launch { snackbar.showSnackbar(it) }
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onMenu) { Icon(DetailIcons.Menu, "Menu") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding -> content(Modifier.fillMaxSize().padding(padding)) }
}
