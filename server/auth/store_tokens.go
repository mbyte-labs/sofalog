package auth

import (
	"context"
	"database/sql"
	"errors"
	"fmt"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/httpx"
)

// tokenRow is one api_tokens row as the service projects it. The hash never
// leaves the store: nothing reads it back, it is only ever matched.
type tokenRow struct {
	ID         int64
	Name       string
	CreatedAt  string
	LastUsedAt sql.NullString
}

func insertAPIToken(ctx context.Context, tx db.Tx, userID int64, name, tokenHash, createdAt string) (int64, error) {
	const q = `
INSERT INTO api_tokens (user_id, name, token_hash, created_at)
VALUES (?, ?, ?, ?)
RETURNING id`
	var id int64
	err := tx.QueryRow(ctx, q, userID, name, tokenHash, createdAt).Scan(&id)
	return id, err
}

// countActiveAPITokens counts the user's unrevoked tokens. It runs inside the
// mint's transaction so the cap and the insert see the same rows.
func countActiveAPITokens(ctx context.Context, tx db.Tx, userID int64) (int, error) {
	const q = `SELECT COUNT(*) FROM api_tokens WHERE user_id = ? AND revoked_at IS NULL`
	var n int
	err := tx.QueryRow(ctx, q, userID).Scan(&n)
	return n, err
}

// listAPITokens returns the user's unrevoked tokens, newest first. The id
// breaks a same-second tie so the order is total.
func listAPITokens(ctx context.Context, d *db.DB, userID int64) ([]tokenRow, error) {
	const q = `
SELECT id, name, created_at, last_used_at
FROM api_tokens
WHERE user_id = ? AND revoked_at IS NULL
ORDER BY created_at DESC, id DESC`
	rows, err := d.Read(ctx, q, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []tokenRow
	for rows.Next() {
		var t tokenRow
		if err := rows.Scan(&t.ID, &t.Name, &t.CreatedAt, &t.LastUsedAt); err != nil {
			return nil, err
		}
		out = append(out, t)
	}
	return out, rows.Err()
}

// revokeAPIToken stamps revoked_at on one of the user's live tokens. The
// user_id predicate is the ownership check — api_tokens.id is a global
// sequence — and a token that is unknown, someone else's or already revoked
// is the same ErrNotFound.
func revokeAPIToken(ctx context.Context, tx db.Tx, userID, tokenID int64, now string) error {
	const q = `
UPDATE api_tokens SET revoked_at = ?
WHERE id = ? AND user_id = ? AND revoked_at IS NULL`
	res, err := tx.Exec(ctx, q, now, tokenID, userID)
	if err != nil {
		return err
	}
	n, err := res.RowsAffected()
	if err != nil {
		return err
	}
	if n == 0 {
		return fmt.Errorf("%w: no such token", httpx.ErrNotFound)
	}
	return nil
}

// getAPITokenUser resolves a live token hash to its user. Revocation is part
// of the predicate: a revoked row is indistinguishable from a missing one.
func getAPITokenUser(ctx context.Context, d *db.DB, tokenHash string) (User, int64, sql.NullString, error) {
	const q = `
SELECT u.id, u.email, u.display_name, u.is_admin, u.match_watchlist, u.timezone, u.clock_24h, t.id, t.last_used_at
FROM api_tokens t
JOIN users u ON u.id = t.user_id
WHERE t.token_hash = ? AND t.revoked_at IS NULL`
	var u User
	var tokenID int64
	var displayName, timezone, lastUsedAt sql.NullString
	err := d.ReadRow(ctx, q, tokenHash).Scan(&u.ID, &u.Email, &displayName, &u.IsAdmin,
		&u.MatchWatchlist, &timezone, &u.Clock24h, &tokenID, &lastUsedAt)
	u.DisplayName = displayName.String
	u.Timezone = nullableString(timezone)
	if errors.Is(err, sql.ErrNoRows) {
		return User{}, 0, sql.NullString{}, fmt.Errorf("%w: no valid token", httpx.ErrUnauthorized)
	}
	return u, tokenID, lastUsedAt, err
}

// touchAPIToken records a use. The revoked_at guard keeps a token revoked
// between the read and this write from being stamped after the fact.
func touchAPIToken(ctx context.Context, tx db.Tx, tokenID int64, now string) error {
	const q = `UPDATE api_tokens SET last_used_at = ? WHERE id = ? AND revoked_at IS NULL`
	_, err := tx.Exec(ctx, q, now, tokenID)
	return err
}
