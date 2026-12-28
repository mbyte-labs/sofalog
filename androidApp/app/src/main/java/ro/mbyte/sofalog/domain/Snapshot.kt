package ro.mbyte.sofalog.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.OffsetDateTime

/*
 * The linked app's pull (SPEC D-040): `GET /video/sync/snapshot` answers the user's whole video
 * state in the backup file's shape — the same title groups, the same camelCase names, absent
 * meaning "not there" — plus an opaque revision. The device replaces its user state with it, title
 * by title, and re-applies the commands it still holds on top. These are the pure rules of that:
 * reading the answer, folding commands onto a title, telling whether a title already matches, and
 * turning a title into the exact restore group the device's writer takes.
 */

@Serializable
data class SyncSnapshot(
    /** Opaque: sent back as `?revision=` once the whole snapshot has been applied, never read. */
    val revision: String,
    /**
     * The custom lists (D-048). A server that knows them always names the key; null is a server
     * that predates them, and then the device's custom lists are left exactly as they are.
     */
    val lists: List<BackupList>? = null,
    val movies: List<BackupMovie> = emptyList(),
    val shows: List<BackupShow> = emptyList(),
)

private val syncSnapshotJson = Json { ignoreUnknownKeys = true }

/** A field a newer server adds is ignored: the protocol version, not the parser, decides what is read. */
fun parseSyncSnapshot(body: String): SyncSnapshot = syncSnapshotJson.decodeFromString(SyncSnapshot.serializer(), body)

/** The library as the snapshot addresses it: every title with some user state, by TMDB id. */
fun SofalogBackup.isEmptyLibrary(): Boolean = movies.isEmpty() && shows.isEmpty() && lists.isNullOrEmpty()

// ------------------------------------------------------------------ folding queued commands

/**
 * A movie's state with [commands] applied in order, as the server would apply them — the device's
 * view of the title until the server has them. [base] null is a title the snapshot does not name.
 * A command of a type this build does not know changes nothing here: it waits in the outbox.
 */
fun foldMovie(tmdbId: Long, base: BackupMovie?, commands: List<SyncCommand>): BackupMovie {
    var m = base ?: BackupMovie(tmdbId = tmdbId)
    for (c in commands) {
        if (c.listWide) {
            m = m.copy(lists = foldMemberships(m.lists, c, "movie", tmdbId))
            continue
        }
        if (c.target != "movie" || c.tmdbId != tmdbId) continue
        m = when (c.type) {
            CMD_WATCH -> c.at?.let { m.copy(watches = m.watches + it) } ?: m
            CMD_WATCH_DELETE -> c.at?.let { m.copy(watches = m.watches.withoutOne(it)) } ?: m
            CMD_RATE -> if (c.rating != null && c.at != null) m.copy(rating = BackupRating(c.rating, c.at)) else m
            CMD_UNRATE -> m.copy(rating = null)
            CMD_WATCHLIST_ADD -> m.copy(watchlistAt = m.watchlistAt ?: c.at)
            CMD_WATCHLIST_REMOVE -> m.copy(watchlistAt = null)
            CMD_FAVORITE_ADD -> m.copy(favoriteAt = m.favoriteAt ?: c.at)
            CMD_FAVORITE_REMOVE -> m.copy(favoriteAt = null)
            CMD_COPY_ADD -> if (c.kind == null || m.copies.any { it.kind == c.kind }) m else m.copy(copies = m.copies + BackupCopy(c.kind, c.at))
            CMD_COPY_REMOVE -> m.copy(copies = m.copies.filter { it.kind != c.kind })
            CMD_LIST_ADD, CMD_LIST_REMOVE -> m.copy(lists = foldMemberships(m.lists, c, "movie", tmdbId))
            else -> m
        }
    }
    return m
}

/** A show's state with [commands] applied in order; see [foldMovie]. */
fun foldShow(tmdbId: Long, base: BackupShow?, commands: List<SyncCommand>): BackupShow {
    var s = base ?: BackupShow(tmdbId = tmdbId)
    for (c in commands) {
        if (c.listWide) {
            s = s.copy(lists = foldMemberships(s.lists, c, "show", tmdbId))
            continue
        }
        if (c.target == "movie" || c.tmdbId != tmdbId) continue
        s = when (c.target) {
            "show" -> when (c.type) {
                CMD_RATE -> if (c.rating != null && c.at != null) s.copy(rating = BackupRating(c.rating, c.at)) else s
                CMD_UNRATE -> s.copy(rating = null)
                CMD_WATCHLIST_ADD -> s.copy(watchlistAt = s.watchlistAt ?: c.at)
                CMD_WATCHLIST_REMOVE -> s.copy(watchlistAt = null)
                CMD_FAVORITE_ADD -> s.copy(favoriteAt = s.favoriteAt ?: c.at)
                CMD_FAVORITE_REMOVE -> s.copy(favoriteAt = null)
                CMD_DROP -> s.copy(droppedAt = s.droppedAt ?: c.at)
                CMD_UNDROP -> s.copy(droppedAt = null)
                CMD_LIST_ADD, CMD_LIST_REMOVE -> s.copy(lists = foldMemberships(s.lists, c, "show", tmdbId))
                else -> s
            }
            "season" -> {
                val season = c.season
                when {
                    season == null || c.kind == null -> s
                    c.type == CMD_COPY_ADD && s.seasonCopies.none { it.season == season && it.kind == c.kind } ->
                        s.copy(seasonCopies = s.seasonCopies + BackupSeasonCopy(season, c.kind, c.at))
                    c.type == CMD_COPY_REMOVE -> s.copy(seasonCopies = s.seasonCopies.filterNot { it.season == season && it.kind == c.kind })
                    else -> s
                }
            }
            "episode" -> foldEpisode(s, c)
            else -> s
        }
    }
    return s
}

/**
 * One title's places on the custom lists with one list command applied (D-048), as the server
 * applies it: an add of a title already on the list changes nothing, a removal and the list's
 * deletion take the place away, and a reorder renumbers it — its index among the items named when
 * it is one of them, else the number of items named plus its old position. [target] and [tmdbId]
 * are the title being folded; the caller has matched a `listAdd` / `listRemove` to it.
 */
private fun foldMemberships(lists: List<BackupMembership>, c: SyncCommand, target: String, tmdbId: Long): List<BackupMembership> {
    val list = c.listId ?: return lists
    return when (c.type) {
        CMD_LIST_ADD -> if (lists.any { it.id == list }) lists else lists + BackupMembership(list, c.at, c.position ?: 1)
        CMD_LIST_REMOVE, CMD_LIST_DELETE -> lists.filter { it.id != list }
        CMD_LIST_REORDER -> {
            val items = c.items.orEmpty()
            val index = items.indexOfFirst { it.target == target && it.tmdbId == tmdbId }
            lists.map { m ->
                when {
                    m.id != list -> m
                    index >= 0 -> m.copy(position = index + 1)
                    else -> m.copy(position = items.size + (m.position ?: 0))
                }
            }
        }
        else -> lists
    }
}

/**
 * The custom lists with [commands] applied in order (D-048), as the server would apply them: a
 * create of an id that exists changes nothing, an update of one that does not is refused there
 * and changes nothing here, a delete removes. [base] null — a server that predates custom lists —
 * stays null: nothing is known, so nothing is folded.
 */
fun foldLists(base: List<BackupList>?, commands: List<SyncCommand>): List<BackupList>? {
    var lists = base ?: return null
    for (c in commands) {
        val id = c.listId ?: continue
        lists = when (c.type) {
            CMD_LIST_CREATE ->
                if (lists.any { it.id == id }) lists
                else lists + BackupList(id, c.name, c.description?.ifEmpty { null }, c.orderBy, c.order, c.at)
            CMD_LIST_UPDATE -> lists.map {
                if (it.id == id) it.copy(name = c.name, description = c.description?.ifEmpty { null }, orderBy = c.orderBy, order = c.order) else it
            }
            CMD_LIST_DELETE -> lists.filter { it.id != id }
            else -> lists
        }
    }
    return lists
}

private fun foldEpisode(s: BackupShow, c: SyncCommand): BackupShow {
    val season = c.season ?: return s
    val number = c.episode ?: return s
    // The episode's own TMDB id first, its position as the fallback — the resolver's order.
    val index = s.episodes.indexOfFirst { c.episodeTmdbId != null && it.tmdbId == c.episodeTmdbId }
        .takeIf { it >= 0 } ?: s.episodes.indexOfFirst { it.season == season && it.episode == number }
    val current = if (index >= 0) s.episodes[index] else BackupEpisode(c.episodeTmdbId, season, number)
    val next = when (c.type) {
        CMD_WATCH -> c.at?.let { current.copy(watches = current.watches + it) } ?: current
        CMD_WATCH_DELETE -> c.at?.let { current.copy(watches = current.watches.withoutOne(it)) } ?: current
        CMD_RATE -> if (c.rating != null && c.at != null) current.copy(rating = BackupRating(c.rating, c.at)) else current
        CMD_UNRATE -> current.copy(rating = null)
        else -> current
    }
    val keep = next.watches.isNotEmpty() || next.rating != null
    val episodes = when {
        index >= 0 && keep -> s.episodes.toMutableList().also { it[index] = next }
        index >= 0 -> s.episodes.filterIndexed { i, _ -> i != index }
        keep -> s.episodes + next
        else -> s.episodes
    }
    return s.copy(episodes = episodes)
}

/** One watch at [at] removed — two at one instant are indistinguishable, so which does not matter. */
private fun List<String>.withoutOne(at: String): List<String> {
    val key = instantKey(at)
    val i = indexOfFirst { instantKey(it) == key }
    return if (i < 0) this else filterIndexed { j, _ -> j != i }
}

// ------------------------------------------------------------------ does a title already match

/** An instant compared as an instant: the server and the device may spell one moment differently. */
private fun instantKey(raw: String?): String? =
    raw?.let { runCatching { storedInstant(OffsetDateTime.parse(it).toInstant()) }.getOrDefault(it) }

private fun BackupRating?.key() = this?.let { it.value to instantKey(it.at) }

/**
 * A title's user state with everything that does not count taken out: the display title, the
 * order of watches and copies, an instant's spelling, and an episode's own TMDB id (the position
 * names it on both sides, and an id one side learned later would make every pull rewrite it).
 */
private fun BackupMovie.canonical() = listOf(
    watches.map(::instantKey).sortedBy { it },
    rating.key(),
    instantKey(watchlistAt),
    instantKey(favoriteAt),
    copies.map { it.kind to instantKey(it.addedAt) }.sortedBy { it.first },
    lists.memberships(),
)

/** A title's places on the custom lists: the list, the instant it was added, the position. */
private fun List<BackupMembership>.memberships() =
    map { Triple(it.id.orEmpty(), instantKey(it.addedAt), it.position) }.sortedBy { it.first }

private fun BackupShow.canonical() = listOf(
    rating.key(),
    instantKey(watchlistAt),
    instantKey(favoriteAt),
    instantKey(droppedAt),
    episodes.filter { it.watches.isNotEmpty() || it.rating != null }
        .map { listOf(it.season, it.episode, it.watches.map(::instantKey).sortedBy { w -> w }, it.rating.key()) }
        .sortedWith(compareBy({ it[0] as Int? }, { it[1] as Int? })),
    seasonCopies.map { Triple(it.season, it.kind, instantKey(it.addedAt)) }.sortedWith(compareBy({ it.first }, { it.second })),
    lists.memberships(),
)

/** Whether the device already holds [target] for this movie, so applying it would write nothing. */
fun sameMovieState(held: BackupMovie?, target: BackupMovie): Boolean =
    (held ?: BackupMovie(tmdbId = target.tmdbId)).canonical() == target.canonical()

fun sameShowState(held: BackupShow?, target: BackupShow): Boolean =
    (held ?: BackupShow(tmdbId = target.tmdbId)).canonical() == target.canonical()

/** Whether the device already holds exactly [target]'s custom lists: the order of the two does not count. */
fun sameLists(held: List<BackupList>?, target: List<BackupList>): Boolean {
    fun List<BackupList>.canonical() =
        map { listOf(it.id, it.name, it.description.orEmpty(), it.orderBy, it.order, instantKey(it.createdAt)) }.sortedBy { it[0].orEmpty() }
    return held.orEmpty().canonical() == target.canonical()
}

/**
 * A snapshot's custom lists as the lists the device's writer takes. One the device cannot take —
 * no usable id or name, an order this build does not know, an unreadable date — is skipped and
 * reported, and reads as absent; its date is never refused for being ahead of this device's clock.
 */
fun snapshotLists(lists: List<BackupList>): Pair<List<PlannedList>, List<RestoreSkip>> {
    val skips = mutableListOf<RestoreSkip>()
    val planned = LinkedHashMap<String, PlannedList>()
    for (l in lists) {
        fun skip(reason: String) {
            skips += RestoreSkip(RESTORE_LIST, RESTORE_LIST, null, null, null, null, reason, l.name)
        }
        val name = cleanListName(l.name)
        val description = cleanListDescription(l.description)
        if (!validListId(l.id) || name == null || description == null || l.orderBy !in LIST_ORDER_BYS || l.order !in LIST_DIRECTIONS) {
            skip(SKIP_INVALID_LIST)
            continue
        }
        val createdAt = snapshotInstant(l.createdAt)
        if (createdAt == null) { skip(SKIP_INVALID_TIMESTAMP); continue }
        planned[l.id!!] = PlannedList(l.id, name, description, l.orderBy!!, l.order!!, createdAt)
    }
    return planned.values.toList() to skips
}

/** A snapshot title's places on the custom lists, for its exact group; an unusable one is skipped and reported. */
private fun snapshotMemberships(lists: List<BackupMembership>, skip: (reason: String) -> Unit): List<PlannedMembership> =
    lists.mapNotNull { e ->
        val position = e.position
        when {
            !validListId(e.id) -> { skip(SKIP_UNKNOWN_LIST); null }
            position == null || position < 1 -> { skip(SKIP_INVALID_POSITION); null }
            else -> snapshotInstant(e.addedAt)?.let { PlannedMembership(e.id!!, it, position) } ?: run { skip(SKIP_INVALID_TIMESTAMP); null }
        }
    }.distinctBy { it.listId }

// ------------------------------------------------------------------ into the writer's groups

/**
 * The instant as the log stores it. Unlike a file's, a snapshot's instant is never refused for
 * being ahead of this device's clock: the server took it (up to ten minutes past its own clock),
 * and dropping it here would lose a row both sides should hold.
 */
private fun snapshotInstant(raw: String?): String? =
    raw?.let { runCatching { storedInstant(OffsetDateTime.parse(it).toInstant()) }.getOrNull() }

/**
 * A movie's target state as the exact group the restore writer takes: what it names replaces what
 * the device holds, and what it lacks is removed. An entry the device cannot take — an unreadable
 * instant, a copy kind this build does not know — is skipped and reported, and reads as absent.
 * [withLists] false is a server that predates custom lists (D-048): the title's places on the
 * device's own are then left as they are.
 */
fun snapshotMovieGroup(m: BackupMovie, copyKinds: Set<String>, withLists: Boolean = true): Pair<MovieGroup, List<RestoreSkip>> {
    val id = requireNotNull(m.tmdbId)
    val skips = mutableListOf<RestoreSkip>()
    fun at(kind: String, raw: String?): String? =
        snapshotInstant(raw).also { if (it == null) skips += RestoreSkip(kind, "movie", id, null, null, null, SKIP_INVALID_TIMESTAMP, m.title) }
    val group = MovieGroup(
        tmdbId = id,
        watches = m.watches.mapNotNull { at(RESTORE_HISTORY, it) },
        rating = m.rating?.let { r ->
            val value = r.value
            if (value == null || value !in 1..10) {
                skips += RestoreSkip(RESTORE_RATING, "movie", id, null, null, null, SKIP_RATING_OUT_OF_RANGE, m.title)
                null
            } else {
                at(RESTORE_RATING, r.at)?.let { PlannedRating(value, it) }
            }
        },
        watchlistAt = m.watchlistAt?.let { at(RESTORE_WATCHLIST, it) },
        favoriteAt = m.favoriteAt?.let { at(RESTORE_FAVORITE, it) },
        copies = m.copies.mapNotNull { c ->
            if (c.kind == null || c.kind !in copyKinds) {
                skips += RestoreSkip(RESTORE_COPY, "movie", id, null, null, null, SKIP_UNKNOWN_COPY_KIND, m.title)
                null
            } else {
                at(RESTORE_COPY, c.addedAt)?.let { PlannedCopy(c.kind, it) }
            }
        }.distinctBy { it.kind },
        exact = true,
        lists = if (withLists) {
            snapshotMemberships(m.lists) { skips += RestoreSkip(RESTORE_LIST, "movie", id, null, null, null, it, m.title) }
        } else {
            null
        },
    )
    return group to skips
}

fun snapshotShowGroup(s: BackupShow, copyKinds: Set<String>, withLists: Boolean = true): Pair<ShowGroup, List<RestoreSkip>> {
    val id = requireNotNull(s.tmdbId)
    val skips = mutableListOf<RestoreSkip>()
    fun skip(kind: String, type: String, reason: String, season: Int? = null, episode: Int? = null) {
        val showLevel = type == "show"
        skips += RestoreSkip(kind, type, id.takeIf { showLevel }, id.takeIf { !showLevel }, season, episode, reason, s.title)
    }
    fun at(kind: String, type: String, raw: String?, season: Int? = null, episode: Int? = null): String? =
        snapshotInstant(raw).also { if (it == null) skip(kind, type, SKIP_INVALID_TIMESTAMP, season, episode) }

    val watches = mutableListOf<PlannedEpisodeWatch>()
    val ratings = mutableMapOf<Pair<Int, Int>, PlannedEpisodeRating>()
    for (e in s.episodes) {
        val season = e.season
        val number = e.episode
        if (season == null || number == null || season < 0 || number < 0) {
            skip(if (e.watches.isEmpty()) RESTORE_RATING else RESTORE_HISTORY, "episode", SKIP_MISSING_POSITION, season, number)
            continue
        }
        e.watches.forEach { raw -> at(RESTORE_HISTORY, "episode", raw, season, number)?.let { watches += PlannedEpisodeWatch(season, number, e.tmdbId, it) } }
        e.rating?.let { r ->
            val value = r.value
            if (value == null || value !in 1..10) {
                skip(RESTORE_RATING, "episode", SKIP_RATING_OUT_OF_RANGE, season, number)
            } else {
                at(RESTORE_RATING, "episode", r.at, season, number)?.let {
                    ratings[season to number] = PlannedEpisodeRating(season, number, e.tmdbId, PlannedRating(value, it))
                }
            }
        }
    }
    val group = ShowGroup(
        tmdbId = id,
        watches = watches,
        showRating = s.rating?.let { r ->
            val value = r.value
            if (value == null || value !in 1..10) {
                skip(RESTORE_RATING, "show", SKIP_RATING_OUT_OF_RANGE)
                null
            } else {
                at(RESTORE_RATING, "show", r.at)?.let { PlannedRating(value, it) }
            }
        },
        episodeRatings = ratings.values.sortedWith(compareBy({ it.season }, { it.episode })),
        watchlistAt = s.watchlistAt?.let { at(RESTORE_WATCHLIST, "show", it) },
        favoriteAt = s.favoriteAt?.let { at(RESTORE_FAVORITE, "show", it) },
        seasonCopies = s.seasonCopies.mapNotNull { c ->
            when {
                c.season == null || c.season < 0 -> { skip(RESTORE_COPY, "season", SKIP_MISSING_POSITION, c.season); null }
                c.kind == null || c.kind !in copyKinds -> { skip(RESTORE_COPY, "season", SKIP_UNKNOWN_COPY_KIND, c.season); null }
                else -> at(RESTORE_COPY, "season", c.addedAt, c.season)?.let { PlannedSeasonCopy(c.season, c.kind, it) }
            }
        }.distinctBy { it.season to it.kind },
        droppedAt = s.droppedAt?.let { at(RESTORE_DROPPED, "show", it) },
        exact = true,
        lists = if (withLists) snapshotMemberships(s.lists) { skip(RESTORE_LIST, "show", it) } else null,
    )
    return group to skips
}
