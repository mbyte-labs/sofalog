package common

import (
	"context"
	"database/sql"
	"errors"
	"fmt"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/httpx"
)

// Custom lists (D-048): the two tables' shared reads and writes. They live
// here because three features touch them — lists (the web's routes),
// devicesync (the snapshot, and the batch's lookup by uid) and restore (the
// backup-file importer). Every statement carries user_id, and target_type
// beside every target_id (D-013).

// CustomListRow is one row of user_video_lists.
type CustomListRow struct {
	ID          int64
	UserID      int64
	UID         string // the id a linked device knows the list by
	Name        string
	Description string
	OrderBy     string // title | rating | added | custom
	OrderDir    string // asc | desc
	CreatedAt   string
	UpdatedAt   string
}

const customListColumns = `id, user_id, uid, name, description, order_by, order_dir, created_at, updated_at`

func scanCustomList(row interface{ Scan(...any) error }) (CustomListRow, error) {
	var l CustomListRow
	err := row.Scan(&l.ID, &l.UserID, &l.UID, &l.Name, &l.Description, &l.OrderBy, &l.OrderDir, &l.CreatedAt, &l.UpdatedAt)
	if errors.Is(err, sql.ErrNoRows) {
		return CustomListRow{}, fmt.Errorf("%w: no such list", httpx.ErrNotFound)
	}
	return l, err
}

// GetCustomList returns one of this user's lists by its local id. Another
// user's list is not found, never forbidden: its existence is not theirs to
// learn.
func GetCustomList(ctx context.Context, d *db.DB, userID, listID int64) (CustomListRow, error) {
	const q = `SELECT ` + customListColumns + ` FROM user_video_lists WHERE user_id = ? AND id = ?`
	return scanCustomList(d.ReadRow(ctx, q, userID, listID))
}

// GetCustomListTx is GetCustomList inside a write transaction, for a write
// that must see the row it is about to change.
func GetCustomListTx(ctx context.Context, tx db.Tx, userID, listID int64) (CustomListRow, error) {
	const q = `SELECT ` + customListColumns + ` FROM user_video_lists WHERE user_id = ? AND id = ?`
	return scanCustomList(tx.QueryRow(ctx, q, userID, listID))
}

// GetCustomListByUID returns one of this user's lists by the id a linked
// device knows it by.
func GetCustomListByUID(ctx context.Context, d *db.DB, userID int64, uid string) (CustomListRow, error) {
	const q = `SELECT ` + customListColumns + ` FROM user_video_lists WHERE user_id = ? AND uid = ?`
	return scanCustomList(d.ReadRow(ctx, q, userID, uid))
}

// GetCustomListByUIDTx is GetCustomListByUID inside a transaction.
func GetCustomListByUIDTx(ctx context.Context, tx db.Tx, userID int64, uid string) (CustomListRow, error) {
	const q = `SELECT ` + customListColumns + ` FROM user_video_lists WHERE user_id = ? AND uid = ?`
	return scanCustomList(tx.QueryRow(ctx, q, userID, uid))
}

// ListCustomLists returns every list of this user, oldest first — the order
// the Lists page, the snapshot and the backup file all show them in. The uid
// is the tie-break because it is what both sides of the linked protocol hold.
func ListCustomLists(ctx context.Context, d *db.DB, userID int64) ([]CustomListRow, error) {
	const q = `SELECT ` + customListColumns + ` FROM user_video_lists WHERE user_id = ? ORDER BY created_at, uid`
	rows, err := d.Read(ctx, q, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var out []CustomListRow
	for rows.Next() {
		l, err := scanCustomList(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, l)
	}
	return out, rows.Err()
}

// InsertCustomList creates a list and returns its row. A uid this user already
// holds is reported as created=false with the existing row — the same list
// arriving twice from a device is one list.
func InsertCustomList(ctx context.Context, tx db.Tx, l CustomListRow) (CustomListRow, bool, error) {
	const q = `
INSERT INTO user_video_lists (user_id, uid, name, description, order_by, order_dir, created_at, updated_at)
VALUES (?, ?, ?, ?, ?, ?, ?, ?)
ON CONFLICT (user_id, uid) DO NOTHING`
	res, err := tx.Exec(ctx, q, l.UserID, l.UID, l.Name, l.Description, l.OrderBy, l.OrderDir, l.CreatedAt, l.UpdatedAt)
	if err != nil {
		return CustomListRow{}, false, err
	}
	n, err := res.RowsAffected()
	if err != nil {
		return CustomListRow{}, false, err
	}
	row, err := GetCustomListByUIDTx(ctx, tx, l.UserID, l.UID)
	return row, n == 1, err
}

// UpdateCustomList rewrites a list's name, description and order. It reports
// whether the list exists.
func UpdateCustomList(ctx context.Context, tx db.Tx, userID, listID int64, name, description, orderBy, orderDir, now string) (bool, error) {
	const q = `
UPDATE user_video_lists
SET name = ?, description = ?, order_by = ?, order_dir = ?, updated_at = ?
WHERE user_id = ? AND id = ?`
	res, err := tx.Exec(ctx, q, name, description, orderBy, orderDir, now, userID, listID)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n == 1, err
}

// DeleteCustomList removes a list and its items, and reports whether the list
// existed. The items go first and by name rather than through the cascade, so
// the delete reads the same on both engines.
func DeleteCustomList(ctx context.Context, tx db.Tx, userID, listID int64) (bool, error) {
	if _, err := tx.Exec(ctx, `DELETE FROM user_video_list_items WHERE user_id = ? AND list_id = ?`, userID, listID); err != nil {
		return false, err
	}
	res, err := tx.Exec(ctx, `DELETE FROM user_video_lists WHERE user_id = ? AND id = ?`, userID, listID)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n == 1, err
}

// InsertCustomListItem puts a title on a list; adding it again is a no-op
// reported as created=false. position nil means "last": one more than the
// highest position the list holds, 1 on an empty list. A linked device sends
// the position it gave the item, which is stored as sent.
func InsertCustomListItem(ctx context.Context, tx db.Tx, userID, listID int64, targetType string, targetID int64, at string, position *int) (bool, error) {
	pos := 0
	if position != nil {
		pos = *position
	} else {
		const next = `SELECT COALESCE(MAX(position), 0) + 1 FROM user_video_list_items WHERE user_id = ? AND list_id = ?`
		if err := tx.QueryRow(ctx, next, userID, listID).Scan(&pos); err != nil {
			return false, err
		}
	}
	const q = `
INSERT INTO user_video_list_items (list_id, user_id, target_type, target_id, added_at, position)
VALUES (?, ?, ?, ?, ?, ?)
ON CONFLICT (list_id, target_type, target_id) DO NOTHING`
	res, err := tx.Exec(ctx, q, listID, userID, targetType, targetID, at, pos)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n == 1, err
}

// DeleteCustomListItem takes a title off a list. Removing an absent row is a
// no-op, reported as false.
func DeleteCustomListItem(ctx context.Context, tx db.Tx, userID, listID int64, targetType string, targetID int64) (bool, error) {
	const q = `
DELETE FROM user_video_list_items
WHERE user_id = ? AND list_id = ? AND target_type = ? AND target_id = ?`
	res, err := tx.Exec(ctx, q, userID, listID, targetType, targetID)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n == 1, err
}

// CustomListItemRef names one item of a list by its local target: the pair, as
// always (D-013).
type CustomListItemRef struct {
	TargetType string `json:"target_type"` // movie | show
	TargetID   int64  `json:"target_id"`
}

// ReorderCustomListItems gives the named items the positions 1..n in the order
// given, and every other item of the list n plus its old position — so the
// unnamed keep their relative order after the named. A linked device computes
// the same numbers from the same rule without knowing the server's rows
// (D-048). A named item that is not on the list is passed over, and still
// takes its number: the gap changes no order.
func ReorderCustomListItems(ctx context.Context, tx db.Tx, userID, listID int64, items []CustomListItemRef) error {
	n := len(items)
	const shift = `
UPDATE user_video_list_items SET position = position + ?
WHERE user_id = ? AND list_id = ?`
	if _, err := tx.Exec(ctx, shift, n, userID, listID); err != nil {
		return err
	}
	const place = `
UPDATE user_video_list_items SET position = ?
WHERE user_id = ? AND list_id = ? AND target_type = ? AND target_id = ?`
	for i, it := range items {
		if _, err := tx.Exec(ctx, place, i+1, userID, listID, it.TargetType, it.TargetID); err != nil {
			return err
		}
	}
	return nil
}
