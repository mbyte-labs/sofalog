package ro.mbyte.sofalog.data.tmdb

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import ro.mbyte.sofalog.data.SecretKeyStore
import ro.mbyte.sofalog.domain.cleanApiKey
import ro.mbyte.sofalog.domain.effectiveTmdbKey
import ro.mbyte.sofalog.domain.maskApiKey

/**
 * Which TMDB key the device uses (SPEC D-047): the user's own when they saved one, otherwise
 * [builtIn], the build's. A refused key of the user's never falls back to the build's silently —
 * the error says so and the settings page removes it.
 */
class TmdbKeys(private val own: SecretKeyStore, private val builtIn: String) {
    /** The key to call with, read once per request; empty when there is none. */
    val current: String get() = effectiveTmdbKey(own.key.value, builtIn)

    /** Whether there is any key to call with. */
    val available: Flow<Boolean> = own.key.map { effectiveTmdbKey(it, builtIn).isNotEmpty() }.distinctUntilChanged()

    val hasBuiltIn: Boolean get() = builtIn.isNotBlank()

    /** The user's own key with all but its end masked; null when none is saved. */
    val maskedOwn: Flow<String?> = own.key.map { it?.let(::maskApiKey) }.distinctUntilChanged()

    /**
     * Checks [raw] against TMDB with one request, then saves it. Throws [TmdbException]: BAD_KEY
     * when the text is no key or TMDB refuses it, UNAVAILABLE when TMDB cannot be reached — in
     * both cases nothing is saved.
     */
    suspend fun save(raw: String, tmdb: TmdbClient) {
        val key = cleanApiKey(raw) ?: throw TmdbException(TmdbException.Reason.BAD_KEY)
        tmdb.checkKey(key)
        own.write(key)
    }

    /** Forgets the user's key; the app goes back to the build's. */
    fun remove() = own.write(null)
}
