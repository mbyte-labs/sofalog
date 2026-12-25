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
import ro.mbyte.sofalog.data.tmdb.TmdbClient
import ro.mbyte.sofalog.data.tmdb.TmdbException
import ro.mbyte.sofalog.data.tmdb.TmdbKeys
import ro.mbyte.sofalog.ui.common.SurfaceCard
import ro.mbyte.sofalog.ui.common.attempt
import ro.mbyte.sofalog.ui.common.tmdbClient
import ro.mbyte.sofalog.ui.common.tmdbKeys
import ro.mbyte.sofalog.ui.details.parts.ChoiceSheet
import ro.mbyte.sofalog.ui.details.parts.SheetAction
import ro.mbyte.sofalog.ui.details.parts.open

private const val TMDB_KEY_URL = "https://www.themoviedb.org/settings/api"

class TmdbKeyViewModel(private val keys: TmdbKeys, private val tmdb: TmdbClient) : ViewModel() {
    /** The user's own key, masked; null when none is saved. */
    val savedKey = keys.maskedOwn.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val hasBuiltIn = keys.hasBuiltIn
    val busy = MutableStateFlow(false)

    /** Why the last Save did not save, said under the field. */
    val error = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)

    fun save(key: String, onSaved: () -> Unit) {
        if (busy.value) return
        busy.value = true
        error.value = null
        viewModelScope.launch {
            attempt { keys.save(key, tmdb) }
                .onSuccess {
                    message.value = "Key saved. The app now uses it for TMDB."
                    onSaved()
                }
                .onFailure { e ->
                    error.value = when ((e as? TmdbException)?.reason) {
                        TmdbException.Reason.BAD_KEY -> "TMDB did not accept this key. Check that you copied all of it."
                        TmdbException.Reason.UNAVAILABLE ->
                            "Couldn't reach TMDB to check the key. Check your connection and try again."
                        else -> "The key could not be saved. Try again."
                    }
                }
            busy.value = false
        }
    }

    fun remove() {
        keys.remove()
        message.value = "Key removed."
    }
}

/**
 * Settings → External services → TMDB key (SPEC D-047): the user's own TMDB key, used for every
 * TMDB call in place of the one built into the app. Optional while the build carries a key.
 */
@Composable
fun TmdbKeyScreen(onMenu: () -> Unit, onAbout: () -> Unit) {
    val keys = tmdbKeys()
    val tmdb = tmdbClient()
    val vm: TmdbKeyViewModel = viewModel(factory = viewModelFactory { initializer { TmdbKeyViewModel(keys, tmdb) } })
    val savedKey by vm.savedKey.collectAsStateWithLifecycle()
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
    val afterRemoval = if (vm.hasBuiltIn) {
        "The app goes back to its built-in key."
    } else {
        "This version has no key of its own, so search and new titles stop working until you save one."
    }

    SettingsPage("TMDB key", onMenu, message, { vm.message.value = null }) {
        SettingsNote(
            if (vm.hasBuiltIn) {
                "Titles, search and artwork come from TMDB. The app has a key for it that everyone using this " +
                    "version shares, so you don't need your own. Save one if TMDB stops accepting the shared " +
                    "key, or if you prefer not to depend on it."
            } else {
                "Titles, search and artwork come from TMDB, which needs a key. This version of the app has " +
                    "none, so save your own: it is free."
            },
        )
        TextButton(onClick = onAbout) { Text("About TMDB and your data") }

        savedKey?.let { masked ->
            SurfaceCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Your key is in use", style = MaterialTheme.typography.titleMedium)
                    Text(masked, style = MaterialTheme.typography.bodyLarge)
                    SettingsNote("It is stored encrypted on this device only, and is never part of a backup.")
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
                Step(1, "Sign in to TMDB, or create a free account.")
                Step(2, "Open the API page of your TMDB settings and request a key for personal use.")
                Step(3, "Copy the API key or the read access token (either works), paste it below and save.")
                OutlinedButton(
                    onClick = { uri.open(TMDB_KEY_URL) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) { Text("Open TMDB's API page") }
            }
        }

        SurfaceCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (savedKey == null) "Your TMDB key" else "Replace the key", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it.trim()
                        vm.error.value = null
                    },
                    label = { Text("TMDB key") },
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
                SettingsNote(
                    "Saving checks the key with TMDB once. If you linked a TMDB account, you may be asked to " +
                        "link it again after changing the key.",
                )
            }
        }
    }

    if (confirmRemove) {
        ChoiceSheet(
            title = "Remove your TMDB key?",
            subject = savedKey.orEmpty(),
            note = afterRemoval,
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
