package common

import (
	"context"
	"database/sql"

	"mbyte.ro/sofalog/db"
)

// LibraryFlag is one catalog row as the person page's filmography needs it
// (D-027): the local id a card links by, and whether THIS user has watched it.
type LibraryFlag struct {
	ID int64
	// Watched is the watchlist page's meaning per kind — a movie: any watch
	// in the log; a show: COMPLETED. InHistory is the looser "have I seen any
	// of it": the same fact for a movie, but for a show any episode watch at
	// all, finished or not — what the person page's "Seen with" grid asks.
	Watched   bool
	InHistory bool
	// The other three library states a poster card marks, each its own axis
	// (D-011, D-030): a title can hold any mix of them. Dropped is a show's
	// alone — a movie cannot be dropped, so the movie arm never sets it.
	Watchlisted bool
	Favorited   bool
	Dropped     bool
	// Rating is this user's own 1–10 rating of the title itself (never an
	// episode's), nil when unrated — the similar rail's "your rating" badge.
	Rating *int
}

// LibraryMovieFlags returns every movie in the catalog keyed by tmdb_id, with
// this user's watched flag — any watch in the log, the watchlist page's movie
// meaning. Whole catalog rather than the person's credit ids: a variable-length
// IN list is a spliced fragment, and the catalog is a household's library —
// thousands of rows at most, each one indexed EXISTS probe — on a page that
// already waits on a live TMDB round trip. Revisit with a chunked IN if a
// catalog ever grows past what one scan answers in a few milliseconds.
//
// EXISTS, never a LEFT JOIN: user_watch_history fans out (a rewatch is a new
// row), so joining it would multiply the result.//
// The expression is selected twice: for a movie, watched and in-history are
// the same fact, and one scanner reads both queries' leading columns.
func LibraryMovieFlags(ctx context.Context, d *db.DB, userID int64) (map[int64]LibraryFlag, error) {
	const q = `
SELECT m.id, m.tmdb_id,
       EXISTS (SELECT 1 FROM user_watch_history h
               WHERE h.user_id = ? AND h.target_type = 'movie' AND h.target_id = m.id),
       EXISTS (SELECT 1 FROM user_watch_history h
               WHERE h.user_id = ? AND h.target_type = 'movie' AND h.target_id = m.id),
       EXISTS (SELECT 1 FROM user_video_watchlist wl
               WHERE wl.user_id = ? AND wl.target_type = 'movie' AND wl.target_id = m.id),
       EXISTS (SELECT 1 FROM user_video_favorites f
               WHERE f.user_id = ? AND f.target_type = 'movie' AND f.target_id = m.id),
       (SELECT r.rating FROM user_video_ratings r
        WHERE r.user_id = ? AND r.target_type = 'movie' AND r.target_id = m.id)
FROM movies m`
	return scanLibraryFlags(false)(d.Read(ctx, q, userID, userID, userID, userID, userID))
}

// LibraryShowFlags is the show arm: watched means COMPLETED — the stored status
// reached 'watched' (D-012), the watchlist page's meaning of a ✓ on a show
// card. Never "started": a show with one episode watched is in the library
// (id set) but not watched.//
// InHistory is any episode watch of the show, Specials included, read from the
// STATE ROW rather than the log: a non-dropped show status IS "at least one
// episode in the history" (RecomputeShowStatus ensures the row on the first
// watch and the collapse deletes it with the last), so one keyed probe answers
// it. A 'dropped' row is the exception — the collapse keeps it after the last
// watch goes, and the backup importer's StampShowDropped can write one with no
// watch at all — so for those few rows alone the log is asked through
// `episodes`. Probing the log for every show instead walked every episode watch
// of the user per show — shows × watches, ~700 ms on a 1,000-show, 24k-watch
// library.
func LibraryShowFlags(ctx context.Context, d *db.DB, userID int64) (map[int64]LibraryFlag, error) {
	const q = `
SELECT sh.id, sh.tmdb_id,
       EXISTS (SELECT 1 FROM user_show_states st
               WHERE st.user_id = ? AND st.show_id = sh.id AND st.status = 'watched'),
       EXISTS (SELECT 1 FROM user_show_states st
               WHERE st.user_id = ? AND st.show_id = sh.id
                 AND (st.status <> 'dropped'
                      OR EXISTS (SELECT 1 FROM user_watch_history h
                                 JOIN episodes e ON e.id = h.target_id
                                 WHERE h.user_id = st.user_id AND h.target_type = 'episode'
                                   AND e.show_id = sh.id))),
       EXISTS (SELECT 1 FROM user_video_watchlist wl
               WHERE wl.user_id = ? AND wl.target_type = 'show' AND wl.target_id = sh.id),
       EXISTS (SELECT 1 FROM user_video_favorites f
               WHERE f.user_id = ? AND f.target_type = 'show' AND f.target_id = sh.id),
       EXISTS (SELECT 1 FROM user_show_states st
               WHERE st.user_id = ? AND st.show_id = sh.id AND st.status = 'dropped'),
       (SELECT r.rating FROM user_video_ratings r
        WHERE r.user_id = ? AND r.target_type = 'show' AND r.target_id = sh.id)
FROM shows sh`
	return scanLibraryFlags(true)(d.Read(ctx, q, userID, userID, userID, userID, userID, userID))
}

// scanLibraryFlags folds (id, tmdb_id, watched, in_history, watchlisted,
// favorited[, dropped], rating) rows into a map by tmdb_id; withDropped reads
// the show arm's dropped column, which the movie arm does not select. The
// rating is each arm's last column, NULL when the title is unrated.
// Never nil: a person whose credits the library holds none of reads from an
// empty map like anyone else.
func scanLibraryFlags(withDropped bool) func(*sql.Rows, error) (map[int64]LibraryFlag, error) {
	return func(rows *sql.Rows, err error) (map[int64]LibraryFlag, error) {
		if err != nil {
			return nil, err
		}
		defer rows.Close()
		out := map[int64]LibraryFlag{}
		for rows.Next() {
			var tmdbID int64
			var f LibraryFlag
			dest := []any{&f.ID, &tmdbID, &f.Watched, &f.InHistory, &f.Watchlisted, &f.Favorited}
			if withDropped {
				dest = append(dest, &f.Dropped)
			}
			var rating sql.NullInt64
			dest = append(dest, &rating)
			if err := rows.Scan(dest...); err != nil {
				return nil, err
			}
			if rating.Valid {
				v := int(rating.Int64)
				f.Rating = &v
			}
			out[tmdbID] = f
		}
		return out, rows.Err()
	}
}
