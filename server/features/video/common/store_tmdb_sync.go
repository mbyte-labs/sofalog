package common

import (
	"context"
	"database/sql"
	"errors"

	"mbyte.ro/sofalog/db"
)

// The three things the outbox mirrors, each queued by every local write once
// the user is linked: a rating, a watchlist entry, or a favorite (D-030).
const (
	SyncKindRating    = "rating"
	SyncKindWatchlist = "watchlist"
	SyncKindFavorite  = "favorite"
)

// EnqueueTMDBSync queues one change for the push. The link check AND the
// kind's switch are IN the statement — an unlinked or broken user, or one who
// turned that kind off (D-036), writes nothing even if the caller forgot to
// ask — and a pending row for the same (kind, target) is replaced: the outbox
// holds the current intent, not a history. rating is nil except for a rating
// 'set'.
func EnqueueTMDBSync(ctx context.Context, tx db.Tx, userID int64, kind, targetType string, targetID int64, op string, rating *int, now string) error {
	const q = `
INSERT INTO user_tmdb_sync
    (user_id, kind, target_type, target_id, op, rating, attempts, next_retry_at, last_error, created_at, updated_at)
SELECT ?, ?, ?, ?, ?, ?, 0, NULL, NULL, ?, ?
WHERE EXISTS (
    SELECT 1 FROM user_tmdb_accounts
    WHERE user_id = ? AND broken_at IS NULL
      AND ((? = 'rating'    AND sync_ratings   = 1)
        OR (? = 'watchlist' AND sync_watchlist = 1)
        OR (? = 'favorite'  AND sync_favorites = 1)))
ON CONFLICT (user_id, kind, target_type, target_id) DO UPDATE SET
    op            = excluded.op,
    rating        = excluded.rating,
    attempts      = 0,
    next_retry_at = NULL,
    last_error    = NULL,
    updated_at    = excluded.updated_at`
	_, err := tx.Exec(ctx, q, userID, kind, targetType, targetID, op, rating, now, now, userID, kind, kind, kind)
	return err
}

// getTMDBLinkState reads the public columns of one user's link. The session id
// is deliberately not selected: what this returns is allowed to leave the
// server, and a column that was never read cannot be sent by mistake. No row
// is the zero value — "not linked" is an answer, not an error.
func getTMDBLinkState(ctx context.Context, d *db.DB, userID int64) (TMDBLinkState, error) {
	const q = `
SELECT tmdb_username, linked_at, broken_at, setup_done, sync_ratings, sync_watchlist, sync_favorites
FROM user_tmdb_accounts
WHERE user_id = ?`
	var username, linkedAt string
	var brokenAt sql.NullString
	var setupDone, ratings, watchlist, favorites int
	err := d.ReadRow(ctx, q, userID).Scan(&username, &linkedAt, &brokenAt, &setupDone, &ratings, &watchlist, &favorites)
	if errors.Is(err, sql.ErrNoRows) {
		return TMDBLinkState{}, nil
	}
	if err != nil {
		return TMDBLinkState{}, err
	}
	return TMDBLinkState{
		Linked:    true,
		Broken:    brokenAt.Valid,
		Username:  &username,
		LinkedAt:  &linkedAt,
		SetupDone: setupDone == 1,
		Sync:      TMDBSyncKinds{Ratings: ratings == 1, Watchlist: watchlist == 1, Favorites: favorites == 1},
	}, nil
}
