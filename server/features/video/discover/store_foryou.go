package discover

import (
	"context"
	"database/sql"

	"mbyte.ro/sofalog/db"
)

// forYouSeed is one movie or show this user has touched, as the "For you"
// ranking reads it (D-046): its stored snapshot, which carries TMDB's
// recommendations, and the facts its weight is made of. Every timestamp is
// the stored RFC3339 text, "" when the row does not exist.
type forYouSeed struct {
	Kind         string // movie | show
	TMDBID       int64
	Title        string
	MetadataJSON string
	LastWatch    string // a movie's latest watch; a show's latest episode watch
	Rating       int    // 0 = not rated
	RatedAt      string
	FavoritedAt  string
	WatchlistAt  string
	InHistory    bool // a movie with any watch, a show with a state row
	Dropped      bool // a show whose state is dropped
}

// forYouMovieSeeds reads every movie this user has watched, rated, favorited
// or watchlisted. The rating, favorite and watchlist tables hold at most one
// row per (user, target), so they join; the watch log fans out (a rewatch is
// a new row), so it is only ever asked through a subquery.
func forYouMovieSeeds(ctx context.Context, d *db.DB, userID int64) ([]forYouSeed, error) {
	const q = `
SELECT m.tmdb_id, m.title, m.metadata_json,
       (SELECT MAX(h.watched_at) FROM user_watch_history h
        WHERE h.user_id = ? AND h.target_type = 'movie' AND h.target_id = m.id),
       r.rating, r.updated_at, f.added_at, wl.added_at
FROM movies m
LEFT JOIN user_video_ratings r
       ON r.user_id = ? AND r.target_type = 'movie' AND r.target_id = m.id
LEFT JOIN user_video_favorites f
       ON f.user_id = ? AND f.target_type = 'movie' AND f.target_id = m.id
LEFT JOIN user_video_watchlist wl
       ON wl.user_id = ? AND wl.target_type = 'movie' AND wl.target_id = m.id
WHERE r.rating IS NOT NULL OR f.added_at IS NOT NULL OR wl.added_at IS NOT NULL
   OR EXISTS (SELECT 1 FROM user_watch_history h
              WHERE h.user_id = ? AND h.target_type = 'movie' AND h.target_id = m.id)`
	rows, err := d.Read(ctx, q, userID, userID, userID, userID, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []forYouSeed
	for rows.Next() {
		s := forYouSeed{Kind: "movie"}
		var lastWatch, ratedAt, favAt, wlAt sql.NullString
		var rating sql.NullInt64
		if err := rows.Scan(&s.TMDBID, &s.Title, &s.MetadataJSON, &lastWatch, &rating, &ratedAt, &favAt, &wlAt); err != nil {
			return nil, err
		}
		s.LastWatch, s.RatedAt, s.FavoritedAt, s.WatchlistAt = lastWatch.String, ratedAt.String, favAt.String, wlAt.String
		s.Rating = int(rating.Int64)
		s.InHistory = lastWatch.Valid
		out = append(out, s)
	}
	return out, rows.Err()
}

// forYouShowSeeds is the show arm: a show with a state row (started, finished
// or dropped), a show-level rating, a favorite or a watchlist row. The latest
// episode watch goes through `episodes`, scoped by the pair as always.
func forYouShowSeeds(ctx context.Context, d *db.DB, userID int64) ([]forYouSeed, error) {
	const q = `
SELECT sh.tmdb_id, sh.title, sh.metadata_json,
       (SELECT MAX(h.watched_at) FROM user_watch_history h
        JOIN episodes e ON e.id = h.target_id
        WHERE h.user_id = ? AND h.target_type = 'episode' AND e.show_id = sh.id),
       st.status, r.rating, r.updated_at, f.added_at, wl.added_at
FROM shows sh
LEFT JOIN user_show_states st
       ON st.user_id = ? AND st.show_id = sh.id
LEFT JOIN user_video_ratings r
       ON r.user_id = ? AND r.target_type = 'show' AND r.target_id = sh.id
LEFT JOIN user_video_favorites f
       ON f.user_id = ? AND f.target_type = 'show' AND f.target_id = sh.id
LEFT JOIN user_video_watchlist wl
       ON wl.user_id = ? AND wl.target_type = 'show' AND wl.target_id = sh.id
WHERE st.status IS NOT NULL OR r.rating IS NOT NULL
   OR f.added_at IS NOT NULL OR wl.added_at IS NOT NULL`
	rows, err := d.Read(ctx, q, userID, userID, userID, userID, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []forYouSeed
	for rows.Next() {
		s := forYouSeed{Kind: "show"}
		var lastWatch, status, ratedAt, favAt, wlAt sql.NullString
		var rating sql.NullInt64
		if err := rows.Scan(&s.TMDBID, &s.Title, &s.MetadataJSON, &lastWatch, &status, &rating, &ratedAt, &favAt, &wlAt); err != nil {
			return nil, err
		}
		s.LastWatch, s.RatedAt, s.FavoritedAt, s.WatchlistAt = lastWatch.String, ratedAt.String, favAt.String, wlAt.String
		s.Rating = int(rating.Int64)
		s.Dropped = status.String == "dropped"
		// A non-dropped state row IS "at least one episode watched" (D-010).
		s.InHistory = status.Valid && !s.Dropped
		out = append(out, s)
	}
	return out, rows.Err()
}
