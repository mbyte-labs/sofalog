package lists

import (
	"context"
	"math"

	"mbyte.ro/sofalog/db"
)

// customListFilter is one page of a custom list (D-048). The order is the
// list's own, read off its row by the service — never a query parameter.
type customListFilter struct {
	UserID  int64
	ListID  int64
	OrderBy string // title | rating | added | custom
	Desc    bool
	Type    string // all | movie | show
	Limit   int
	Offset  int
}

// listCustomListTargets returns one ordered page of a custom list, movies and
// shows interleaved. It is listWatchlistTargets over the items table, and the
// rules documented there hold here: the guarded LEFT JOINs, the dangling-row
// guard BEFORE LIMIT, compile-time ORDER BY constants ending in the
// (target_type, target_id) pair, LOWER() for the engines' collations,
// `(x IS NULL)` for nulls-last, and the LIMIT sentinel.
//
// Two orders are this table's own:
//
//   - rating is THIS user's rating of the title. The join to user_video_ratings
//     carries the user and the whole target pair and cannot fan out: that
//     table holds one row per (user, target). Unrated titles come last in both
//     directions — `(r.rating IS NULL)` is never reversed — and equal ratings
//     fall back to the title, ascending, so a list of eights is still readable.
//   - custom is the stored position, with added_at breaking a tie: a linked
//     device sends the position it gave an item, and two may agree.
func listCustomListTargets(ctx context.Context, d *db.DB, f customListFilter) ([]watchlistTarget, error) {
	const base = `
SELECT li.target_type, li.target_id, li.added_at
FROM user_video_list_items li
LEFT JOIN movies m ON li.target_type = 'movie' AND m.id = li.target_id
LEFT JOIN shows sh ON li.target_type = 'show'  AND sh.id = li.target_id
LEFT JOIN user_video_ratings r
       ON r.user_id = li.user_id AND r.target_type = li.target_type AND r.target_id = li.target_id
WHERE li.user_id = ? AND li.list_id = ? AND (m.id IS NOT NULL OR sh.id IS NOT NULL)`
	const oneType = `
  AND li.target_type = ?`

	const (
		title = `LOWER(COALESCE(m.title, sh.title))`

		addedAsc = `
ORDER BY li.added_at, li.target_type, li.target_id`
		addedDesc = `
ORDER BY li.added_at DESC, li.target_type DESC, li.target_id DESC`
		titleAsc = `
ORDER BY ` + title + `, li.target_type, li.target_id`
		titleDesc = `
ORDER BY ` + title + ` DESC, li.target_type DESC, li.target_id DESC`
		ratingAsc = `
ORDER BY (r.rating IS NULL), r.rating, ` + title + `, li.target_type, li.target_id`
		ratingDesc = `
ORDER BY (r.rating IS NULL), r.rating DESC, ` + title + `, li.target_type, li.target_id`
		customAsc = `
ORDER BY li.position, li.added_at, li.target_type, li.target_id`
		customDesc = `
ORDER BY li.position DESC, li.added_at DESC, li.target_type DESC, li.target_id DESC`
	)
	const page = `
LIMIT ? OFFSET ?`

	q := base
	args := []any{f.UserID, f.ListID}
	if f.Type == "movie" || f.Type == "show" {
		q += oneType
		args = append(args, f.Type)
	}

	switch {
	case f.OrderBy == "title" && f.Desc:
		q += titleDesc
	case f.OrderBy == "title":
		q += titleAsc
	case f.OrderBy == "rating" && f.Desc:
		q += ratingDesc
	case f.OrderBy == "rating":
		q += ratingAsc
	case f.OrderBy == "custom" && f.Desc:
		q += customDesc
	case f.OrderBy == "custom":
		q += customAsc
	case f.Desc:
		q += addedDesc
	default:
		q += addedAsc
	}

	limit := int64(f.Limit)
	if f.Limit <= 0 {
		limit = math.MaxInt64
	}
	q += page
	args = append(args, limit, f.Offset)

	rows, err := d.Read(ctx, q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var out []watchlistTarget
	for rows.Next() {
		var t watchlistTarget
		if err := rows.Scan(&t.TargetType, &t.TargetID, &t.AddedAt); err != nil {
			return nil, err
		}
		out = append(out, t)
	}
	return out, rows.Err()
}

// customListCount is one (list, kind) cell: how many titles of one kind a
// custom list holds.
type customListCount struct {
	ListID     int64
	TargetType string // movie | show
	N          int
}

// countCustomListTargets counts every custom list of this user per kind, in
// one round trip, under the list query's own guard — a target_id pointing at
// no catalog row is not an item, so a count agrees with its page. A list or a
// kind with no rows is absent from the result.
func countCustomListTargets(ctx context.Context, d *db.DB, userID int64) ([]customListCount, error) {
	const q = `
SELECT li.list_id, li.target_type, COUNT(*)
FROM user_video_list_items li
LEFT JOIN movies m ON li.target_type = 'movie' AND m.id = li.target_id
LEFT JOIN shows sh ON li.target_type = 'show'  AND sh.id = li.target_id
WHERE li.user_id = ? AND (m.id IS NOT NULL OR sh.id IS NOT NULL)
GROUP BY li.list_id, li.target_type`
	rows, err := d.Read(ctx, q, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var out []customListCount
	for rows.Next() {
		var c customListCount
		if err := rows.Scan(&c.ListID, &c.TargetType, &c.N); err != nil {
			return nil, err
		}
		out = append(out, c)
	}
	return out, rows.Err()
}

// customListsHolding returns the ids of this user's lists that hold the
// target — what the "add to list" dialog ticks.
func customListsHolding(ctx context.Context, d *db.DB, userID int64, targetType string, targetID int64) (map[int64]bool, error) {
	const q = `
SELECT list_id FROM user_video_list_items
WHERE user_id = ? AND target_type = ? AND target_id = ?`
	rows, err := d.Read(ctx, q, userID, targetType, targetID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	out := map[int64]bool{}
	for rows.Next() {
		var id int64
		if err := rows.Scan(&id); err != nil {
			return nil, err
		}
		out[id] = true
	}
	return out, rows.Err()
}
