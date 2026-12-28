package restore

import (
	"context"
	"database/sql"
	"errors"

	"mbyte.ro/sofalog/db"
)

// What the backup-file importer reads before it writes (D-040). Its replace is
// a DIFF — the title's stored rows against the file's — so that a file the
// server already agrees with writes nothing at all. Every read here takes the
// write transaction: the rows it decides from are the rows it then changes.
//
// All of them carry user_id, and target_type beside every polymorphic id
// (D-013): movie 5 and episode 5 both exist. Each collects its rows before
// returning, because the transaction's one connection cannot run the next
// statement while a result set is still open.

// watchRow is one row of the log: its id, which is what the removal of a
// surplus watch addresses, and the pair the diff compares.
type watchRow struct {
	id       int64
	targetID int64
	at       string
}

func scanWatchRows(rows *sql.Rows) ([]watchRow, error) {
	defer rows.Close()
	var out []watchRow
	for rows.Next() {
		var w watchRow
		if err := rows.Scan(&w.id, &w.targetID, &w.at); err != nil {
			return nil, err
		}
		out = append(out, w)
	}
	return out, rows.Err()
}

// movieWatchRows is this user's log for one movie, oldest row first.
func movieWatchRows(ctx context.Context, tx db.Tx, userID, movieID int64) ([]watchRow, error) {
	const q = `
SELECT id, target_id, watched_at
FROM user_watch_history
WHERE user_id = ? AND target_type = 'movie' AND target_id = ?
ORDER BY id`
	rows, err := tx.Query(ctx, q, userID, movieID)
	if err != nil {
		return nil, err
	}
	return scanWatchRows(rows)
}

// showWatchRows is this user's episode log across one whole show — every
// season, Specials included, the set deleteShowEpisodeWatches clears. The log
// is the driving table and episodes is joined on its primary key, so no row is
// counted twice.
func showWatchRows(ctx context.Context, tx db.Tx, userID, showID int64) ([]watchRow, error) {
	const q = `
SELECT wh.id, wh.target_id, wh.watched_at
FROM user_watch_history wh
JOIN episodes e ON e.id = wh.target_id
WHERE wh.user_id = ? AND wh.target_type = 'episode' AND e.show_id = ?
ORDER BY wh.id`
	rows, err := tx.Query(ctx, q, userID, showID)
	if err != nil {
		return nil, err
	}
	return scanWatchRows(rows)
}

// storedRating is a rating as the server holds it: the value decides whether
// TMDB hears about a change, the instant whether the row is rewritten at all.
type storedRating struct {
	value int
	at    string
}

// ratingRow is this user's rating of one target, or nil when there is none.
func ratingRow(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64) (*storedRating, error) {
	const q = `
SELECT rating, updated_at
FROM user_video_ratings
WHERE user_id = ? AND target_type = ? AND target_id = ?`
	var r storedRating
	err := tx.QueryRow(ctx, q, userID, targetType, targetID).Scan(&r.value, &r.at)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	return &r, nil
}

// showEpisodeRatingRows maps every episode of one show this user has rated to
// that rating, keyed by the episode's local id.
func showEpisodeRatingRows(ctx context.Context, tx db.Tx, userID, showID int64) (map[int64]storedRating, error) {
	const q = `
SELECT r.target_id, r.rating, r.updated_at
FROM user_video_ratings r
JOIN episodes e ON e.id = r.target_id
WHERE r.user_id = ? AND r.target_type = 'episode' AND e.show_id = ?`
	rows, err := tx.Query(ctx, q, userID, showID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	out := map[int64]storedRating{}
	for rows.Next() {
		var id int64
		var r storedRating
		if err := rows.Scan(&id, &r.value, &r.at); err != nil {
			return nil, err
		}
		out[id] = r
	}
	return out, rows.Err()
}

func scanAddedAt(row *sql.Row) (*string, error) {
	var at string
	err := row.Scan(&at)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	return &at, nil
}

// watchlistAddedAt is when this user listed the target, or nil when it is not
// on the watchlist.
func watchlistAddedAt(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64) (*string, error) {
	const q = `
SELECT added_at
FROM user_video_watchlist
WHERE user_id = ? AND target_type = ? AND target_id = ?`
	return scanAddedAt(tx.QueryRow(ctx, q, userID, targetType, targetID))
}

// favoriteAddedAt is watchlistAddedAt for the favorites axis.
func favoriteAddedAt(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64) (*string, error) {
	const q = `
SELECT added_at
FROM user_video_favorites
WHERE user_id = ? AND target_type = ? AND target_id = ?`
	return scanAddedAt(tx.QueryRow(ctx, q, userID, targetType, targetID))
}

// copyRow is one owned copy: which target (a movie, or one season), on which
// kind, since when.
// heldListItem is one place a title holds on a custom list (D-048), with the
// list's local id for the write and its uid for the match against the file.
type heldListItem struct {
	listID   int64
	uid      string
	at       string
	position int
}

// titleListItems returns the custom lists this title is on, for this user.
func titleListItems(ctx context.Context, tx db.Tx, userID int64, targetType string, targetID int64) ([]heldListItem, error) {
	const q = `
SELECT li.list_id, l.uid, li.added_at, li.position
FROM user_video_list_items li
JOIN user_video_lists l ON l.id = li.list_id
WHERE li.user_id = ? AND li.target_type = ? AND li.target_id = ?`
	rows, err := tx.Query(ctx, q, userID, targetType, targetID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var out []heldListItem
	for rows.Next() {
		var h heldListItem
		if err := rows.Scan(&h.listID, &h.uid, &h.at, &h.position); err != nil {
			return nil, err
		}
		out = append(out, h)
	}
	return out, rows.Err()
}

// customListIDs maps the uid of each of this user's custom lists to its
// local id.
func customListIDs(ctx context.Context, tx db.Tx, userID int64) (map[string]int64, error) {
	rows, err := tx.Query(ctx, `SELECT uid, id FROM user_video_lists WHERE user_id = ?`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	out := map[string]int64{}
	for rows.Next() {
		var uid string
		var id int64
		if err := rows.Scan(&uid, &id); err != nil {
			return nil, err
		}
		out[uid] = id
	}
	return out, rows.Err()
}

// setCustomListCreatedAt moves a list's creation date to the file's.
func setCustomListCreatedAt(ctx context.Context, tx db.Tx, userID, listID int64, at string) error {
	_, err := tx.Exec(ctx, `UPDATE user_video_lists SET created_at = ? WHERE user_id = ? AND id = ?`, at, userID, listID)
	return err
}

type copyRow struct {
	targetID int64
	kind     string
	at       string
}

func scanCopyRows(rows *sql.Rows) ([]copyRow, error) {
	defer rows.Close()
	var out []copyRow
	for rows.Next() {
		var c copyRow
		if err := rows.Scan(&c.targetID, &c.kind, &c.at); err != nil {
			return nil, err
		}
		out = append(out, c)
	}
	return out, rows.Err()
}

// movieCopyRows is every copy this user holds of one movie.
func movieCopyRows(ctx context.Context, tx db.Tx, userID, movieID int64) ([]copyRow, error) {
	const q = `
SELECT target_id, kind, added_at
FROM user_video_copies
WHERE user_id = ? AND target_type = 'movie' AND target_id = ?
ORDER BY kind`
	rows, err := tx.Query(ctx, q, userID, movieID)
	if err != nil {
		return nil, err
	}
	return scanCopyRows(rows)
}

// showSeasonCopyRows is every copy this user holds of any season of one show,
// Specials included — the importer speaks for the whole show, unlike the
// show-scope fan-out, which leaves season 0 to its own page.
func showSeasonCopyRows(ctx context.Context, tx db.Tx, userID, showID int64) ([]copyRow, error) {
	const q = `
SELECT c.target_id, c.kind, c.added_at
FROM user_video_copies c
JOIN seasons s ON s.id = c.target_id
WHERE c.user_id = ? AND c.target_type = 'season' AND s.show_id = ?
ORDER BY c.target_id, c.kind`
	rows, err := tx.Query(ctx, q, userID, showID)
	if err != nil {
		return nil, err
	}
	return scanCopyRows(rows)
}
