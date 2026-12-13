package restore

import (
	"bytes"
	"encoding/json"
	"io"
	"regexp"
	"slices"
	"strconv"
	"time"

	"mbyte.ro/sofalog/features/video/common"
)

// A Trakt account export (D-045), read on the server: the Go twin of the
// Android app's domain/TraktExport.kt. Trakt hands a user one zip of paged
// JSON files — watched-history-1.json, ratings-episodes-3.json, … — and this
// file is everything that is decided from those documents alone. The zip
// itself is opened in service_trakt.go.
//
// The two readers are held together by fixtures/video-rules/trakt-restore.json:
// change a rule here, change the fixture and the Kotlin side.
//
// The format is Trakt's, not sofalog's, so unlike the two other imports the
// decode is LENIENT — Trakt adds fields as it pleases, and a field sofalog does
// not read is not a reason to refuse a whole account. What is read is the
// handful of fields below; every one is optional, and an entry missing one it
// needs is a skipped entry, never a failed file.

// The reasons an export is refused before anything is imported from it.
const (
	traktRefusedNotZip = "not_zip"

	traktRefusedTooLarge = "too_large"

	// No file of the export's own was found: some other zip.
	traktRefusedNotExport = "not_trakt"

	// A file of the export is not the JSON list it should be. The whole export
	// is refused rather than imported without it: with the library made to
	// match the file, a history page that went unread would read as "never
	// watched".
	traktRefusedUnreadable = "unreadable"

	// A hidden season: sofalog drops a show, never one season of it.
	skipDroppedTarget = "dropped_target_unsupported"

	// A hidden show the export has no watch for: only a started show can be
	// dropped (D-010).
	skipDroppedNotStarted = "dropped_not_started"
)

// The export's files sofalog reads, by family. A family is one file or a
// numbered run of them (`ratings-movies-1.json`, `-2`, …). Everything else in
// the zip — personal lists, comments, notes, the collection, playback
// progress, the network, the watched-movies / watched-shows aggregates the
// history already spells out — is not opened.
const (
	traktFileHistory = "watched-history"

	traktFileWatchlist = "lists-watchlist"

	traktFileFavorites = "lists-favorites"

	// The shows and seasons hidden from Trakt's progress view — its "drop".
	traktFileHidden = "hidden-progress-watched"

	traktFileProfile = "user-profile.json"
)

// traktRatingFiles is the four rating families in the order they are read,
// which is the order their skips are reported in.
var traktRatingFiles = []string{"ratings-movies", "ratings-shows", "ratings-seasons", "ratings-episodes"}

// traktDataFile matches one file of a family: the family name, an optional
// page number, `.json`. Anchored, so `hidden-progress-watched-reset.json` is
// not a page of `hidden-progress-watched`.
var traktDataFile = regexp.MustCompile(`^(watched-history|ratings-movies|ratings-shows|ratings-seasons|ratings-episodes|lists-watchlist|lists-favorites|hidden-progress-watched)(?:-([0-9]{1,6}))?\.json$`)

// traktRecognised reports whether name — a bare file name, no folder — is one
// the import reads.
func traktRecognised(name string) bool {
	return name == traktFileProfile || traktDataFile.MatchString(name)
}

type traktIDs struct {
	TMDB *int64 `json:"tmdb"`
}

// traktTitle is a movie or a show: its TMDB id, and the title a skipped entry
// is named by before the catalog can name it.
type traktTitle struct {
	Title *string  `json:"title"`
	IDs   traktIDs `json:"ids"`
}

type traktEpisode struct {
	Season *int     `json:"season"`
	Number *int     `json:"number"`
	IDs    traktIDs `json:"ids"`
}

type traktSeason struct {
	Number *int `json:"number"`
}

type traktHistoryEntry struct {
	Type      string        `json:"type"`
	WatchedAt string        `json:"watched_at"`
	Action    string        `json:"action"`
	Movie     *traktTitle   `json:"movie"`
	Show      *traktTitle   `json:"show"`
	Episode   *traktEpisode `json:"episode"`
}

type traktRatingEntry struct {
	Type    string        `json:"type"`
	RatedAt string        `json:"rated_at"`
	Rating  *int          `json:"rating"`
	Movie   *traktTitle   `json:"movie"`
	Show    *traktTitle   `json:"show"`
	Season  *traktSeason  `json:"season"`
	Episode *traktEpisode `json:"episode"`
}

// traktListEntry is one row of the watchlist or of the favorites.
type traktListEntry struct {
	Type     string        `json:"type"`
	ListedAt string        `json:"listed_at"`
	Movie    *traktTitle   `json:"movie"`
	Show     *traktTitle   `json:"show"`
	Season   *traktSeason  `json:"season"`
	Episode  *traktEpisode `json:"episode"`
}

type traktHiddenEntry struct {
	Type     string       `json:"type"`
	HiddenAt string       `json:"hidden_at"`
	Show     *traktTitle  `json:"show"`
	Season   *traktSeason `json:"season"`
}

// TraktExport is the export's documents sofalog reads, each family's pages
// joined in page order.
type TraktExport struct {
	// Username is the Trakt account the export says it is of; shown on the
	// preview so the user sees whose file they picked. Nothing else reads it.
	Username  *string
	History   []traktHistoryEntry
	Ratings   []traktRatingEntry
	Watchlist []traktListEntry
	Favorites []traktListEntry
	Hidden    []traktHiddenEntry
}

// traktPages returns one family's files in page order: the unnumbered file
// first (page 0), then by number — numerically, so page 10 follows page 9.
func traktPages(files map[string][]byte, family string) []string {
	type page struct {
		name   string
		number int
	}
	var pages []page
	for name := range files {
		m := traktDataFile.FindStringSubmatch(name)
		if m == nil || m[1] != family {
			continue
		}
		n := 0
		if m[2] != "" {
			n, _ = strconv.Atoi(m[2])
		}
		pages = append(pages, page{name, n})
	}
	slices.SortFunc(pages, func(x, y page) int {
		if x.number != y.number {
			return x.number - y.number
		}
		// `x.json` and `x-0.json` are both page 0; the name settles it.
		if x.name < y.name {
			return -1
		}
		return 1
	})
	names := make([]string, len(pages))
	for i, p := range pages {
		names[i] = p.name
	}
	return names
}

// traktMaxRecords bounds how many entries the files read may hold, together.
// The unzipped budget alone does not bound what decoding allocates: a list of
// empty objects is three bytes an entry in the file and many times that once
// decoded. A fifteen-year account is some ten thousand entries.
const traktMaxRecords = 500_000

// readTraktFamily decodes every page of one family onto the end of into, one
// entry at a time, so a page is never held decoded twice and the count stops
// the read where it passes the limit. left is what the limit still allows,
// across every family.
//
// A page reads as json.Unmarshal would read it into a list: `null` is an empty
// page, a `null` entry is one with nothing in it, and anything after the list
// refuses the page.
func readTraktFamily[T any](files map[string][]byte, family string, found *bool, into []T, left *int) ([]T, error) {
	for _, name := range traktPages(files, family) {
		*found = true
		unreadable := refuseBackup(traktRefusedUnreadable,
			"%s in this export could not be read — export from Trakt again", name)

		dec := json.NewDecoder(bytes.NewReader(files[name]))
		open, err := dec.Token()
		if err != nil {
			return nil, unreadable
		}
		if open != nil {
			if open != json.Delim('[') {
				return nil, unreadable
			}
			for dec.More() {
				if *left == 0 {
					return nil, refuseBackup(traktRefusedTooLarge,
						"this export holds too many entries to be a Trakt export")
				}
				*left--
				var entry T
				if err := dec.Decode(&entry); err != nil {
					return nil, unreadable
				}
				into = append(into, entry)
			}
			if _, err := dec.Token(); err != nil {
				return nil, unreadable
			}
		}
		if _, err := dec.Token(); err != io.EOF {
			return nil, unreadable
		}
	}
	return into, nil
}

// readTraktExport turns the export's files — bare file name to content — into
// its documents. Files it does not recognise are ignored; an export with none
// of the data families is not a Trakt export.
func readTraktExport(files map[string][]byte) (TraktExport, error) {
	return readTraktExportWithin(files, traktMaxRecords)
}

// readTraktExportWithin is readTraktExport with the entry limit stated, so a
// test can reach it with a small file.
func readTraktExportWithin(files map[string][]byte, maxRecords int) (TraktExport, error) {
	var export TraktExport
	var err error
	found := false
	left := maxRecords

	if export.History, err = readTraktFamily(files, traktFileHistory, &found, export.History, &left); err != nil {
		return TraktExport{}, err
	}
	for _, family := range traktRatingFiles {
		if export.Ratings, err = readTraktFamily(files, family, &found, export.Ratings, &left); err != nil {
			return TraktExport{}, err
		}
	}
	if export.Watchlist, err = readTraktFamily(files, traktFileWatchlist, &found, export.Watchlist, &left); err != nil {
		return TraktExport{}, err
	}
	if export.Favorites, err = readTraktFamily(files, traktFileFavorites, &found, export.Favorites, &left); err != nil {
		return TraktExport{}, err
	}
	if export.Hidden, err = readTraktFamily(files, traktFileHidden, &found, export.Hidden, &left); err != nil {
		return TraktExport{}, err
	}
	if !found {
		return TraktExport{}, refuseBackup(traktRefusedNotExport,
			"this is not a Trakt export — choose the zip file Trakt gave you, as it is")
	}

	// The profile only names the account on the preview, so one that cannot be
	// read costs the name and nothing else.
	if raw, ok := files[traktFileProfile]; ok {
		var profile struct {
			Username *string `json:"username"`
		}
		if json.Unmarshal(raw, &profile) == nil {
			export.Username = profile.Username
		}
	}
	return export, nil
}

// traktID is a movie's or show's TMDB id out of an entry, positive or absent.
func traktID(t *traktTitle) (int64, bool) {
	if t == nil {
		return 0, false
	}
	return titleID(t.IDs.TMDB)
}

func traktName(t *traktTitle) *string {
	if t == nil {
		return nil
	}
	return t.Title
}

// traktValidator walks the export once, on the Ticket Box plan builder.
type traktValidator struct {
	*planBuilder
}

// refuse records one entry the import will not take. tmdbID is the movie's or
// show's own id for an entry that is about the title itself; showID names the
// show for a season or an episode entry.
func (v *traktValidator) refuse(kind, entryType string, tmdbID, showID *int64, season, episode *int, title *string, reason string) {
	v.skips = append(v.skips, RestoreSkip{
		Kind: kind, Type: entryType, TMDBID: tmdbID, ShowTMDBID: showID,
		Season: season, Episode: episode, Reason: reason, Title: title,
	})
}

// movieGroupOf and showGroupOf find or start a title's group. Every Trakt
// group states the title's whole state except its owned copies, which the
// export does not carry: keepCopies leaves those alone.
func (v *traktValidator) movieGroupOf(id int64, title *string) *movieGroup {
	g := v.movie(id)
	g.keepCopies = true
	if g.title == nil {
		g.title = title
	}
	return g
}

func (v *traktValidator) showGroupOf(id int64, title *string) *showGroup {
	g := v.show(id)
	g.keepCopies = true
	if g.title == nil {
		g.title = title
	}
	return g
}

// episodeOf is the show id and position an episode entry must carry. Season 0
// is Specials and a pilot may be episode 0, so only negatives are refused.
func episodeOf(show *traktTitle, e *traktEpisode) (showID int64, season, episode int, reason string) {
	showID, ok := traktID(show)
	if !ok {
		return 0, 0, 0, skipMissingTMDBID
	}
	if e == nil || e.Season == nil || e.Number == nil || *e.Season < 0 || *e.Number < 0 {
		return 0, 0, 0, skipMissingPosition
	}
	return showID, *e.Season, *e.Number, ""
}

// entryIDs is what a skip reports about an entry: the title's own id for a
// movie or show entry, the show's id and the position for a season or episode.
func entryIDs(entryType string, movie, show *traktTitle, season *traktSeason, e *traktEpisode) (tmdbID, showID *int64, seasonNo, episodeNo *int, title *string) {
	switch entryType {
	case "movie":
		if movie != nil {
			return movie.IDs.TMDB, nil, nil, nil, movie.Title
		}
		return nil, nil, nil, nil, nil
	case "show":
		if show != nil {
			return show.IDs.TMDB, nil, nil, nil, show.Title
		}
		return nil, nil, nil, nil, nil
	}
	if show != nil {
		showID, title = show.IDs.TMDB, show.Title
	}
	switch {
	case e != nil:
		seasonNo, episodeNo = e.Season, e.Number
	case season != nil:
		seasonNo = season.Number
	}
	return nil, showID, seasonNo, episodeNo, title
}

// ValidateTraktExport turns the export into a plan and the list of entries
// that can never be taken — the app's validateTraktExport, rule for rule, and
// pure like the two other validators. Per entry the first failing check names
// the reason; skips come out in file order: history, ratings (movies, shows,
// seasons, episodes), watchlist, favorites, hidden.
//
// Every title the export names becomes one group that states the title's whole
// state, as a sofalog backup's does: the run makes the library match it for
// that title and leaves every other title alone.
func ValidateTraktExport(export TraktExport, now time.Time) (restorePlan, []RestoreSkip) {
	v := &traktValidator{&planBuilder{movies: map[int64]*movieGroup{}, shows: map[int64]*showGroup{}, now: now}}

	for _, e := range export.History {
		tmdbID, showRef, seasonNo, episodeNo, title := entryIDs(e.Type, e.Movie, e.Show, nil, e.Episode)
		skip := func(reason string) {
			v.refuse(restoreKindHistory, e.Type, tmdbID, showRef, seasonNo, episodeNo, title, reason)
		}
		switch e.Type {
		case "movie":
			id, ok := traktID(e.Movie)
			if !ok {
				skip(skipMissingTMDBID)
				continue
			}
			at, reason := v.instant(e.WatchedAt)
			if reason != "" {
				skip(reason)
				continue
			}
			if !slices.Contains(watchTypes, e.Action) {
				skip(skipInvalidWatchType)
				continue
			}
			g := v.movieGroupOf(id, title)
			g.watches = append(g.watches, plannedWatch{at: at, watchType: e.Action})
		case "episode":
			showID, season, episode, reason := episodeOf(e.Show, e.Episode)
			if reason != "" {
				skip(reason)
				continue
			}
			at, reason := v.instant(e.WatchedAt)
			if reason != "" {
				skip(reason)
				continue
			}
			if !slices.Contains(watchTypes, e.Action) {
				skip(skipInvalidWatchType)
				continue
			}
			g := v.showGroupOf(showID, title)
			g.watches = append(g.watches, plannedEpisodeWatch{
				season: season, episode: episode, tmdbID: e.Episode.IDs.TMDB, at: at, watchType: e.Action,
			})
		default:
			skip(skipUnknownType)
		}
	}

	// Ratings: a later entry for the same target wins, as the upsert would
	// decide anyway — deciding it here keeps the count honest.
	episodeRatings := map[int64]map[episodeKey]plannedEpisodeRating{}
	for _, e := range export.Ratings {
		tmdbID, showRef, seasonNo, episodeNo, title := entryIDs(e.Type, e.Movie, e.Show, e.Season, e.Episode)
		skip := func(reason string) {
			v.refuse(restoreKindRating, e.Type, tmdbID, showRef, seasonNo, episodeNo, title, reason)
		}
		switch e.Type {
		case "season":
			skip(skipSeasonRating)
			continue
		case "movie", "show", "episode":
		default:
			skip(skipUnknownType)
			continue
		}
		if e.Rating == nil || common.AssertRatingInRange(*e.Rating) != nil {
			skip(skipRatingOutOfRange)
			continue
		}
		if e.Type == "episode" {
			showID, season, episode, reason := episodeOf(e.Show, e.Episode)
			if reason != "" {
				skip(reason)
				continue
			}
			at, reason := v.instant(e.RatedAt)
			if reason != "" {
				skip(reason)
				continue
			}
			v.showGroupOf(showID, title)
			if episodeRatings[showID] == nil {
				episodeRatings[showID] = map[episodeKey]plannedEpisodeRating{}
			}
			episodeRatings[showID][episodeKey{season, episode}] = plannedEpisodeRating{
				season: season, episode: episode, tmdbID: e.Episode.IDs.TMDB,
				rating: plannedRating{value: *e.Rating, at: at},
			}
			continue
		}
		ref := e.Movie
		if e.Type == "show" {
			ref = e.Show
		}
		id, ok := traktID(ref)
		if !ok {
			skip(skipMissingTMDBID)
			continue
		}
		at, reason := v.instant(e.RatedAt)
		if reason != "" {
			skip(reason)
			continue
		}
		r := plannedRating{value: *e.Rating, at: at}
		if e.Type == "movie" {
			v.movieGroupOf(id, title).rating = &r
		} else {
			v.showGroupOf(id, title).showRating = &r
		}
	}
	for showID, byKey := range episodeRatings {
		g := v.show(showID)
		for _, r := range byKey {
			g.episodeRatings = append(g.episodeRatings, r)
		}
		slices.SortFunc(g.episodeRatings, func(x, y plannedEpisodeRating) int {
			if x.season != y.season {
				return x.season - y.season
			}
			return x.episode - y.episode
		})
	}

	// The two lists are one shape and one rule: movies and shows only (D-011,
	// D-030). Trakt lets a season or an episode onto the watchlist, which
	// sofalog does not, and says so by name; on the favorites, where Trakt
	// has neither, one is simply a type sofalog does not know.
	listed := func(kind, partReason string, entries []traktListEntry, set func(movie bool, id int64, title *string, at string)) {
		for _, e := range entries {
			tmdbID, showRef, seasonNo, episodeNo, title := entryIDs(e.Type, e.Movie, e.Show, e.Season, e.Episode)
			skip := func(reason string) {
				v.refuse(kind, e.Type, tmdbID, showRef, seasonNo, episodeNo, title, reason)
			}
			switch e.Type {
			case "season", "episode":
				skip(partReason)
				continue
			case "movie", "show":
			default:
				skip(skipUnknownType)
				continue
			}
			ref := e.Movie
			if e.Type == "show" {
				ref = e.Show
			}
			id, ok := traktID(ref)
			if !ok {
				skip(skipMissingTMDBID)
				continue
			}
			at, reason := v.instant(e.ListedAt)
			if reason != "" {
				skip(reason)
				continue
			}
			set(e.Type == "movie", id, title, at)
		}
	}
	listed(restoreKindWatchlist, skipWatchlistTarget, export.Watchlist, func(movie bool, id int64, title *string, at string) {
		if movie {
			v.movieGroupOf(id, title).watchlistAt = &at
		} else {
			v.showGroupOf(id, title).watchlistAt = &at
		}
	})
	listed(restoreKindFavorite, skipUnknownType, export.Favorites, func(movie bool, id int64, title *string, at string) {
		if movie {
			v.movieGroupOf(id, title).favoriteAt = &at
		} else {
			v.showGroupOf(id, title).favoriteAt = &at
		}
	})

	// Hidden from progress is Trakt's drop. It is judged last, against the
	// watches the export itself has for the show: a show nobody started cannot
	// be dropped (D-010), and a hidden show the export says nothing else about
	// must not become a group — an exact group with no entry would only empty
	// the title.
	for _, e := range export.Hidden {
		tmdbID, showRef, seasonNo, _, title := entryIDs(e.Type, nil, e.Show, e.Season, nil)
		skip := func(reason string) {
			v.refuse(restoreKindDropped, e.Type, tmdbID, showRef, seasonNo, nil, title, reason)
		}
		switch e.Type {
		case "show":
		case "season":
			skip(skipDroppedTarget)
			continue
		default:
			skip(skipUnknownType)
			continue
		}
		id, ok := traktID(e.Show)
		if !ok {
			skip(skipMissingTMDBID)
			continue
		}
		at, reason := v.instant(e.HiddenAt)
		if reason != "" {
			skip(reason)
			continue
		}
		g, known := v.shows[id]
		if !known || len(g.watches) == 0 {
			skip(skipDroppedNotStarted)
			continue
		}
		g.droppedAt = &at
	}

	plan := restorePlan{
		movies: make([]*movieGroup, 0, len(v.movies)),
		shows:  make([]*showGroup, 0, len(v.shows)),
	}
	for _, g := range v.movies {
		plan.movies = append(plan.movies, g)
	}
	for _, g := range v.shows {
		plan.shows = append(plan.shows, g)
	}
	slices.SortFunc(plan.movies, func(x, y *movieGroup) int { return int(x.tmdbID - y.tmdbID) })
	slices.SortFunc(plan.shows, func(x, y *showGroup) int { return int(x.tmdbID - y.tmdbID) })
	return plan, v.skips
}
