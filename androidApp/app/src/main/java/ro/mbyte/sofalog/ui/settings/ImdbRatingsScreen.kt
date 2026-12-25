package ro.mbyte.sofalog.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import ro.mbyte.sofalog.data.ImdbRepository
import ro.mbyte.sofalog.data.VideoRepository
import ro.mbyte.sofalog.data.server.ServerLinkService
import ro.mbyte.sofalog.data.omdb.OmdbException
import ro.mbyte.sofalog.domain.OmdbFailure
import ro.mbyte.sofalog.domain.serverOmdbKeyOffered
import ro.mbyte.sofalog.ui.common.SurfaceCard
import ro.mbyte.sofalog.ui.common.attempt
import ro.mbyte.sofalog.ui.common.imdbRepository
import ro.mbyte.sofalog.ui.common.repository
import ro.mbyte.sofalog.ui.common.serverLink
import ro.mbyte.sofalog.ui.details.parts.ChoiceSheet
import ro.mbyte.sofalog.ui.details.parts.SheetAction
import ro.mbyte.sofalog.ui.details.parts.open

private const val OMDB_KEY_URL = "https://www.omdbapi.com/apikey.aspx"

class ImdbRatingsViewModel(
    private val repo: ImdbRepository,
    private val video: VideoRepository,
    private val server: ServerLinkService,
) : ViewModel() {
    /** The saved key, masked; null when none is saved. */
    val savedKey = repo.maskedKey.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * The linked server's OMDb key may be offered (D-040): the server has one and this phone none.
     * False until both are read, so the offer never flashes up over a saved key.
     */
    val serverKeyOffered = combine(video.observeSettings(), repo.hasKey) { settings, has ->
        serverOmdbKeyOffered(settings.linked, settings.serverConfig, has)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val busy = MutableStateFlow(false)

    /** Why the last Save did not save, said under the field. */
    val error = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)

    fun save(key: String, onSaved: () -> Unit) {
        if (busy.value) return
        busy.value = true
        error.value = null
        viewModelScope.launch {
            attempt { repo.saveKey(key) }
                .onSuccess {
                    message.value = "Key saved. IMDb ratings are on."
                    onSaved()
                }
                .onFailure { e ->
                    error.value = when ((e as? OmdbException)?.reason) {
                        OmdbFailure.BAD_KEY ->
                            "OMDb did not accept this key. Check that you copied all of it and that you opened " +
                                "the activation link in OMDb's email."
                        OmdbFailure.UNAVAILABLE ->
                            "Couldn't reach OMDb to check the key. Check your connection and try again."
                        else -> "The key could not be saved. Try again."
                    }
                }
            busy.value = false
        }
    }

    /** Takes the server's key as this phone's own, on the user's yes. */
    fun useServerKey() {
        if (busy.value) return
        busy.value = true
        error.value = null
        viewModelScope.launch {
            val failed = server.useServerOmdbKey()
            if (failed == null) {
                attempt { video.markServerOmdbAsked() }
                message.value = "The server's key is saved on this phone. IMDb ratings are on."
            } else {
                message.value = failed
            }
            busy.value = false
        }
    }

    fun remove() {
        if (busy.value) return
        busy.value = true
        viewModelScope.launch {
            val result = attempt { repo.removeKey() }
            message.value = if (result.isSuccess) "Key removed." else "The key could not be removed. Try again."
            busy.value = false
        }
    }
}

/**
 * Settings → External services → IMDb ratings (SPEC D-041): the user's own OMDb key — how to get one, a field to save
 * it, and a way to remove it. With a key saved the movie, show and episode pages show IMDb's
 * score beside TMDB's; without one the app never contacts OMDb.
 */
@Composable
fun ImdbRatingsScreen(onMenu: () -> Unit, onAbout: () -> Unit) {
    val repo = imdbRepository()
    val video = repository()
    val server = serverLink()
    val vm: ImdbRatingsViewModel = viewModel(factory = viewModelFactory { initializer { ImdbRatingsViewModel(repo, video, server) } })
    val savedKey by vm.savedKey.collectAsStateWithLifecycle()
    val serverKeyOffered by vm.serverKeyOffered.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    // Deliberately not saveable: a typed key is a secret and stays out of the saved instance state.
    var draft by remember { mutableStateOf("") }
    var confirmRemove by remember { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    val focus = LocalFocusManager.current
    val save = {
        focus.clearFocus()
        vm.save(draft) { draft = "" }
    }

    SettingsPage("IMDb ratings", onMenu, message, { vm.message.value = null }) {
        SettingsNote(
            "Sofalog can show a title's IMDb score beside its TMDB score on movie, show and episode pages. " +
                "The scores come from OMDb, a separate service that needs a key of your own — the free one " +
                "is enough. Without a key the app never contacts OMDb and the IMDb score stays hidden.",
        )
        TextButton(onClick = onAbout) { Text("About OMDb and your data") }

        if (serverKeyOffered) {
            SurfaceCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Your server has a key", style = MaterialTheme.typography.titleMedium)
                    SettingsNote(
                        "The sofalog server this phone is linked to has an OMDb key. You can use it instead of " +
                            "getting your own: it is saved on this phone as its key, shown and removed like one, and " +
                            "kept if you unlink. Every phone using it shares its 1,000 requests a day.",
                    )
                    Button(
                        onClick = vm::useServerKey,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) { Text(if (busy) "Checking…" else "Use the server's key") }
                }
            }
        }

        savedKey?.let { masked ->
            SurfaceCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("A key is saved", style = MaterialTheme.typography.titleMedium)
                    Text(masked, style = MaterialTheme.typography.bodyLarge)
                    SettingsNote(
                        "It is stored encrypted on this device only, and is never part of a backup. Removing " +
                            "it hides the IMDb scores and forgets the ones already fetched.",
                    )
                    OutlinedButton(
                        onClick = { confirmRemove = true },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) { Text("Remove key") }
                }
            }
        }

        SurfaceCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("How to get a key", style = MaterialTheme.typography.titleMedium)
                Step(1, "Open OMDb's key page and choose the FREE plan (1,000 requests a day).")
                Step(2, "Enter your email address and submit the form.")
                Step(3, "OMDb emails you the key with an activation link. Open that link — the key does not work until you do.")
                Step(4, "Copy the key from the email, paste it below and save.")
                OutlinedButton(
                    onClick = { uri.open(OMDB_KEY_URL) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) { Text("Open OMDb's key page") }
            }
        }

        SurfaceCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (savedKey == null) "Your OMDb key" else "Replace the key", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it.trim()
                        vm.error.value = null
                    },
                    label = { Text("OMDb key") },
                    singleLine = true,
                    enabled = !busy,
                    isError = error != null,
                    supportingText = error?.let { text -> { Text(text) } },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { if (draft.isNotEmpty()) save() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = save,
                    enabled = !busy && draft.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) { Text(if (busy) "Checking…" else "Save key") }
                SettingsNote("Saving checks the key with OMDb once. A score is then fetched when you open a title's page and kept for a day.")
            }
        }
    }

    if (confirmRemove) {
        ChoiceSheet(
            title = "Remove the OMDb key?",
            subject = savedKey.orEmpty(),
            note = "IMDb scores are hidden and the ones already fetched are forgotten. You can save a key again at any time.",
            actions = listOf(
                SheetAction("Yes, remove", danger = true) {
                    confirmRemove = false
                    vm.remove()
                },
            ),
            onDismiss = { confirmRemove = false },
        )
    }
}

/** One numbered line of a "How to get a key" card. */
@Composable
internal fun Step(number: Int, text: String) {
    Text("$number.  $text", style = MaterialTheme.typography.bodyMedium)
}
