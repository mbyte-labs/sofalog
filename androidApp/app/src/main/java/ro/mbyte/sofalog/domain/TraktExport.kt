package ro.mbyte.sofalog.domain

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.util.zip.ZipInputStream

/*
 * A Trakt export (SPEC D-045): the zip Trakt's own data export gives a user, read on the device —
 * the server's `service_trakt_file.go`, rule for rule, and held to it by
 * `fixtures/video-rules/trakt-restore.json`. Change a rule here, change the fixture and the Go side.
 *
 * The app reads the FILE; nothing here calls Trakt. The format is Trakt's, not sofalog's, so
 * unlike the two other imports the decode is LENIENT: Trakt adds fields as it pleases, and a field
 * sofalog does not read is no reason to refuse a whole account. Every field read is optional, and
 * an entry missing one it needs is a skipped entry, never a failed file.
 */

/** A hidden season: sofalog drops a show, never one season of it. */
const val SKIP_DROPPED_TARGET = "dropped_target_unsupported"

/** A hidden show the export has no watch for: only a started show can be dropped (D-010). */
const val SKIP_DROPPED_NOT_STARTED = "dropped_not_started"

/** How many entries an archive may list; a real export is about a hundred files. */
const val TRAKT_MAX_ENTRIES = 5000

/** What the files the import reads may inflate to, together. */
const val TRAKT_MAX_UNZIPPED_BYTES = 256L * 1024 * 1024

/**
 * How many entries the files the import reads may hold, together. The unzipped budget alone does
 * not bound what decoding allocates: a list of empty objects is three bytes an entry in the file
 * and many times that once decoded. A fifteen-year account is some ten thousand entries.
 */
const val TRAKT_MAX_RECORDS = 500_000

/** What the files it does not read may inflate to while they are passed over. */
private const val TRAKT_MAX_PASSED_BYTES = 1024L * 1024 * 1024

private const val TRAKT_HISTORY = "watched-history"
private const val TRAKT_WATCHLIST = "lists-watchlist"
private const val TRAKT_FAVORITES = "lists-favorites"

/** The shows and seasons hidden from Trakt's progress view — its "drop". */
private const val TRAKT_HIDDEN = "hidden-progress-watched"
private const val TRAKT_PROFILE = "user-profile.json"

/** The four rating families in the order they are read, which is the order their skips come in. */
private val TRAKT_RATING_FILES = listOf("ratings-movies", "ratings-shows", "ratings-seasons", "ratings-episodes")

/**
 * One file of a family: the family's name, an optional page number, `.json`. Anchored, so
 * `hidden-progress-watched-reset.json` is not a page of `hidden-progress-watched`.
 */
private val TRAKT_DATA_FILE = Regex(
    "^(watched-history|ratings-movies|ratings-shows|ratings-seasons|ratings-episodes|lists-watchlist|" +
        "lists-favorites|hidden-progress-watched)(?:-([0-9]{1,6}))?\\.json$",
)

/** Whether [name] — a bare file name, no folder — is one the import reads. */
fun traktRecognised(name: String): Boolean = name == TRAKT_PROFILE || TRAKT_DATA_FILE.matches(name)

@Serializable
data class TraktIds(val tmdb: Long? = null)

/** A movie or a show: its TMDB id, and the title a skipped entry is named by. */
@Serializable
data class TraktTitle(val title: String? = null, val ids: TraktIds? = null)

@Serializable
data class TraktEpisode(val season: Int? = null, val number: Int? = null, val ids: TraktIds? = null)

@Serializable
data class TraktSeason(val number: Int? = null)

@Serializable
data class TraktHistoryEntry(
    val type: String? = null,
    @SerialName("watched_at") val watchedAt: String? = null,
    val action: String? = null,
    val movie: TraktTitle? = null,
    val show: TraktTitle? = null,
    val episode: TraktEpisode? = null,
)

@Serializable
data class TraktRatingEntry(
    val type: String? = null,
    @SerialName("rated_at") val ratedAt: String? = null,
    val rating: Int? = null,
    val movie: TraktTitle? = null,
    val show: TraktTitle? = null,
    val season: TraktSeason? = null,
    val episode: TraktEpisode? = null,
)

/** One row of the watchlist or of the favorites. */
@Serializable
data class TraktListEntry(
    val type: String? = null,
    @SerialName("listed_at") val listedAt: String? = null,
    val movie: TraktTitle? = null,
    val show: TraktTitle? = null,
    val season: TraktSeason? = null,
    val episode: TraktEpisode? = null,
)

@Serializable
data class TraktHiddenEntry(
    val type: String? = null,
    @SerialName("hidden_at") val hiddenAt: String? = null,
    val show: TraktTitle? = null,
    val season: TraktSeason? = null,
)

/** The export's documents sofalog reads, each family's pages joined in page order. */
data class TraktExport(
    /** The Trakt account the export says it is of; shown before the restore and read by nothing else. */
    val username: String? = null,
    val history: List<TraktHistoryEntry> = emptyList(),
    val ratings: List<TraktRatingEntry> = emptyList(),
    val watchlist: List<TraktListEntry> = emptyList(),
    val favorites: List<TraktListEntry> = emptyList(),
    val hidden: List<TraktHiddenEntry> = emptyList(),
)

sealed interface TraktParse {
    data class Ok(val export: TraktExport) : TraktParse

    /** [code] is `not_zip` | `too_large` | `not_trakt` | `unreadable`; [message] is what the page says. */
    data class Rejected(val code: String, val message: String) : TraktParse
}

private class TraktRefusal(val code: String, message: String) : Exception(message)

private val traktJson = Json { ignoreUnknownKeys = true }

@Serializable
private class TraktProfile(val username: String? = null)

/**
 * One entry of a page, counted before it is decoded — a `null` one included — so a page stops
 * being read where the export passes its limit instead of after it was decoded whole.
 */
private class CountedEntry<T>(private val entry: KSerializer<T>, private val count: () -> Unit) : KSerializer<T> {
    override val descriptor: SerialDescriptor get() = entry.descriptor

    override fun deserialize(decoder: Decoder): T {
        count()
        return entry.deserialize(decoder)
    }

    override fun serialize(encoder: Encoder, value: T) = entry.serialize(encoder, value)
}

/** One family's files in page order: the unnumbered file first (page 0), then by number — numerically. */
private fun traktPages(files: Map<String, ByteArray>, family: String): List<String> =
    files.keys.mapNotNull { name ->
        val m = TRAKT_DATA_FILE.matchEntire(name)?.takeIf { it.groupValues[1] == family } ?: return@mapNotNull null
        name to (m.groupValues[2].toIntOrNull() ?: 0)
    }
        // `x.json` and `x-0.json` are both page 0; the name settles it.
        .sortedWith(compareBy({ it.second }, { it.first }))
        .map { it.first }

/**
 * Turns the export's files — bare file name to content — into its documents. Files it does not
 * recognise are ignored; an export with none of the data families is not a Trakt export. A file
 * of the export that is not the JSON list it should be refuses the WHOLE export: with the library
 * made to match the file, a history page that went unread would read as "never watched". So does
 * an export holding more than [maxRecords] entries across its files, which no account's is.
 */
@OptIn(ExperimentalSerializationApi::class)
fun readTraktExport(files: Map<String, ByteArray>, maxRecords: Int = TRAKT_MAX_RECORDS): TraktParse {
    var found = false
    var left = maxRecords
    val count: () -> Unit = {
        if (left == 0) throw TraktRefusal("too_large", "This export holds too many entries to be a Trakt export.")
        left--
    }

    // A list that is `null` is an empty one, and a `null` inside it an entry with nothing in it —
    // which is then a skipped entry, as the server's decode makes it.
    fun <T : Any> family(name: String, serializer: KSerializer<T>, blank: () -> T): List<T> = buildList {
        for (page in traktPages(files, name)) {
            found = true
            val entries = try {
                traktJson.decodeFromStream(
                    ListSerializer(CountedEntry(serializer.nullable, count)).nullable,
                    ByteArrayInputStream(files.getValue(page)),
                )
            } catch (e: SerializationException) {
                throw TraktRefusal("unreadable", "$page in this export could not be read. Export from Trakt again.")
            } catch (e: IOException) {
                throw TraktRefusal("unreadable", "$page in this export could not be read. Export from Trakt again.")
            }
            entries.orEmpty().forEach { add(it ?: blank()) }
        }
    }

    return try {
        val history = family(TRAKT_HISTORY, TraktHistoryEntry.serializer()) { TraktHistoryEntry() }
        val ratings = TRAKT_RATING_FILES.flatMap { family(it, TraktRatingEntry.serializer()) { TraktRatingEntry() } }
        val watchlist = family(TRAKT_WATCHLIST, TraktListEntry.serializer()) { TraktListEntry() }
        val favorites = family(TRAKT_FAVORITES, TraktListEntry.serializer()) { TraktListEntry() }
        val hidden = family(TRAKT_HIDDEN, TraktHiddenEntry.serializer()) { TraktHiddenEntry() }
        if (!found) throw TraktRefusal("not_trakt", "That isn't a Trakt export. Choose the zip file Trakt gave you, as it is.")
        // The profile only names the account, so one that cannot be read costs the name and nothing else.
        val username = files[TRAKT_PROFILE]?.let { raw ->
            runCatching { traktJson.decodeFromStream(TraktProfile.serializer(), ByteArrayInputStream(raw)).username }.getOrNull()
        }
        TraktParse.Ok(TraktExport(username, history, ratings, watchlist, favorites, hidden))
    } catch (e: TraktRefusal) {
        TraktParse.Rejected(e.code, e.message.orEmpty())
    }
}

/**
 * Unzips the files the import reads out of [archive] and reads them. A file is matched by its bare
 * name, so an export that was unzipped and zipped again inside a folder still reads, and the first
 * file of a name wins. What is not recognised is passed over, never kept.
 */
fun openTraktArchive(archive: ByteArray, budget: Long = TRAKT_MAX_UNZIPPED_BYTES): TraktParse {
    val notZip = TraktParse.Rejected("not_zip", "That isn't a zip file. Choose the zip Trakt gave you, without unzipping it.")
    // A zip starts with a file's header, or — holding no file at all — with its directory's end.
    val signed = archive.size >= 4 && archive[0] == 'P'.code.toByte() && archive[1] == 'K'.code.toByte() &&
        ((archive[2].toInt() == 3 && archive[3].toInt() == 4) || (archive[2].toInt() == 5 && archive[3].toInt() == 6))
    if (!signed) return notZip

    val files = HashMap<String, ByteArray>()
    var left = budget
    var passed = TRAKT_MAX_PASSED_BYTES
    var entries = 0
    val chunk = ByteArray(64 * 1024)
    val tooLarge = TraktParse.Rejected("too_large", "This export is too large once unzipped.")
    try {
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (++entries > TRAKT_MAX_ENTRIES) {
                    return TraktParse.Rejected("too_large", "This archive holds too many files to be a Trakt export.")
                }
                val name = entry.name.substringAfterLast('/')
                val wanted = !entry.isDirectory && traktRecognised(name) && name !in files
                val out = if (wanted) ByteArrayOutputStream() else null
                while (true) {
                    val n = zip.read(chunk)
                    if (n < 0) break
                    if (out == null) {
                        passed -= n
                        if (passed < 0) return tooLarge
                    } else {
                        left -= n
                        if (left < 0) return tooLarge
                        out.write(chunk, 0, n)
                    }
                }
                if (out != null) files[name] = out.toByteArray()
            }
        }
    } catch (e: IOException) {
        // Also what a damaged archive throws part-way (ZipException is an IOException).
        return TraktParse.Rejected("unreadable", "This archive could not be read. Export from Trakt again.")
    } catch (e: IllegalArgumentException) {
        // A file name the archive wrote in an encoding that is not the one it declares.
        return TraktParse.Rejected("unreadable", "This archive could not be read. Export from Trakt again.")
    }
    return readTraktExport(files)
}

// ---- the rules

private class TraktMovieDraft(
    var title: String? = null,
    val watches: MutableList<String> = mutableListOf(),
    var rating: PlannedRating? = null,
    var watchlistAt: String? = null,
    var favoriteAt: String? = null,
)

private class TraktShowDraft(
    var title: String? = null,
    val watches: MutableList<PlannedEpisodeWatch> = mutableListOf(),
    var showRating: PlannedRating? = null,
    val episodeRatings: MutableMap<Pair<Int, Int>, PlannedEpisodeRating> = mutableMapOf(),
    var watchlistAt: String? = null,
    var favoriteAt: String? = null,
    var droppedAt: String? = null,
)

/**
 * What a skip reports about an entry: the title's own id for a movie or show entry, the show's id
 * and the position for a season or an episode.
 */
private class TraktRef(val tmdbId: Long?, val showTmdbId: Long?, val season: Int?, val episode: Int?, val title: String?)

private fun traktRef(type: String?, movie: TraktTitle?, show: TraktTitle?, season: TraktSeason?, episode: TraktEpisode?): TraktRef =
    when (type) {
        "movie" -> TraktRef(movie?.ids?.tmdb, null, null, null, movie?.title)
        "show" -> TraktRef(show?.ids?.tmdb, null, null, null, show?.title)
        else -> TraktRef(null, show?.ids?.tmdb, if (episode != null) episode.season else season?.number, episode?.number, show?.title)
    }

/** A movie's or show's TMDB id out of an entry, positive or absent. */
private fun traktId(t: TraktTitle?): Long? = t?.ids?.tmdb?.takeIf { it >= 1 }

/**
 * Turns the export into a plan and the list of entries that can never be taken — the server's
 * `ValidateTraktExport`, rule for rule. Per entry the FIRST failing check names the reason; skips
 * come out in file order: history, ratings (movies, shows, seasons, episodes), watchlist,
 * favorites, hidden.
 *
 * Every title the export names becomes one exact group — it states the title's whole state, as the
 * app's own backup does — except for the owned copies, which the export does not carry and
 * [MovieGroup.keepCopies] leaves alone. Every other title is not in the plan and is not touched.
 */
fun validateTraktExport(export: TraktExport, now: Instant): Pair<RestorePlan, List<RestoreSkip>> {
    val movies = sortedMapOf<Long, TraktMovieDraft>()
    val shows = sortedMapOf<Long, TraktShowDraft>()
    val skips = mutableListOf<RestoreSkip>()
    fun movie(id: Long, title: String?) = movies.getOrPut(id) { TraktMovieDraft() }.also { if (it.title == null) it.title = title }
    fun show(id: Long, title: String?) = shows.getOrPut(id) { TraktShowDraft() }.also { if (it.title == null) it.title = title }
    fun skip(kind: String, type: String?, ref: TraktRef, reason: String) {
        skips += RestoreSkip(kind, type, ref.tmdbId, ref.showTmdbId, ref.season, ref.episode, reason, ref.title)
    }
    // An instant, or the skip reason it earns.
    fun instant(raw: String?): Pair<String?, String?> = when (val r = normaliseInstant(raw, now)) {
        is InstantResult.Ok -> r.at to null
        InstantResult.Future -> null to SKIP_FUTURE_TIMESTAMP
        InstantResult.Unparsable -> null to SKIP_INVALID_TIMESTAMP
    }
    // Season 0 is Specials and a pilot may be episode 0, so only negatives are refused.
    fun episodeReason(show: TraktTitle?, e: TraktEpisode?): String? = when {
        traktId(show) == null -> SKIP_MISSING_TMDB_ID
        e?.season == null || e.number == null || e.season < 0 || e.number < 0 -> SKIP_MISSING_POSITION
        else -> null
    }

    for (e in export.history) {
        val ref = traktRef(e.type, e.movie, e.show, null, e.episode)
        when (e.type) {
            "movie" -> {
                val id = traktId(e.movie)
                if (id == null) { skip(RESTORE_HISTORY, e.type, ref, SKIP_MISSING_TMDB_ID); continue }
                val (at, reason) = instant(e.watchedAt)
                if (at == null) { skip(RESTORE_HISTORY, e.type, ref, reason!!); continue }
                if (e.action !in WATCH_TYPES) { skip(RESTORE_HISTORY, e.type, ref, SKIP_INVALID_WATCH_TYPE); continue }
                movie(id, ref.title).watches += at
            }
            "episode" -> {
                val bad = episodeReason(e.show, e.episode)
                if (bad != null) { skip(RESTORE_HISTORY, e.type, ref, bad); continue }
                val (at, reason) = instant(e.watchedAt)
                if (at == null) { skip(RESTORE_HISTORY, e.type, ref, reason!!); continue }
                if (e.action !in WATCH_TYPES) { skip(RESTORE_HISTORY, e.type, ref, SKIP_INVALID_WATCH_TYPE); continue }
                val episode = e.episode!!
                show(traktId(e.show)!!, ref.title).watches +=
                    PlannedEpisodeWatch(episode.season!!, episode.number!!, episode.ids?.tmdb, at)
            }
            else -> skip(RESTORE_HISTORY, e.type, ref, SKIP_UNKNOWN_TYPE)
        }
    }

    // Ratings: a later entry for the same target wins, as the upsert would decide anyway.
    for (e in export.ratings) {
        val ref = traktRef(e.type, e.movie, e.show, e.season, e.episode)
        when (e.type) {
            "season" -> { skip(RESTORE_RATING, e.type, ref, SKIP_SEASON_RATING); continue }
            "movie", "show", "episode" -> Unit
            else -> { skip(RESTORE_RATING, e.type, ref, SKIP_UNKNOWN_TYPE); continue }
        }
        val value = e.rating
        if (value == null || value !in 1..10) { skip(RESTORE_RATING, e.type, ref, SKIP_RATING_OUT_OF_RANGE); continue }
        if (e.type == "episode") {
            val bad = episodeReason(e.show, e.episode)
            if (bad != null) { skip(RESTORE_RATING, e.type, ref, bad); continue }
            val (at, reason) = instant(e.ratedAt)
            if (at == null) { skip(RESTORE_RATING, e.type, ref, reason!!); continue }
            val episode = e.episode!!
            show(traktId(e.show)!!, ref.title).episodeRatings[episode.season!! to episode.number!!] =
                PlannedEpisodeRating(episode.season, episode.number, episode.ids?.tmdb, PlannedRating(value, at))
            continue
        }
        val id = traktId(if (e.type == "movie") e.movie else e.show)
        if (id == null) { skip(RESTORE_RATING, e.type, ref, SKIP_MISSING_TMDB_ID); continue }
        val (at, reason) = instant(e.ratedAt)
        if (at == null) { skip(RESTORE_RATING, e.type, ref, reason!!); continue }
        if (e.type == "movie") movie(id, ref.title).rating = PlannedRating(value, at) else show(id, ref.title).showRating = PlannedRating(value, at)
    }

    // The two lists are one shape and one rule: movies and shows only (D-011, D-030). Trakt lets a
    // season or an episode onto the watchlist, which sofalog does not, and says so by name; on the
    // favorites, where Trakt has neither, one is simply a type sofalog does not know.
    fun listed(kind: String, partReason: String, entries: List<TraktListEntry>, set: (movie: Boolean, id: Long, title: String?, at: String) -> Unit) {
        for (e in entries) {
            val ref = traktRef(e.type, e.movie, e.show, e.season, e.episode)
            when (e.type) {
                "season", "episode" -> { skip(kind, e.type, ref, partReason); continue }
                "movie", "show" -> Unit
                else -> { skip(kind, e.type, ref, SKIP_UNKNOWN_TYPE); continue }
            }
            val id = traktId(if (e.type == "movie") e.movie else e.show)
            if (id == null) { skip(kind, e.type, ref, SKIP_MISSING_TMDB_ID); continue }
            val (at, reason) = instant(e.listedAt)
            if (at == null) { skip(kind, e.type, ref, reason!!); continue }
            set(e.type == "movie", id, ref.title, at)
        }
    }
    listed(RESTORE_WATCHLIST, SKIP_WATCHLIST_TARGET, export.watchlist) { isMovie, id, title, at ->
        if (isMovie) movie(id, title).watchlistAt = at else show(id, title).watchlistAt = at
    }
    listed(RESTORE_FAVORITE, SKIP_UNKNOWN_TYPE, export.favorites) { isMovie, id, title, at ->
        if (isMovie) movie(id, title).favoriteAt = at else show(id, title).favoriteAt = at
    }

    // Hidden from progress is Trakt's drop. It is judged last, against the watches the export
    // itself has for the show: a show nobody started cannot be dropped (D-010), and a hidden show
    // the export says nothing else about must not become a group — an exact group with no entry
    // would only empty the title.
    for (e in export.hidden) {
        val ref = traktRef(e.type, null, e.show, e.season, null)
        when (e.type) {
            "show" -> Unit
            "season" -> { skip(RESTORE_DROPPED, e.type, ref, SKIP_DROPPED_TARGET); continue }
            else -> { skip(RESTORE_DROPPED, e.type, ref, SKIP_UNKNOWN_TYPE); continue }
        }
        val id = traktId(e.show)
        if (id == null) { skip(RESTORE_DROPPED, e.type, ref, SKIP_MISSING_TMDB_ID); continue }
        val (at, reason) = instant(e.hiddenAt)
        if (at == null) { skip(RESTORE_DROPPED, e.type, ref, reason!!); continue }
        val draft = shows[id]
        if (draft == null || draft.watches.isEmpty()) { skip(RESTORE_DROPPED, e.type, ref, SKIP_DROPPED_NOT_STARTED); continue }
        draft.droppedAt = at
    }

    val plan = RestorePlan(
        movies = movies.map { (id, d) ->
            MovieGroup(id, d.watches.toList(), d.rating, d.watchlistAt, d.favoriteAt, exact = true, keepCopies = true, title = d.title)
        },
        shows = shows.map { (id, d) ->
            ShowGroup(
                id, d.watches.toList(), d.showRating,
                d.episodeRatings.values.sortedWith(compareBy({ it.season }, { it.episode })),
                d.watchlistAt, d.favoriteAt,
                droppedAt = d.droppedAt, exact = true, keepCopies = true, title = d.title,
            )
        },
    )
    return plan to skips
}

/** What an export would bring, counted from its plan — the server's preview of the same file. */
data class TraktSummary(
    val movies: Int,
    val shows: Int,
    val watches: Int,
    val ratings: Int,
    val watchlist: Int,
    val favorites: Int,
    val dropped: Int,
)

fun RestorePlan.traktSummary() = TraktSummary(
    movies = movies.size,
    shows = shows.size,
    watches = movies.sumOf { it.watches.size } + shows.sumOf { it.watches.size },
    ratings = movies.count { it.rating != null } + shows.sumOf { it.episodeRatings.size + if (it.showRating != null) 1 else 0 },
    watchlist = movies.count { it.watchlistAt != null } + shows.count { it.watchlistAt != null },
    favorites = movies.count { it.favoriteAt != null } + shows.count { it.favoriteAt != null },
    dropped = shows.count { it.droppedAt != null },
)
