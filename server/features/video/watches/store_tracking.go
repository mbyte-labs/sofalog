package watches

import (
	"context"

	"mbyte.ro/sofalog/db"
)

// insertWatchIfNever records a watch only if this user has never watched the
// target. user_watch_history has NO unique constraint (a rewatch is a
// legitimate new row, D-009), so idempotency lives here: a double-submit or
// optimistic retry inserts nothing and reports created=false. Logging a
// deliberate rewatch is InsertWatch below, which always inserts.
func insertWatchIfNever(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64, at, watchType string) (bool, error) {
	const q = `
INSERT INTO user_watch_history (user_id, target_type, target_id, watched_at, watch_type)
SELECT ?, ?, ?, ?, ?
WHERE NOT EXISTS (
    SELECT 1 FROM user_watch_history
    WHERE user_id = ? AND target_type = ? AND target_id = ?)`
	res, err := tx.Exec(ctx, q, userID, targetType, targetID, at, watchType,
		userID, targetType, targetID)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n == 1, err
}

// deleteOneWatchAt removes ONE of this user's watches of a target at one
// instant, and reports whether a row went. It is the delete a linked device
// asks for (D-040): it cannot name a row id, only what the row says. When
// several rows match — the same target logged twice at one instant — they are
// indistinguishable, and the lowest id is as good as any.
//
// The inner SELECT picks the row and carries the whole scope; the outer
// user_id repeats it so no reading of this statement reaches another user's
// row.
func deleteOneWatchAt(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64, at string) (bool, error) {
	const q = `
DELETE FROM user_watch_history
WHERE user_id = ? AND id = (
    SELECT MIN(id) FROM user_watch_history
    WHERE user_id = ? AND target_type = ? AND target_id = ? AND watched_at = ?)`
	res, err := tx.Exec(ctx, q, userID, userID, targetType, targetID, at)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n == 1, err
}
