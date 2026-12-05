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
import androidx.compose.material3.LinearProgressIndicator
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
import ro.mbyte.sofalog.data.AppSettings
import ro.mbyte.sofalog.data.server.ServerException
import ro.mbyte.sofalog.data.server.ServerLinkService
import ro.mbyte.sofalog.data.server.ServerLinkStatus
import ro.mbyte.sofalog.data.server.ServerSyncStatus
import ro.mbyte.sofalog.domain.LinkQuestions
import ro.mbyte.sofalog.domain.RestoreReport
import ro.mbyte.sofalog.domain.ZoneMode
import ro.mbyte.sofalog.domain.linkQuestions
import ro.mbyte.sofalog.domain.zoneLabel
import ro.mbyte.sofalog.domain.SYNC_PROTOCOL_VERSION
import ro.mbyte.sofalog.domain.UPLOAD_RESEND_REASONS
import ro.mbyte.sofalog.domain.restorePercent
import ro.mbyte.sofalog.domain.restoreProgressLine
import ro.mbyte.sofalog.domain.skipReasonLabel
import ro.mbyte.sofalog.domain.uploadResendCount
import ro.mbyte.sofalog.domain.isCleartext
import ro.mbyte.sofalog.domain.normalizeAccessCode
import ro.mbyte.sofalog.domain.normalizeServerAddress
import ro.mbyte.sofalog.ui.common.attempt
import ro.mbyte.sofalog.ui.common.formatInstant
import ro.mbyte.sofalog.ui.common.imdbRepository
import ro.mbyte.sofalog.ui.common.repository
import ro.mbyte.sofalog.ui.common.serverLink
import ro.mbyte.sofalog.ui.common.serverSync
import ro.mbyte.sofalog.ui.details.parts.ChoiceSheet
import ro.mbyte.sofalog.ui.details.parts.SheetAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.ZoneId
import kotlin.math.abs

/** Past this the app says the clocks disagree; an upload will wait past ten minutes (D-040). */
private val SKEW_WARNING: Duration = Duration.ofMinutes(3)

/**
 * The link to the user's own sofalog server (D-040): pair by signing in on the server in the
 * browser — or, where the browser cannot hand the app its code, with an access code from the
 * server's Devices page — see the link, what is still waiting to be sent to it and how the last
 * pull of the server's library went, unlink. While the phone holds a library of its own and the
 * link's first pull is unsettled, it offers to send that library to the server or to take the
 * server's in its place, and follows the server's import of an upload.
 */
@Composable
fun ServerScreen(onMenu: () -> Unit) {
    val service = serverLink()
    val sync = serverSync()
    val status by service.status.collectAsStateWithLifecycle()
    val syncStatus by sync.status.collectAsStateWithLifecycle(ServerSyncStatus())
    val message by service.message.collectAsStateWithLifecycle()
    val linking by service.linking.collectAsStateWithLifecycle()
    val repo = repository()
    val settings by remember(repo) { repo.observeSettings() }.collectAsStateWithLifecycle(AppSettings())
    // True until read: the OMDb question must not flash up before the key store has answered.
    val hasOmdbKey by imdbRepository().hasKey.collectAsStateWithLifecycle(true)
    var answering by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var confirmUnlink by remember { mutableStateOf(false) }
    var confirmTakeServer by remember { mutableStateOf(false) }
    var confirmUpload by remember { mutableStateOf(false) }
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
            status.linked -> {
                val questions = linkQuestions(settings.linked, settings.serverConfig, settings.zoneMode, hasOmdbKey, settings.omdbAsked)
                if (questions.any) {
                    LinkQuestionsCard(
                        questions = questions,
                        serverZone = settings.serverConfig?.timezone.orEmpty(),
                        ownZone = settings.timeZone,
                        busy = answering,
                        onZone = { mode ->
                            scope.launch {
                                if (attempt { repo.setServerZoneMode(mode) }.isFailure) {
                                    service.message.value = "Could not save the choice. Try again."
                                }
                            }
                        },
                        onUseOmdbKey = {
                            if (!answering) {
                                answering = true
                                scope.launch {
                                    val error = service.useServerOmdbKey()
                                    if (error == null) attempt { repo.markServerOmdbAsked() }
                                    service.message.value = error ?: "The server's OMDb key is saved on this phone. IMDb ratings are on."
                                    answering = false
                                }
                            }
                        },
                        onSkipOmdbKey = { scope.launch { attempt { repo.markServerOmdbAsked() } } },
                    )
                }
                if (syncStatus.awaitingFirstPull) {
                    FirstPullCard(syncStatus, onUpload = { confirmUpload = true }, onTakeServer = { confirmTakeServer = true })
                }
                LinkedCard(status, syncStatus, service::refresh, sync::syncNow) { confirmUnlink = true }
            }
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

    if (confirmTakeServer) {
        ChoiceSheet(
            title = "Use the server's library on this phone?",
            subject = status.address.orEmpty(),
            note = "For every title, this phone's history, ratings, lists and copies are replaced by the " +
                "server's, and a title only this phone holds loses them. Changes made here since linking " +
                "are kept. To keep this phone's library instead, send it to the server.",
            actions = listOf(
                SheetAction("Use the server's library", danger = true) {
                    confirmTakeServer = false
                    sync.takeServerLibrary()
                },
            ),
            onDismiss = { confirmTakeServer = false },
        )
    }

    if (confirmUpload) {
        ChoiceSheet(
            title = "Send this phone's library to the server?",
            subject = status.address.orEmpty(),
            note = "For every title on this phone, the phone's history, ratings, lists and copies replace the " +
                "server's. Titles only the server holds stay as they are, and come to this phone once the " +
                "server has finished. Sending the same library twice changes nothing.",
            actions = listOf(
                SheetAction("Send this phone's library", danger = true) {
                    confirmUpload = false
                    sync.uploadLibrary()
                },
            ),
            onDismiss = { confirmUpload = false },
        )
    }

    if (confirmUnlink) {
        UnlinkSheet(status.address.orEmpty()) { confirmUnlink = false }
    }
}

/**
 * The one confirm before unlinking, shared by this page's linked card and Settings → Log out so
 * both say the same thing and end in the same [ServerLinkService.unlink]. Its result is said in
 * the service's message, which both pages show.
 */
@Composable
fun UnlinkSheet(address: String, onDone: () -> Unit) {
    val service = serverLink()
    ChoiceSheet(
        title = "Unlink from the server?",
        subject = address,
        note = "This phone's access code is revoked on the server. What is on this phone stays.",
        actions = listOf(
            SheetAction("Yes, unlink", danger = true) {
                onDone()
                service.unlink()
            },
        ),
        onDismiss = onDone,
    )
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
private fun LinkedCard(
    status: ServerLinkStatus,
    sync: ServerSyncStatus,
    onCheck: () -> Unit,
    onSyncNow: () -> Unit,
    onUnlink: () -> Unit,
) {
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
                ServerException.Reason.FORBIDDEN, ServerException.Reason.REFUSED, ServerException.Reason.CONFLICT ->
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
            SyncLines(sync)
            PullLines(sync)
            // The upload's report once it has settled the first pull; while unsettled, the card above shows it.
            if (!sync.awaitingFirstPull) sync.uploadReport?.let { UploadReportLines(it) }
            OutlinedButton(
                onClick = onSyncNow,
                enabled = !sync.pushing && !sync.pulling,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(if (sync.pushing || sync.pulling) "Syncing…" else "Sync now") }
            OutlinedButton(onClick = onCheck, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Check the connection")
            }
            TextButton(onClick = onUnlink, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Unlink", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** What the push has done: what is still waiting, what the server could not take. */
@Composable
private fun SyncLines(sync: ServerSyncStatus) {
    SettingsNote(
        when (sync.pending) {
            0 -> "Every change you make on this phone is sent to the server" +
                (sync.lastPushAt?.let { " — last sent ${formatInstant(it)}." } ?: ".")
            1 -> "1 change made on this phone is waiting to be sent to the server."
            else -> "${sync.pending} changes made on this phone are waiting to be sent to the server."
        },
    )
    if (sync.pending > 0 && sync.lastError == ServerException.Reason.UNAUTHORIZED) {
        ErrorLine("The server no longer accepts this phone, so nothing more can be sent. Unlink and pair again.")
    }
    if (sync.unsupported > 0) {
        ErrorLine(
            "${sync.unsupported} of them use something your server does not know yet. Update the server; " +
                "they stay queued until it does.",
        )
    }
    if (sync.refused.isNotEmpty()) {
        val last = sync.refused.last()
        ErrorLine(
            (if (sync.refused.size == 1) "The server could not apply 1 change made here" else
                "The server could not apply ${sync.refused.size} changes made here") +
                (last.message?.let { ": $it" } ?: "."),
        )
    }
}

/** What the pull has done: the server's library coming back to this phone. */
@Composable
private fun PullLines(sync: ServerSyncStatus) {
    val applying = sync.applying
    when {
        sync.awaitingFirstPull -> SettingsNote("Changes made on the server do not reach this phone until you choose above.")
        applying != null -> {
            SettingsNote(
                "Bringing the server's library to this phone: ${applying.fetched} of ${applying.toFetch} " +
                    (if (applying.toFetch == 1) "title" else "titles") + " fetched from TMDB" +
                    (applying.current?.let { " — $it" } ?: "") + ".",
            )
            LinearProgressIndicator(
                progress = { if (applying.toFetch == 0) 0f else applying.fetched.toFloat() / applying.toFetch },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        sync.pulling -> SettingsNote("Reading the server's library…")
        else -> SettingsNote(
            "Changes made on the server reach this phone each time you open the app" +
                (sync.lastPullAt?.let { " — last read ${formatInstant(it)}." } ?: "."),
        )
    }
    sync.pullError?.let { ErrorLine(it) }
    if (sync.pullIncomplete && sync.pullError == null && !sync.pulling) {
        SettingsNote("Some titles couldn't be fetched from TMDB just now; they are brought over next time.")
    }
    if (sync.pullSkipped.isNotEmpty()) {
        val n = sync.pullSkipped.size
        SettingsNote(
            (if (n == 1) "1 entry" else "$n entries") + " of the server's library couldn't be placed on this " +
                "phone — TMDB no longer lists " + (if (n == 1) "it." else "them."),
        )
    }
}

/**
 * The first link's other questions (D-040), each answered once: which zone the phone measures its
 * day in, and — when the server has an OMDb key and the phone none — whether to use the server's.
 */
@Composable
private fun LinkQuestionsCard(
    questions: LinkQuestions,
    serverZone: String,
    ownZone: String?,
    busy: Boolean,
    onZone: (ZoneMode) -> Unit,
    onUseOmdbKey: () -> Unit,
    onSkipOmdbKey: () -> Unit,
) {
    val device = remember { ZoneId.systemDefault().id }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (questions.zone) {
                Text("Which time zone should this phone use?", style = MaterialTheme.typography.titleMedium)
                SettingsNote(
                    "The zone decides where your day ends — which episodes count as aired, and what \"Today\" " +
                        "is — and how every date and time reads. Your history is the same either way. You can " +
                        "change this later under Settings → Account.",
                )
                Button(onClick = { onZone(ZoneMode.SERVER) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("The server's: ${zoneLabel(serverZone)}")
                }
                OutlinedButton(onClick = { onZone(ZoneMode.DEVICE) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("This phone's: " + (ownZone?.let(::zoneLabel) ?: "device default (${zoneLabel(device)})"))
                }
            }
            if (questions.omdb) {
                Text("Use the server's OMDb key?", style = MaterialTheme.typography.titleMedium)
                SettingsNote(
                    "Your server has an OMDb key, and this phone has none. With it, movie, show and episode " +
                        "pages show IMDb's score. It is saved on this phone as its own key — kept if you unlink " +
                        "— and every phone using it shares its 1,000 requests a day.",
                )
                Button(onClick = onUseOmdbKey, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (busy) "Checking the key…" else "Use the server's key")
                }
                TextButton(onClick = onSkipOmdbKey, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("Not now")
                }
            }
        }
    }
}

/**
 * The link's first choice while the phone holds a library of its own: send it to the server, or
 * take the server's. While an upload is unsettled the card follows the server's import instead.
 */
@Composable
private fun FirstPullCard(sync: ServerSyncStatus, onUpload: () -> Unit, onTakeServer: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("This phone has a library of its own", style = MaterialTheme.typography.titleMedium)
            if (sync.uploading) {
                val progress = sync.uploadProgress
                SettingsNote(
                    progress?.let { "The server is importing this phone's library. ${restoreProgressLine(it)}" }
                        ?: "Sending this phone's library to the server…",
                )
                if (progress != null && progress.groupsTotal > 0) {
                    LinearProgressIndicator(progress = { restorePercent(progress) / 100f }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                SettingsNote("The server carries on if you leave the app; it is followed up when you come back.")
                sync.uploadError?.let { ErrorLine(it) }
            } else {
                SettingsNote(
                    "Once linked, the server holds your library and this phone shows the server's. Choose " +
                        "what happens to what was already here; until you do, the server's changes do not reach " +
                        "this phone.",
                )
                sync.uploadReport?.let { UploadReportLines(it) }
                sync.uploadError?.let { ErrorLine(it) }
                Button(onClick = onUpload, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (sync.uploadSendAgain) "Send this phone's library again" else "Send this phone's library")
                }
                OutlinedButton(onClick = onTakeServer, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("Use the server's library")
                }
            }
        }
    }
}

/** What the server's import of this phone's library did, and what it could not take. */
@Composable
private fun UploadReportLines(report: RestoreReport) {
    fun n(count: Int, one: String, many: String = one + "s") = "$count ${if (count == 1) one else many}"
    SettingsNote(
        "The server imported ${n(report.moviesTotal, "movie")} and ${n(report.showsTotal, "show")} from this " +
            "phone: ${n(report.historyInserted, "watch", "watches")} added, ${n(report.ratingsUpserted, "rating")} " +
            "and ${report.watchlistInserted + report.favoritesInserted} list entries written.",
    )
    val resend = uploadResendCount(report)
    if (resend > 0) {
        ErrorLine(
            (if (resend == 1) "1 entry" else "$resend entries") + " didn't reach the server — TMDB couldn't be " +
                "reached, or hasn't listed " + (if (resend == 1) "it" else "them") + " yet. Send again later; " +
                "it replaces rather than duplicates, so that's safe.",
        )
    }
    val gone = report.skippedTotal - resend
    if (gone > 0) {
        val reasons = report.skipped.filter { it.reason !in UPLOAD_RESEND_REASONS }.map { skipReasonLabel(it.reason) }.distinct()
        SettingsNote(
            (if (gone == 1) "1 entry" else "$gone entries") + " couldn't be imported" +
                (if (reasons.isEmpty()) "." else ": " + reasons.joinToString("; ") + "."),
        )
    }
}

@Composable
private fun ErrorLine(text: String) {
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}
