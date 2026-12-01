package ro.mbyte.sofalog.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import ro.mbyte.sofalog.data.db.ImdbDao
import ro.mbyte.sofalog.data.db.ImdbRatingEntity
import ro.mbyte.sofalog.data.omdb.OmdbClient
import ro.mbyte.sofalog.data.omdb.OmdbException
import ro.mbyte.sofalog.data.omdb.OmdbKeyStore
import ro.mbyte.sofalog.domain.Clock
import ro.mbyte.sofalog.domain.ImdbLookup
import ro.mbyte.sofalog.domain.ImdbRating
import ro.mbyte.sofalog.domain.ImdbSlot
import ro.mbyte.sofalog.domain.OmdbFailure
import ro.mbyte.sofalog.domain.cleanOmdbKey
import ro.mbyte.sofalog.domain.imdbRatingStale
import ro.mbyte.sofalog.domain.maskOmdbKey

/**
 * IMDb scores through the user's own OMDb key (SPEC D-041). Without a saved key nothing here
 * calls anyone and every page hides its IMDb slot. With one, a score is asked for **only when its
 * page is on screen** — the movie, show and episode pages — and kept for a week; nothing fetches
 * in a loop, a list or the catalog refresh, because the free key allows 1,000 requests a day.
 */
class ImdbRepository(
    private val dao: ImdbDao,
    private val omdb: OmdbClient,
    private val keys: OmdbKeyStore,
    private val clock: Clock,
) {
    /** Whether a key is saved: what shows or hides every IMDb slot. */
    val hasKey: Flow<Boolean> = keys.key.map { it != null }.distinctUntilChanged()

    /** The saved key with all but its end masked, for the settings page; null when none is saved. */
    val maskedKey: Flow<String?> = keys.key.map { it?.let(::maskOmdbKey) }.distinctUntilChanged()

    /**
     * A page's IMDb slot, live: null while no key is saved or the title has no lookup. Collecting
     * it is the page view — a missing or week-old score is fetched then, and a failed fetch
     * leaves whatever was stored.
     */
    fun slot(lookup: Flow<ImdbLookup?>): Flow<ImdbSlot?> = channelFlow {
        combine(hasKey, lookup) { has, wanted -> wanted.takeIf { has } }
            .distinctUntilChanged()
            .collectLatest { wanted ->
                if (wanted == null) {
                    send(null)
                    return@collectLatest
                }
                launch { refreshIfStale(wanted) }
                dao.observe(wanted.cacheKey).collect { row ->
                    send(ImdbSlot(row?.rating, row?.votes, loaded = row != null))
                }
            }
    }

    private suspend fun refreshIfStale(lookup: ImdbLookup) {
        val key = keys.key.value ?: return
        val now = clock.read().now
        val held = dao.get(lookup.cacheKey)
        if (held != null && !imdbRatingStale(held.fetchedAt, now)) return
        val rating = try {
            omdb.rating(key, lookup)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OmdbException) {
            // IMDb not knowing the title is an answer worth keeping; anything else is retried on
            // the next view, with the stored score — if any — still showing.
            if (e.reason != OmdbFailure.NOT_FOUND) return
            ImdbRating(null, null)
        }
        // The key was removed while the request was out: its cache went with it.
        if (keys.key.value == null) return
        dao.put(ImdbRatingEntity(lookup.cacheKey, rating.rating, rating.votes, now))
    }

    /**
     * Checks [raw] against OMDb with one request, then saves it. Throws [OmdbException]: BAD_KEY
     * when the text is no key or OMDb refuses it, UNAVAILABLE when OMDb cannot be reached — in
     * both cases nothing is saved. A key whose daily limit is spent is a working key.
     */
    suspend fun saveKey(raw: String) {
        val key = cleanOmdbKey(raw) ?: throw OmdbException(OmdbFailure.BAD_KEY)
        try {
            omdb.rating(key, ImdbLookup(PROBE_ID))
        } catch (e: OmdbException) {
            if (e.reason != OmdbFailure.LIMIT && e.reason != OmdbFailure.NOT_FOUND) throw e
        }
        keys.write(key)
    }

    /** Forgets the key and every score it fetched. */
    suspend fun removeKey() {
        keys.write(null)
        dao.clear()
    }

    private companion object {
        /** A title every IMDb mirror has; only whether the key is accepted is read from the answer. */
        const val PROBE_ID = "tt0111161"
    }
}
