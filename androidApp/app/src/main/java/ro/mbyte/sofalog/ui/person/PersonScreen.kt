package ro.mbyte.sofalog.ui.person

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ro.mbyte.sofalog.data.MediaKind
import ro.mbyte.sofalog.data.SearchHit
import ro.mbyte.sofalog.data.VideoRepository
import ro.mbyte.sofalog.data.tmdb.TmdbClient
import ro.mbyte.sofalog.data.tmdb.TmdbException
import ro.mbyte.sofalog.domain.LibraryMarks
import ro.mbyte.sofalog.domain.PersonCredit
import ro.mbyte.sofalog.domain.PersonDetails
import ro.mbyte.sofalog.domain.UserZone
import ro.mbyte.sofalog.domain.formatPersonDay
import ro.mbyte.sofalog.domain.lifeLine
import ro.mbyte.sofalog.ui.common.CenteredLoading
import ro.mbyte.sofalog.ui.common.CenteredMessage
import ro.mbyte.sofalog.ui.common.SegmentedChoice
import ro.mbyte.sofalog.ui.common.TitleCard
import ro.mbyte.sofalog.ui.common.attempt
import ro.mbyte.sofalog.ui.common.repository
import ro.mbyte.sofalog.ui.common.userMessage
import ro.mbyte.sofalog.ui.details.parts.DetailFact
import ro.mbyte.sofalog.ui.details.parts.DetailHero
import ro.mbyte.sofalog.ui.details.parts.DetailsSection
import ro.mbyte.sofalog.ui.details.parts.Lightbox
import ro.mbyte.sofalog.ui.details.parts.Note
import ro.mbyte.sofalog.ui.details.parts.OverlaidTopBar
import ro.mbyte.sofalog.ui.details.parts.SectionLabel
import ro.mbyte.sofalog.ui.details.parts.rememberHeroCollapse
import java.time.LocalDate

/*
 * A person's page (D-027): portrait, biography and the titles they acted in, reached from any
 * cast or guest-star card. Live on every view and never stored — the rules are domain/Person.kt.
 * The credits are marked against the library from the device alone, as Search's cards are.
 */

data class PersonUiState(
    val person: PersonDetails? = null,
    /** Why the page could not be fetched; a person has no stored copy to show instead. */
    val error: String? = null,
)

class PersonViewModel(private val repo: VideoRepository, private val tmdbId: Long) : ViewModel() {
    private val _state = MutableStateFlow(PersonUiState())
    val state: StateFlow<PersonUiState> = _state.asStateFlow()

    /** Live: marking a credit's title elsewhere shows on its card when the user comes back. */
    val marks: StateFlow<LibraryMarks> =
        repo.observeAllLibraryMarks().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryMarks.EMPTY)

    private var loading: Job? = null

    init {
        load()
    }

    fun retry() = load()

    private fun load() {
        loading?.cancel()
        _state.value = PersonUiState()
        loading = viewModelScope.launch {
            attempt { repo.person(tmdbId) }
                .onSuccess { _state.value = PersonUiState(person = it) }
                .onFailure { e ->
                    val unknown = (e as? TmdbException)?.reason == TmdbException.Reason.NOT_FOUND
                    _state.value = PersonUiState(error = if (unknown) "TMDB doesn't list this person." else e.userMessage())
                }
        }
    }
}

private const val ALSO_KNOWN_AS_MAX = 4

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonScreen(tmdbId: Long, onMenu: () -> Unit, onOpenMovie: (Long) -> Unit, onOpenShow: (Long) -> Unit) {
    val repo = repository()
    val vm: PersonViewModel = viewModel(factory = viewModelFactory { initializer { PersonViewModel(repo, tmdbId) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val marks by vm.marks.collectAsStateWithLifecycle()
    val person = state.person
    val list = rememberLazyListState()
    var portraitOpen by remember { mutableStateOf(false) }
    // null = both kinds; true = movies; false = shows.
    var kind by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val open: (PersonCredit) -> Unit = { if (it.movie) onOpenMovie(it.tmdbId) else onOpenShow(it.tmdbId) }

    Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0)) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val wide = maxWidth >= 840.dp
            val page = if (wide) 32.dp else 16.dp
            val bandHeight = minOf(maxWidth * 9 / 16, maxHeight * 0.45f).coerceAtLeast(180.dp)
            // The Search and Discover grids' poster width, laid out by hand: the page is one list.
            val columns = ((maxWidth - page * 2 + CARD_GAP) / (CARD_MIN + CARD_GAP)).toInt().coerceAtLeast(2)
            when {
                person == null && state.error != null ->
                    CenteredMessage(state.error!!) { TextButton(onClick = vm::retry) { Text("Retry") } }
                person == null -> CenteredLoading()
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    state = list,
                    contentPadding = PaddingValues(
                        bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 32.dp,
                    ),
                ) {
                    val today = LocalDate.now(UserZone.current)
                    val seen = person.credits.filter { marks.of(it.movie, it.tmdbId).let { m -> m.watched || m.dropped } }
                    val movies = person.credits.count { it.movie }
                    val shows = person.credits.size - movies
                    val filmography = person.credits.filter { kind == null || it.movie == kind }
                    item(key = "hero") {
                        DetailHero(
                            title = person.name,
                            posterPath = person.profilePath,
                            backdropPath = null,
                            facts = listOfNotNull(
                                person.department,
                                lifeLine(person.birthday, person.deathday, today),
                                person.placeOfBirth,
                            ),
                            byline = null,
                            genres = null,
                            tagline = null,
                            overview = person.biography,
                            noOverview = "TMDB has no biography for this person.",
                            wide = wide,
                            page = page,
                            bandHeight = bandHeight,
                            portrait = true,
                            onPoster = { portraitOpen = true },
                        )
                    }
                    item(key = "details") {
                        DetailsSection(
                            tmdbUrl = "https://www.themoviedb.org/person/${person.tmdbId}",
                            imdbId = person.imdbId,
                            homepage = person.homepage,
                            trailerUrl = null,
                            facts = listOfNotNull(
                                formatPersonDay(person.birthday)?.let { DetailFact("Born", it, person.placeOfBirth) },
                                formatPersonDay(person.deathday)?.let { DetailFact("Died", it) },
                                person.alsoKnownAs.take(ALSO_KNOWN_AS_MAX).takeIf { it.isNotEmpty() }
                                    ?.let { DetailFact("Also known as", it.joinToString(", ")) },
                            ),
                            wide = wide,
                            page = page,
                            imdbKind = "name",
                        )
                    }
                    item(key = "seen-label") { GridLabel("Seen with ${person.name}", page) }
                    if (seen.isEmpty()) {
                        item(key = "seen-empty") { GridNote("You haven't watched anything with ${person.name} yet.", page) }
                    } else {
                        creditRows("seen", seen, columns, page, marks, open)
                    }
                    item(key = "films-label") { GridLabel("Filmography", page) }
                    // A filter over one kind alone would only repeat the list.
                    if (movies > 0 && shows > 0) {
                        item(key = "films-filter") {
                            Box(Modifier.padding(start = page, end = page, top = 12.dp)) {
                                SegmentedChoice(
                                    listOf(null to "All ${person.credits.size}", true to "Movies $movies", false to "Shows $shows"),
                                    kind,
                                ) { kind = it }
                            }
                        }
                    }
                    if (filmography.isEmpty()) {
                        item(key = "films-empty") { GridNote("TMDB lists no acting credits for this person.", page) }
                    } else {
                        creditRows("films", filmography, columns, page, marks, open)
                    }
                }
            }
            val collapsed by rememberHeroCollapse(list, loaded = person != null, bandHeight = bandHeight)
            OverlaidTopBar(person?.name ?: "Person", collapsed, wide, onMenu) {}
        }
    }

    val portrait = TmdbClient.profileFullUrl(person?.profilePath)
    if (portraitOpen && portrait != null) {
        Lightbox(listOf(portrait), 0) { portraitOpen = false }
    }
}

private val CARD_MIN = 150.dp
private val CARD_GAP = 12.dp

@Composable
private fun GridLabel(text: String, page: Dp) {
    SectionLabel(text, Modifier.padding(start = page, end = page, top = 28.dp))
}

@Composable
private fun GridNote(text: String, page: Dp) {
    Note(text, Modifier.padding(start = page, end = page, top = 12.dp))
}

/**
 * A grid of credits as rows of the page's one list — the hero's collapse reads that list, so the
 * page cannot be a grid of its own. Keyed by the pair: a TMDB id is unique only within its kind.
 */
private fun LazyListScope.creditRows(
    section: String,
    credits: List<PersonCredit>,
    columns: Int,
    page: Dp,
    marks: LibraryMarks,
    onOpen: (PersonCredit) -> Unit,
) {
    items(credits.chunked(columns), key = { row -> "$section-${row.first().movie}-${row.first().tmdbId}" }) { row ->
        Row(
            Modifier.fillMaxWidth().padding(start = page, end = page, top = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(CARD_GAP),
        ) {
            row.forEach { credit ->
                Box(Modifier.weight(1f)) {
                    TitleCard(
                        hit = SearchHit(
                            kind = if (credit.movie) MediaKind.MOVIE else MediaKind.SHOW,
                            tmdbId = credit.tmdbId,
                            title = credit.title,
                            year = credit.year,
                            posterPath = credit.posterPath,
                            voteAverage = credit.voteAverage,
                        ),
                        mark = marks.of(credit.movie, credit.tmdbId),
                        sub = listOfNotNull(
                            credit.character,
                            credit.episodes?.let { if (it == 1) "1 episode" else "$it episodes" },
                        ),
                    ) { onOpen(credit) }
                }
            }
            // A short last row keeps the grid's column width.
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}
