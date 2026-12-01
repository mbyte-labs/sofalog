package common

import (
	"context"
	"database/sql"
	"errors"

	"mbyte.ro/sofalog/db"
)

// The two outcomes user_sync_commands holds (D-040). "applied" covers a command
// that ran and changed nothing: replayed, both are answered "already applied".
const (
	SyncCommandApplied = "applied"
	SyncCommandRefused = "refused"
)

// SyncCommandRecord is what the server remembers of a settled command.
type SyncCommandRecord struct {
	Outcome string
	Reason  string
	Message string
}

// RecordSyncCommand writes a command's outcome, once. It reports whether the
// row was written: false means the id was already settled — by an earlier
// batch, or by the same batch arriving twice at once — and the caller must
// then undo whatever it did in this transaction, because the command has
// already had its effect.
//
// Runs in the caller's transaction on purpose: the id and the command's effect
// are written together or not at all.
func RecordSyncCommand(ctx context.Context, tx db.Tx, userID int64, commandID, outcome, reason, message, now string) (bool, error) {
	const q = `
INSERT INTO user_sync_commands (user_id, command_id, outcome, reason, message, recorded_at)
VALUES (?, ?, ?, ?, ?, ?)
ON CONFLICT (user_id, command_id) DO NOTHING`
	res, err := tx.Exec(ctx, q, userID, commandID, outcome, nullIfEmpty(reason), nullIfEmpty(message), now)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n == 1, err
}

// GetSyncCommand reads one settled command of this user's. found=false is the
// ordinary case: a command seen for the first time.
func GetSyncCommand(ctx context.Context, d *db.DB, userID int64, commandID string) (rec SyncCommandRecord, found bool, err error) {
	const q = `
SELECT outcome, reason, message
FROM user_sync_commands
WHERE user_id = ? AND command_id = ?`
	var reason, message sql.NullString
	err = d.ReadRow(ctx, q, userID, commandID).Scan(&rec.Outcome, &reason, &message)
	if errors.Is(err, sql.ErrNoRows) {
		return SyncCommandRecord{}, false, nil
	}
	if err != nil {
		return SyncCommandRecord{}, false, err
	}
	rec.Reason, rec.Message = reason.String, message.String
	return rec, true, nil
}

// PruneSyncCommands deletes every user's settled commands recorded before the
// cutoff, and reports how many went. Not scoped to a user: it is the hourly
// tick's housekeeping, and it returns nothing about anyone's rows.
func PruneSyncCommands(ctx context.Context, tx db.Tx, before string) (int64, error) {
	const q = `DELETE FROM user_sync_commands WHERE recorded_at < ?`
	res, err := tx.Exec(ctx, q, before)
	if err != nil {
		return 0, err
	}
	return res.RowsAffected()
}

func nullIfEmpty(s string) any {
	if s == "" {
		return nil
	}
	return s
}
