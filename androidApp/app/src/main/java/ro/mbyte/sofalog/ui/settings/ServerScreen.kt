package ro.mbyte.sofalog.ui.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.mbyte.sofalog.data.server.ServerException
import ro.mbyte.sofalog.data.server.ServerLinkService
import ro.mbyte.sofalog.data.server.ServerLinkStatus
import ro.mbyte.sofalog.domain.SYNC_PROTOCOL_VERSION
import ro.mbyte.sofalog.domain.isCleartext
import ro.mbyte.sofalog.domain.normalizeAccessCode
import ro.mbyte.sofalog.domain.normalizeServerAddress
import ro.mbyte.sofalog.ui.common.formatInstant
import ro.mbyte.sofalog.ui.common.serverLink
import ro.mbyte.sofalog.ui.details.parts.ChoiceSheet
import ro.mbyte.sofalog.ui.details.parts.SheetAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import kotlin.math.abs

/** Past this the app says the clocks disagree; an upload will wait past ten minutes (D-040). */
private val SKEW_WARNING: Duration = Duration.ofMinutes(3)

/**
 * The link to the user's own sofalog server (D-040): pair by signing in on the server in the
 * browser — or, where the browser cannot hand the app its code, with an access code from the
 * server's Devices page — see the link, unlink. Syncing the library over it is a later step.
 */
@Composable
fun ServerScreen(onMenu: () -> Unit) {
    val service = serverLink()
    val status by service.status.collectAsStateWithLifecycle()
    val message by service.message.collectAsStateWithLifecycle()
    val linking by service.linking.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirmUnlink by remember { mutableStateOf(false) }
    // A plain-http address and what to go on with once the user has accepted the risk.
    var confirmCleartext by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    // The service's store work is a keystore operation and a file write: off the main thread.
    val scope = rememberCoroutineScope()

    fun open(url: String?) {
        url ?: return
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            scope.launch(Dispatchers.IO) { service.cancelPairing() }
            service.message.value = "No browser is installed to sign in with."
        }
    }
    var opening by remember { mutableStateOf(false) }

    fun openAfter(url: suspend () -> String?) {
        if (opening) return
        opening = true
        scope.launch {
            try {
                open(withContext(Dispatchers.IO) { url() })
            } finally {
                opening = false
            }
        }
    }

    fun begin(address: String, name: String) = openAfter { service.startPairing(address, name) }

    // The one-time confirm covers both ways of pairing: either sends the token over the address.
    fun guarded(address: String, action: () -> Unit) {
        if (isCleartext(address)) confirmCleartext = address to action else action()
    }

    // Coming back to the page re-reads the server's configuration, so a revoke from the web shows.
    LifecycleResumeEffect(status.linked) {
        if (status.linked) service.refresh()
        onPauseOrDispose {}
    }

    SettingsPage("Server", onMenu, message, { service.message.value = null }) {
        SettingsNote(
            "Link this phone to your own sofalog server. You sign in on the server in your browser and " +
                "allow this phone there; the server then lists it under Settings → Devices, where you can " +
                "revoke it.",
        )
        when {
            // The stored link is still being read: no form to flash before the linked card.
            !status.loaded -> Unit
            status.linked -> LinkedCard(status, service::refresh) { confirmUnlink = true }
            status.awaiting -> AwaitingCard(
                status.pendingAddress.orEmpty(),
                onReopen = { openAfter { service.approvalUrl() } },
                onCancel = { scope.launch(Dispatchers.IO) { service.cancelPairing() } },
            )
            else -> PairForm(
                busy = linking,
                onPair = { address, name -> guarded(address) { begin(address, name) } },
                onCode = { address, code -> guarded(address) { service.linkByHand(address, code) } },
            )
        }
    }

    confirmCleartext?.let { (address, action) ->
        ChoiceSheet(
            title = "This connection is not encrypted",
            subject = address,
            note = "Anyone on the same network can read your sign-in, this phone's access code and your " +
                "library — and the code never expires. That is fine on a home network you trust; for a " +
                "server reached from outside the home, use https://.",
            actions = listOf(
                SheetAction("Continue anyway", danger = true) {
                    confirmCleartext = null
                    action()
                },
            ),
            onDismiss = { confirmCleartext = null },
        )
    }

    if (confirmUnlink) {
        ChoiceSheet(
            title = "Unlink from the server?",
            subject = status.address.orEmpty(),
            note = "This phone's access code is revoked on the server. What is on this phone stays.",
            actions = listOf(
                SheetAction("Yes, unlink", danger = true) {
                    confirmUnlink = false
                    service.unlink()
                },
            ),
            onDismiss = { confirmUnlink = false },
        )
    }
}

@Composable
private fun PairForm(
    busy: Boolean,
    onPair: (address: String, name: String) -> Unit,
    onCode: (address: String, code: String) -> Unit,
) {
    var address by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(Build.MODEL.orEmpty().take(64)) }
    // Pairing by hand: the access code from the server's Devices page. Held in memory only, never
    // in saved state — it is the credential for the user's library.
    var byHand by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val normalized = normalizeServerAddress(address)
        when {
            normalized == null -> error = "Enter the address you open sofalog at in a browser, like https://media.example.com."
            byHand -> {
                val accessCode = normalizeAccessCode(code)
                if (accessCode == null) {
                    error = "An access code starts with sfl_ and holds only letters, digits, - and _. " +
                        "Copy it whole from the server's Devices page."
                } else {
                    error = null
                    onCode(normalized, accessCode)
                }
            }
            name.isBlank() -> error = "Give this phone a name."
            else -> {
                error = null
                onPair(normalized, name.trim())
            }
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Not linked to a server.", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = address,
                onValueChange = {
                    address = it
                    error = null
                },
                label = { Text("Server address") },
                placeholder = { Text("https://media.example.com") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            if (byHand) {
                OutlinedTextField(
                    value = code,
                    onValueChange = {
                        code = it
                        error = null
                    },
                    label = { Text("Access code") },
                    placeholder = { Text("sfl_…") },
                    supportingText = {
                        Text("From the server's Settings → Devices → Pair a device by hand. The name you give it there is how this phone is listed.")
                    },
                    singleLine = true,
                    // A password keyboard, so the code is not learned or suggested by the keyboard.
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it.take(64)
                        error = null
                    },
                    label = { Text("This phone's name") },
                    supportingText = { Text("How it appears on the server's Devices page.") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Button(onClick = ::submit, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text(
                    when {
                        busy -> "Checking the code…"
                        byHand -> "Link with this code"
                        else -> "Sign in with your browser"
                    },
                )
            }
            if (!byHand) {
                SettingsNote(
                    "Use the same address you open sofalog at in your browser, so the sign-in works — single " +
                        "sign-on included.",
                )
            }
            TextButton(
                onClick = {
                    byHand = !byHand
                    code = ""
                    error = null
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(if (byHand) "Sign in with your browser instead" else "Enter an access code by hand instead")
            }
        }
    }
}

@Composable
private fun AwaitingCard(address: String, onReopen: () -> Unit, onCancel: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Allow this phone in your browser, then come back.", style = MaterialTheme.typography.titleMedium)
            SettingsNote(
                "Sign in on $address if asked, tap Allow, then Open sofalog. The page hands this app a " +
                    "one-time code that only works together with a secret this phone kept.",
            )
            OutlinedButton(onClick = onReopen, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text("Open the browser again")
            }
            TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancel") }
        }
    }
}

@Composable
private fun LinkedCard(status: ServerLinkStatus, onCheck: () -> Unit, onUnlink: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Linked to ${status.address}", style = MaterialTheme.typography.titleMedium)
            val since = status.linkedAt?.let { ", since ${formatInstant(it)}" } ?: ""
            SettingsNote(
                // Linked by hand, the name is the one given on the server, which this app never saw.
                status.deviceName?.let { "This phone is “$it” on the server's Devices page$since." }
                    ?: "This phone is listed on the server's Devices page under the name its access code was given$since.",
            )
            when (status.configError) {
                ServerException.Reason.UNAUTHORIZED -> ErrorLine(
                    "The server no longer accepts this phone — it was probably revoked from the web. Unlink " +
                        "and pair again.",
                )
                ServerException.Reason.UNREACHABLE -> ErrorLine("Couldn't reach the server just now.")
                ServerException.Reason.REDIRECTED -> ErrorLine(
                    "This address now redirects to another one. Unlink and pair again with the address your " +
                        "browser ends up at.",
                )
                ServerException.Reason.CERTIFICATE -> ErrorLine(
                    "The secure connection to the server failed — its certificate is not one this app trusts.",
                )
                ServerException.Reason.FORBIDDEN, ServerException.Reason.REFUSED ->
                    ErrorLine("The server answered, but not as this app expects. Is it up to date?")
                null -> Unit
            }
            status.config?.let { config ->
                if (config.protocolVersion > SYNC_PROTOCOL_VERSION) {
                    ErrorLine("The server speaks a newer protocol than this app. Update the app.")
                }
                SettingsNote("Server time zone: ${config.timezone} · where-to-watch country: ${config.watchRegion}")
                SettingsNote(
                    config.tmdbLink.username?.let { "The server's TMDB account: @$it" + if (config.tmdbLink.broken) " (needs linking again)" else "" }
                        ?: "The server has no TMDB account linked.",
                )
            }
            status.clockSkew?.takeIf { abs(it.seconds) > SKEW_WARNING.seconds }?.let { skew ->
                val minutes = abs(skew.toMinutes())
                ErrorLine(
                    if (skew.isNegative) "This phone's clock is $minutes minutes behind the server's."
                    else "This phone's clock is $minutes minutes ahead of the server's.",
                )
            }
            SettingsNote(
                "Syncing your library with the server is not built yet: for now this phone and the server " +
                    "each keep their own.",
            )
            OutlinedButton(onClick = onCheck, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Check the connection")
            }
            TextButton(onClick = onUnlink, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Unlink", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun ErrorLine(text: String) {
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}
