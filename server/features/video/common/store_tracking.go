package common

import (
	"context"
	"database/sql"
	"errors"

	"mbyte.ro/sofalog/db"
)

// InsertWatch records a watch unconditionally — the deliberate log of one
// viewing at one instant, which is what makes rewatch history first-class
// (D-009). No NOT EXISTS guard, because a repeat here is the point, not a
// double-submit: the caller reaches this instead of insertWatchIfNever only
// when the user named the instant, and the SPA disables its confirm while the
// write is in flight.
//
// at is already normalised to RFC3339 UTC by the service; this never invents a
// timestamp of its own.
func InsertWatch(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64, at, watchType string) error {
	const q = `
INSERT INTO user_watch_history (user_id, target_type, target_id, watched_at, watch_type)
VALUES (?, ?, ?, ?, ?)`
	_, err := tx.Exec(ctx, q, userID, targetType, targetID, at, watchType)
	return err
}

// InsertWatchlist adds the target to the user's watchlist; adding it again is
// a no-op reported as created=false.
func InsertWatchlist(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64, at string) (bool, error) {
	const q = `
INSERT INTO user_video_watchlist (user_id, target_type, target_id, added_at)
VALUES (?, ?, ?, ?)
ON CONFLICT (user_id, target_type, target_id) DO NOTHING`
	res, err := tx.Exec(ctx, q, userID, targetType, targetID, at)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n == 1, err
}

// DeleteWatchlist removes the target from the user's watchlist. Removing an
// absent row is a no-op, not an error — the operation is idempotent.
func DeleteWatchlist(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64) error {
	const q = `
DELETE FROM user_video_watchlist
WHERE user_id = ? AND target_type = ? AND target_id = ?`
	_, err := tx.Exec(ctx, q, userID, targetType, targetID)
	return err
}

// DeleteWatchByID removes ONE row from the watch log and reports what it
// pointed at, so the caller can recompute the right status. Unlike the
// watchlist and rating deletes this one is not idempotent: it addresses a
// specific row rather than a set, and found=false is the caller's 404.
//
// Scoped by user_id as well as id, and not for tidiness: user_watch_history.id
// is a global sequence, so without it one user could delete another's row.
//
// RETURNING gets the existence check and the recompute key in one statement,
// inside the caller's transaction. It runs on both engines and is already used
// by the catalog upserts.
func DeleteWatchByID(ctx context.Context, tx db.Tx, userID, watchID int64) (targetType string, targetID int64, found bool, err error) {
	const q = `
DELETE FROM user_watch_history
WHERE id = ? AND user_id = ?
RETURNING target_type, target_id`
	err = tx.QueryRow(ctx, q, watchID, userID).Scan(&targetType, &targetID)
	if errors.Is(err, sql.ErrNoRows) {
		return "", 0, false, nil
	}
	if err != nil {
		return "", 0, false, err
	}
	return targetType, targetID, true, nil
}
