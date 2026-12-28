package devicesync

import (
	"context"
	"database/sql"

	"mbyte.ro/sofalog/db"
)

// The snapshot's reads (D-040): every row of one user's video state, joined to
// its title's TMDB id — a local id never leaves the database. They are the
// Android backup writer's own reads with the user filter added (its movie and
// show arms are separate queries here rather than a UNION), and three rules
// hold all of them:
//
//   - every predicate carries user_id AND target_type — the pair identifies a
//     polymorphic target, the id alone identifies nothing (D-013);
//   - the joins are INNER, so a row whose target is gone is dropped rather
//     than sent as a title nobody can resolve;
//   - nothing is ordered here: the fold owns the document's order, so the
//     same rows always fold to the same bytes whatever the engine returns.
//
// The JSON names are the shared fixture's (fixtures/video-rules/
// backup-document.json), which the Kotlin writer runs too.

type movieWatchRow struct {
	TMDBID    int64  `json:"tmdb_id"`
	Title     string `json:"title"`
	WatchedAt string `json:"watched_at"`
}

type episodeWatchRow struct {
	ShowTMDBID    int64  `json:"show_tmdb_id"`
	ShowTitle     string `json:"show_title"`
	Season        int    `json:"season"`
	Episode       int    `json:"episode"`
	EpisodeTMDBID *int64 `json:"episode_tmdb_id"`
	WatchedAt     string `json:"watched_at"`
}

// titleRatingRow is a movie's or a show's rating; Type says which.
type titleRatingRow struct {
	Type   string `json:"type"`
	TMDBID int64  `json:"tmdb_id"`
	Title  string `json:"title"`
	Rating int    `json:"rating"`
	At     string `json:"at"`
}

type episodeRatingRow struct {
	ShowTMDBID    int64  `json:"show_tmdb_id"`
	ShowTitle     string `json:"show_title"`
	Season        int    `json:"season"`
	Episode       int    `json:"episode"`
	EpisodeTMDBID *int64 `json:"episode_tmdb_id"`
	Rating        int    `json:"rating"`
	At            string `json:"at"`
}

// listRow is a watchlist entry, a favorite or a dropped show: a title and the
// instant it joined. Type is movie or show.
type listRow struct {
	Type   string `json:"type"`
	TMDBID int64  `json:"tmdb_id"`
	Title  string `json:"title"`
	At     string `json:"at"`
}

type movieCopyRow struct {
	TMDBID int64  `json:"tmdb_id"`
	Title  string `json:"title"`
	Kind   string `json:"kind"`
	At     string `json:"at"`
}

type seasonCopyRow struct {
	ShowTMDBID int64  `json:"show_tmdb_id"`
	ShowTitle  string `json:"show_title"`
	Season     int    `json:"season"`
	Kind       string `json:"kind"`
	At         string `json:"at"`
}

// customListRow is one custom list (D-048), named by its uid.
type customListRow struct {
	ID          string `json:"id"`
	Name        string `json:"name"`
	Description string `json:"description"`
	OrderBy     string `json:"order_by"`
	Order       string `json:"order"`
	CreatedAt   string `json:"created_at"`
}

// customListItemRow is one title's place on one custom list; List is the
// list's uid and Type is movie or show.
type customListItemRow struct {
	Type     string `json:"type"`
	TMDBID   int64  `json:"tmdb_id"`
	Title    string `json:"title"`
	List     string `json:"list"`
	AddedAt  string `json:"added_at"`
	Position int    `json:"position"`
}

// snapshotRows is one user's state as the database hands it over.
type snapshotRows struct {
	MovieWatches   []movieWatchRow     `json:"movie_watches"`
	EpisodeWatches []episodeWatchRow   `json:"episode_watches"`
	Ratings        []titleRatingRow    `json:"ratings"`
	EpisodeRatings []episodeRatingRow  `json:"episode_ratings"`
	Watchlist      []listRow           `json:"watchlist"`
	Favorites      []listRow           `json:"favorites"`
	Dropped        []listRow           `json:"dropped"`
	MovieCopies    []movieCopyRow      `json:"movie_copies"`
	SeasonCopies   []seasonCopyRow     `json:"season_copies"`
	Lists          []customListRow     `json:"lists"`
	ListItems      []customListItemRow `json:"list_items"`
}

// collect runs one query and scans every row with scan.
func collect[T any](ctx context.Context, tx db.Tx, scan func(*sql.Rows, *T) error, q string, args ...any) ([]T, error) {
	rows, err := tx.Query(ctx, q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var out []T
	for rows.Next() {
		var row T
		if err := scan(rows, &row); err != nil {
			return nil, err
		}
		out = append(out, row)
	}
	return out, rows.Err()
}

// readSnapshotRows reads every row set. tx is a read transaction, so they
// are one view of the user's state: a watch and the rating written with it are
// both there or both absent.
func readSnapshotRows(ctx context.Context, tx db.Tx, userID int64) (snapshotRows, error) {
	const movieWatches = `
SELECT m.tmdb_id, m.title, w.watched_at
FROM user_watch_history w
JOIN movies m ON m.id = w.target_id
WHERE w.user_id = ? AND w.target_type = 'movie'`

	const episodeWatches = `
SELECT sh.tmdb_id, sh.title, e.season_number, e.episode_number, e.tmdb_id, w.watched_at
FROM user_watch_history w
JOIN episodes e ON e.id = w.target_id
JOIN shows sh ON sh.id = e.show_id
WHERE w.user_id = ? AND w.target_type = 'episode'`

	// A season rating is never read: seasons are not rateable (D-020), and the
	// document has nowhere to put one.
	const movieRatings = `
SELECT m.tmdb_id, m.title, r.rating, r.updated_at
FROM user_video_ratings r
JOIN movies m ON m.id = r.target_id
WHERE r.user_id = ? AND r.target_type = 'movie'`

	const showRatings = `
SELECT sh.tmdb_id, sh.title, r.rating, r.updated_at
FROM user_video_ratings r
JOIN shows sh ON sh.id = r.target_id
WHERE r.user_id = ? AND r.target_type = 'show'`

	const episodeRatings = `
SELECT sh.tmdb_id, sh.title, e.season_number, e.episode_number, e.tmdb_id, r.rating, r.updated_at
FROM user_video_ratings r
JOIN episodes e ON e.id = r.target_id
JOIN shows sh ON sh.id = e.show_id
WHERE r.user_id = ? AND r.target_type = 'episode'`

	const movieWatchlist = `
SELECT m.tmdb_id, m.title, l.added_at
FROM user_video_watchlist l
JOIN movies m ON m.id = l.target_id
WHERE l.user_id = ? AND l.target_type = 'movie'`

	const showWatchlist = `
SELECT sh.tmdb_id, sh.title, l.added_at
FROM user_video_watchlist l
JOIN shows sh ON sh.id = l.target_id
WHERE l.user_id = ? AND l.target_type = 'show'`

	const movieFavorites = `
SELECT m.tmdb_id, m.title, l.added_at
FROM user_video_favorites l
JOIN movies m ON m.id = l.target_id
WHERE l.user_id = ? AND l.target_type = 'movie'`

	const showFavorites = `
SELECT sh.tmdb_id, sh.title, l.added_at
FROM user_video_favorites l
JOIN shows sh ON sh.id = l.target_id
WHERE l.user_id = ? AND l.target_type = 'show'`

	// The one status that travels. updated_at is the drop instant: SetShowDropped
	// stamps it and no recompute touches a dropped row (D-010).
	const dropped = `
SELECT sh.tmdb_id, sh.title, st.updated_at
FROM user_show_states st
JOIN shows sh ON sh.id = st.show_id
WHERE st.user_id = ? AND st.status = 'dropped'`

	// Copies live per movie and per season (D-021); the CHECK-admitted show and
	// episode targets are unwritable and are not read.
	const movieCopies = `
SELECT m.tmdb_id, m.title, c.kind, c.added_at
FROM user_video_copies c
JOIN movies m ON m.id = c.target_id
WHERE c.user_id = ? AND c.target_type = 'movie'`

	const seasonCopies = `
SELECT sh.tmdb_id, sh.title, se.season_number, c.kind, c.added_at
FROM user_video_copies c
JOIN seasons se ON se.id = c.target_id
JOIN shows sh ON sh.id = se.show_id
WHERE c.user_id = ? AND c.target_type = 'season'`

	// Custom lists (D-048). The lists themselves are read whole — an empty one
	// travels — and each item is joined to its list for the uid and to its
	// title for the TMDB id, so neither local id leaves the database.
	const customLists = `
SELECT uid, name, description, order_by, order_dir, created_at
FROM user_video_lists
WHERE user_id = ?`

	const movieListItems = `
SELECT m.tmdb_id, m.title, l.uid, li.added_at, li.position
FROM user_video_list_items li
JOIN user_video_lists l ON l.id = li.list_id
JOIN movies m ON m.id = li.target_id
WHERE li.user_id = ? AND li.target_type = 'movie'`

	const showListItems = `
SELECT sh.tmdb_id, sh.title, l.uid, li.added_at, li.position
FROM user_video_list_items li
JOIN user_video_lists l ON l.id = li.list_id
JOIN shows sh ON sh.id = li.target_id
WHERE li.user_id = ? AND li.target_type = 'show'`

	scanEpisodeWatch := func(r *sql.Rows, row *episodeWatchRow) error {
		return r.Scan(&row.ShowTMDBID, &row.ShowTitle, &row.Season, &row.Episode, &row.EpisodeTMDBID, &row.WatchedAt)
	}
	scanEpisodeRating := func(r *sql.Rows, row *episodeRatingRow) error {
		return r.Scan(&row.ShowTMDBID, &row.ShowTitle, &row.Season, &row.Episode, &row.EpisodeTMDBID, &row.Rating, &row.At)
	}
	// The kind is the query's, not a column: each arm reads one target type.
	scanRating := func(kind string) func(*sql.Rows, *titleRatingRow) error {
		return func(r *sql.Rows, row *titleRatingRow) error {
			row.Type = kind
			return r.Scan(&row.TMDBID, &row.Title, &row.Rating, &row.At)
		}
	}
	scanList := func(kind string) func(*sql.Rows, *listRow) error {
		return func(r *sql.Rows, row *listRow) error {
			row.Type = kind
			return r.Scan(&row.TMDBID, &row.Title, &row.At)
		}
	}

	var out snapshotRows
	var err error
	if out.MovieWatches, err = collect(ctx, tx, func(r *sql.Rows, row *movieWatchRow) error {
		return r.Scan(&row.TMDBID, &row.Title, &row.WatchedAt)
	}, movieWatches, userID); err != nil {
		return out, err
	}
	if out.EpisodeWatches, err = collect(ctx, tx, scanEpisodeWatch, episodeWatches, userID); err != nil {
		return out, err
	}
	for _, arm := range []struct{ kind, q string }{{"movie", movieRatings}, {"show", showRatings}} {
		rows, err := collect(ctx, tx, scanRating(arm.kind), arm.q, userID)
		if err != nil {
			return out, err
		}
		out.Ratings = append(out.Ratings, rows...)
	}
	if out.EpisodeRatings, err = collect(ctx, tx, scanEpisodeRating, episodeRatings, userID); err != nil {
		return out, err
	}
	for _, arm := range []struct{ kind, q string }{{"movie", movieWatchlist}, {"show", showWatchlist}} {
		rows, err := collect(ctx, tx, scanList(arm.kind), arm.q, userID)
		if err != nil {
			return out, err
		}
		out.Watchlist = append(out.Watchlist, rows...)
	}
	for _, arm := range []struct{ kind, q string }{{"movie", movieFavorites}, {"show", showFavorites}} {
		rows, err := collect(ctx, tx, scanList(arm.kind), arm.q, userID)
		if err != nil {
			return out, err
		}
		out.Favorites = append(out.Favorites, rows...)
	}
	if out.Dropped, err = collect(ctx, tx, scanList("show"), dropped, userID); err != nil {
		return out, err
	}
	if out.MovieCopies, err = collect(ctx, tx, func(r *sql.Rows, row *movieCopyRow) error {
		return r.Scan(&row.TMDBID, &row.Title, &row.Kind, &row.At)
	}, movieCopies, userID); err != nil {
		return out, err
	}
	if out.SeasonCopies, err = collect(ctx, tx, func(r *sql.Rows, row *seasonCopyRow) error {
		return r.Scan(&row.ShowTMDBID, &row.ShowTitle, &row.Season, &row.Kind, &row.At)
	}, seasonCopies, userID); err != nil {
		return out, err
	}
	if out.Lists, err = collect(ctx, tx, func(r *sql.Rows, row *customListRow) error {
		return r.Scan(&row.ID, &row.Name, &row.Description, &row.OrderBy, &row.Order, &row.CreatedAt)
	}, customLists, userID); err != nil {
		return out, err
	}
	for _, arm := range []struct{ kind, q string }{{"movie", movieListItems}, {"show", showListItems}} {
		kind := arm.kind
		rows, err := collect(ctx, tx, func(r *sql.Rows, row *customListItemRow) error {
			row.Type = kind
			return r.Scan(&row.TMDBID, &row.Title, &row.List, &row.AddedAt, &row.Position)
		}, arm.q, userID)
		if err != nil {
			return out, err
		}
		out.ListItems = append(out.ListItems, rows...)
	}
	return out, nil
}
