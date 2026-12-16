package common

// "Similar titles" — TMDB's recommendations for an item, the details pages'
// "Similar movies" / "Similar shows" rail (D-024). Not a provider call site of
// its own: `recommendations` is appended to the /movie/{id} and /tv/{id} calls
// the snapshot already makes and parsed back out of the stored body, exactly as
// credits and images are — so a tracked item's rail renders with TMDB down.
//
// TMDB publishes recommendations per movie and per show only, so seasons and
// episodes have no rail and TVSeasonDetails does not append the section. A
// movie's list holds movies and a show's holds shows, which is why an entry
// carries no media type: the page it hangs off already knows the kind.
//
// Every entry is a foreign title as far as the SNAPSHOT knows. Its poster
// therefore goes through the cache proxy (data/cache), never data/assets — it
// is not this item's artwork, and filing it under the item directory would put
// it in front of a reconciler that deletes whatever its desired set does not
// name. The library may still hold the title: MarkSimilar joins the rail
// against the catalog per request, the person page's local join (D-027), so a
// card says what this user already did with it.

// SimilarMax bounds the rail. TMDB returns one page of at most 20 and no second
// page is ever fetched, so today this is a no-op; it documents the ceiling.
const SimilarMax = 20

// snapshotRecommendation is one entry of the appended `recommendations`
// section. A /movie/{id} body carries title and release_date, a /tv/{id} body
// name and first_air_date; the reader takes whichever is set, so one projection
// serves both pages.
type snapshotRecommendation struct {
	ID           int64   `json:"id"`
	Title        string  `json:"title"`
	Name         string  `json:"name"`
	ReleaseDate  string  `json:"release_date"`
	FirstAirDate string  `json:"first_air_date"`
	PosterPath   string  `json:"poster_path"`
	VoteAverage  float64 `json:"vote_average"`
}

// SimilarTitle is one card of the "Similar" rail: a foreign title, addressed by
// its TMDB id because it has no local row. Nullable fields are pointers without
// omitempty — the SPA distinguishes null from absent.
type SimilarTitle struct {
	TMDBID int64   `json:"tmdb_id"`
	Title  string  `json:"title"`
	Year   *string `json:"year"` // "1999", or null when TMDB has no date
	// TMDB community score (0–10); null when TMDB reports 0 ("unrated").
	Rating *float64 `json:"rating"`
	// Relative URLs of the locally proxied poster variants (w185 / w500), or
	// null when TMDB has none. Never a provider URL.
	Poster     *string `json:"poster"`
	PosterFull *string `json:"poster_full"`
	// The library marks, the trending entry's own (D-034): all zero for a
	// title the catalog has no row for. ID is the local id a card links by,
	// null when there is none. Watched keeps the watchlist page's meaning (a
	// movie: any watch; a show: COMPLETED), InHistory the looser "any watch".
	ID          *int64 `json:"id"`
	Watched     bool   `json:"watched"`
	InHistory   bool   `json:"in_history"`
	Watchlisted bool   `json:"watchlisted"`
	Favorited   bool   `json:"favorited"`
	Dropped     bool   `json:"dropped"`
	// THIS user's own 1–10 rating of the title, or null.
	UserRating *int `json:"user_rating"`
}

// MarkSimilar stamps a rail's entries with what the library says about them,
// in place. flags is the rail's own kind's map (LibraryMovieFlags for a
// movie's rail, LibraryShowFlags for a show's), keyed by tmdb_id.
func MarkSimilar(similar []SimilarTitle, flags map[int64]LibraryFlag) {
	for i := range similar {
		f, ok := flags[similar[i].TMDBID]
		if !ok {
			continue
		}
		id := f.ID
		e := &similar[i]
		e.ID, e.Watched, e.InHistory = &id, f.Watched, f.InHistory
		e.Watchlisted, e.Favorited, e.Dropped = f.Watchlisted, f.Favorited, f.Dropped
		e.UserRating = f.Rating
	}
}

// SimilarTitles projects the snapshot's recommendations into rail entries, in
// TMDB's order — it is a relevance ranking, so nothing here re-sorts it — with
// entries missing an id or a title dropped, capped at SimilarMax. Never nil:
// a snapshot with no section and one listing nobody both render an empty rail.
func SimilarTitles(snap MediaSnapshot) []SimilarTitle {
	out := make([]SimilarTitle, 0, len(snap.Recommendations.Results))
	for _, r := range snap.Recommendations.Results {
		title := r.Title
		if title == "" {
			title = r.Name
		}
		if r.ID == 0 || title == "" {
			continue
		}
		date := r.ReleaseDate
		if date == "" {
			date = r.FirstAirDate
		}
		entry := SimilarTitle{TMDBID: r.ID, Title: title, Year: YearOf(date)}
		if r.VoteAverage > 0 {
			v := r.VoteAverage
			entry.Rating = &v
		}
		if r.PosterPath != "" {
			thumb := PosterProxyURL(PosterSizeThumb, r.PosterPath)
			full := PosterProxyURL(PosterSizeFull, r.PosterPath)
			entry.Poster, entry.PosterFull = &thumb, &full
		}
		out = append(out, entry)
		if len(out) == SimilarMax {
			break
		}
	}
	return out
}
