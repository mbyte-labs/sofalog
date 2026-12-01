package common

import (
	"context"
	"database/sql"
	"errors"
	"fmt"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/httpx"
	"mbyte.ro/sofalog/provider"
)

// episodeRow mirrors the episodes catalog table. Nullable columns are pointers.
// The addressing key is (ShowID, SeasonNumber, EpisodeNumber); the id is what
// user_watch_history and user_video_ratings target.
type episodeRow struct {
	ID            int64
	ShowID        int64
	SeasonNumber  int
	EpisodeNumber int
	Title         *string
	AirDate       *string
	RuntimeMin    *int
	Overview      *string
	StillPath     *string
	// TMDBID is TMDB's own episode id (D-040). Nil for a row written before
	// the column existed and not yet backfilled, and for an episode whose
	// season document names none.
	TMDBID *int64
}

const episodeColumns = `id, show_id, season_number, episode_number, title,
air_date, runtime_min, overview, still_path, tmdb_id`

func scanEpisode(row *sql.Row) (episodeRow, error) {
	var e episodeRow
	err := row.Scan(&e.ID, &e.ShowID, &e.SeasonNumber, &e.EpisodeNumber, &e.Title,
		&e.AirDate, &e.RuntimeMin, &e.Overview, &e.StillPath, &e.TMDBID)
	if errors.Is(err, sql.ErrNoRows) {
		return episodeRow{}, fmt.Errorf("%w: no such episode", httpx.ErrNotFound)
	}
	if err != nil {
		return episodeRow{}, err
	}
	return e, nil
}

func getEpisodeByID(ctx context.Context, d *db.DB, id int64) (episodeRow, error) {
	const q = `SELECT ` + episodeColumns + ` FROM episodes WHERE id = ?`
	return scanEpisode(d.ReadRow(ctx, q, id))
}

// ShowIDForEpisode resolves an episode's owning show inside the caller's
// transaction — getEpisodeByID runs on the read pool and so cannot see writes
// the open transaction has not committed. Deleting a watch needs this to know
// which show to recompute.
func ShowIDForEpisode(ctx context.Context, tx db.Tx, episodeID int64) (int64, error) {
	const q = `SELECT show_id FROM episodes WHERE id = ?`
	var showID int64
	err := tx.QueryRow(ctx, q, episodeID).Scan(&showID)
	return showID, err
}

// GetEpisodeByShowKey resolves the addressing form the episode details page
// actually holds: the show's local id plus the two positional numbers.
func GetEpisodeByShowKey(ctx context.Context, d *db.DB, showID int64, season, episode int) (episodeRow, error) {
	const q = `SELECT ` + episodeColumns + ` FROM episodes
WHERE show_id = ? AND season_number = ? AND episode_number = ?`
	return scanEpisode(d.ReadRow(ctx, q, showID, season, episode))
}

// GetEpisodeByShowTMDBID resolves an episode by TMDB's own episode id within
// one show — the addressing form that survives a renumber (D-040). The show
// scope is not redundant: the column is deliberately not unique. The writer
// keeps an id on one row per show, so the ORDER BY only makes the answer
// deterministic if that ever fails to hold.
func GetEpisodeByShowTMDBID(ctx context.Context, d *db.DB, showID, tmdbID int64) (episodeRow, error) {
	const q = `SELECT ` + episodeColumns + ` FROM episodes
WHERE show_id = ? AND tmdb_id = ?
ORDER BY id
LIMIT 1`
	return scanEpisode(d.ReadRow(ctx, q, showID, tmdbID))
}

// EpisodeIDsBySeason maps one season's episode numbers to their local episode
// ids, so the season and episode views can render a mark control that addresses
// an episode by id. Joins shows on tmdb_id because that is the key those views
// already hold.
//
// An untracked show has no episodes rows and returns an EMPTY MAP, never an
// error — deliberately the same contract as SeasonIDsByShow, so an untracked
// view degrades to null ids rather than failing.
func EpisodeIDsBySeason(ctx context.Context, d *db.DB, showTMDBID int64, seasonNumber int) (map[int]int64, error) {
	const q = `
SELECT e.episode_number, e.id
FROM episodes e JOIN shows s ON s.id = e.show_id
WHERE s.tmdb_id = ? AND e.season_number = ?`
	rows, err := d.Read(ctx, q, showTMDBID, seasonNumber)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	ids := make(map[int]int64)
	for rows.Next() {
		var number int
		var id int64
		if err := rows.Scan(&number, &id); err != nil {
			return nil, err
		}
		ids[number] = id
	}
	return ids, rows.Err()
}

// WatchedEpisodeIDs maps one season's episode numbers to whether THIS user has
// ever watched them. Same empty-map-not-an-error contract as EpisodeIDsBySeason.
//
// EXISTS rather than a join: user_watch_history is many-per-target (D-009), so
// joining it would return one row per rewatch.
func WatchedEpisodeIDs(ctx context.Context, d *db.DB, userID, showTMDBID int64, seasonNumber int) (map[int]bool, error) {
	const q = `
SELECT e.episode_number
FROM episodes e JOIN shows s ON s.id = e.show_id
WHERE s.tmdb_id = ? AND e.season_number = ?
  AND EXISTS (SELECT 1 FROM user_watch_history wh
              WHERE wh.user_id = ? AND wh.target_type = 'episode' AND wh.target_id = e.id)`
	rows, err := d.Read(ctx, q, showTMDBID, seasonNumber, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	watched := make(map[int]bool)
	for rows.Next() {
		var number int
		if err := rows.Scan(&number); err != nil {
			return nil, err
		}
		watched[number] = true
	}
	return watched, rows.Err()
}

// RatedEpisodeIDs maps one season's episode numbers to THIS user's rating of
// them. Same empty-map-not-an-error contract as the two lookups above.
func RatedEpisodeIDs(ctx context.Context, d *db.DB, userID, showTMDBID int64, seasonNumber int) (map[int]int, error) {
	const q = `
SELECT e.episode_number, vr.rating
FROM episodes e
JOIN shows s ON s.id = e.show_id
JOIN user_video_ratings vr
  ON vr.target_type = 'episode' AND vr.target_id = e.id AND vr.user_id = ?
WHERE s.tmdb_id = ? AND e.season_number = ?`
	rows, err := d.Read(ctx, q, userID, showTMDBID, seasonNumber)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	ratings := make(map[int]int)
	for rows.Next() {
		var number, rating int
		if err := rows.Scan(&number, &rating); err != nil {
			return nil, err
		}
		ratings[number] = rating
	}
	return ratings, rows.Err()
}

// episodeStillPaths maps a show's (season, episode) pairs to their still paths,
// for the asset diff. Reading the columns rather than re-parsing every season's
// metadata_json matters: a twenty-season show is megabytes of JSON and a few
// hundred short rows.
func episodeStillPaths(ctx context.Context, d *db.DB, showID int64) (map[[2]int]string, error) {
	const q = `SELECT season_number, episode_number, still_path FROM episodes
WHERE show_id = ? AND still_path IS NOT NULL`
	rows, err := d.Read(ctx, q, showID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	stills := make(map[[2]int]string)
	for rows.Next() {
		var season, episode int
		var path string
		if err := rows.Scan(&season, &episode, &path); err != nil {
			return nil, err
		}
		stills[[2]int{season, episode}] = path
	}
	return stills, rows.Err()
}

// upsertEpisodes writes one season's episodes for a show, converging on a
// second materialise rather than duplicating.
//
// It deliberately NEVER DELETES an episode TMDB stopped listing. A delete would
// orphan user_watch_history rows — the column is polymorphic and has no foreign
// key — and would silently discard a user's marks on a provider blip. The
// accepted cost is that a phantom episode can hold a show at 'watching'. Real
// removal belongs to the D-008 sweep, which does its mirror deletes explicitly.
//
// tmdb_id follows the position, like every other column — but an id is first
// RELEASED from any other position of the show that holds it. TMDB renumbers
// (a two-parter split, specials moved), the old position's row may survive as
// a phantom, and without the release two rows would claim one id. The column
// is not unique, so this is what keeps "one row per id per show" true; a swap
// of two positions converges within the one pass. A body that names no id
// keeps the one the row has: an id never becomes unknown again.
func upsertEpisodes(ctx context.Context, tx db.Tx, showID int64, seasonNumber int, eps []provider.TMDBTVSeasonEpisode) error {
	const q = `
INSERT INTO episodes (show_id, season_number, episode_number, title, air_date,
                      runtime_min, overview, still_path, tmdb_id)
VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
ON CONFLICT (show_id, season_number, episode_number) DO UPDATE SET
    title       = excluded.title,
    air_date    = excluded.air_date,
    runtime_min = excluded.runtime_min,
    overview    = excluded.overview,
    still_path  = excluded.still_path,
    tmdb_id     = COALESCE(excluded.tmdb_id, episodes.tmdb_id)`
	const release = `
UPDATE episodes SET tmdb_id = NULL
WHERE show_id = ? AND tmdb_id = ?
  AND NOT (season_number = ? AND episode_number = ?)`
	for _, e := range eps {
		// 0 is "the body named no id", never an id.
		var tmdbID *int64
		if e.ID > 0 {
			id := e.ID
			tmdbID = &id
			if _, err := tx.Exec(ctx, release, showID, e.ID, seasonNumber, e.EpisodeNumber); err != nil {
				return err
			}
		}
		// TMDB sends 0 for an unknown runtime, which is not the same as a
		// zero-minute episode — the season DTO already treats it as absent.
		var runtime *int
		if e.Runtime > 0 {
			r := e.Runtime
			runtime = &r
		}
		if _, err := tx.Exec(ctx, q, showID, seasonNumber, e.EpisodeNumber,
			NilIfEmpty(e.Name), NilIfEmpty(e.AirDate), runtime,
			NilIfEmpty(e.Overview), NilIfEmpty(e.StillPath), tmdbID); err != nil {
			return err
		}
	}
	return nil
}

// historyEpisodeRow is one episode joined to its show, plus the season poster
// the feed prefers — everything a history entry needs in one round trip.
type historyEpisodeRow struct {
	ShowID       int64
	ShowTitle    string
	SeasonNumber int
	// SeasonID is the local seasons.id — the handle the episode details page
	// addresses this episode by. An episode row is only ever written alongside
	// its season (show tracking, or a season view/refresh of a tracked show),
	// in the same transaction that upserts that season with a non-null
	// show_id, so in practice this is never null; it is scanned as a pointer
	// anyway, because a nullable target costs nothing and the feed keeps
	// rendering if the season row ever goes away.
	SeasonID         *int64
	EpisodeNumber    int
	Title            *string
	ShowPosterPath   *string
	SeasonPosterPath *string
}

// getHistoryEpisode resolves one episode for the history feed. The season
// poster and the season id are scalar subqueries rather than a third join: a
// season may not have a row at all, and a LEFT JOIN here would be one more
// thing to reason about for no gain.
//
// Both carry ORDER BY … LIMIT 1 for portability: SQLite silently takes one row
// from a scalar subquery that returns several, where Postgres raises.
func getHistoryEpisode(ctx context.Context, d *db.DB, episodeID int64) (historyEpisodeRow, error) {
	const q = `
SELECT e.show_id, s.title, e.season_number, e.episode_number, e.title, s.poster_path,
       (SELECT se.poster_path FROM seasons se
        WHERE se.show_id = s.id AND se.season_number = e.season_number
        ORDER BY se.id LIMIT 1),
       (SELECT se.id FROM seasons se
        WHERE se.show_id = s.id AND se.season_number = e.season_number
        ORDER BY se.id LIMIT 1)
FROM episodes e JOIN shows s ON s.id = e.show_id
WHERE e.id = ?`
	var r historyEpisodeRow
	err := d.ReadRow(ctx, q, episodeID).Scan(&r.ShowID, &r.ShowTitle, &r.SeasonNumber,
		&r.EpisodeNumber, &r.Title, &r.ShowPosterPath, &r.SeasonPosterPath, &r.SeasonID)
	if errors.Is(err, sql.ErrNoRows) {
		return historyEpisodeRow{}, fmt.Errorf("%w: no such episode", httpx.ErrNotFound)
	}
	if err != nil {
		return historyEpisodeRow{}, err
	}
	return r, nil
}

// seasonEpisodeDocument is one stored season document whose show still has an
// episode row without a TMDB id — the unit the startup backfill works on.
type seasonEpisodeDocument struct {
	ShowID       int64
	SeasonNumber int
	MetadataJSON string
}

// seasonsMissingEpisodeTMDBIDs lists the season documents the backfill has to
// read: those with at least one episode row still holding no TMDB id. Once the
// column is filled this returns nothing — bar a season with a phantom episode
// TMDB no longer lists, which has no id to be given and is simply re-read.
func seasonsMissingEpisodeTMDBIDs(ctx context.Context, d *db.DB) ([]seasonEpisodeDocument, error) {
	const q = `
SELECT s.show_id, s.season_number, s.metadata_json
FROM seasons s
WHERE EXISTS (
    SELECT 1 FROM episodes e
    WHERE e.show_id = s.show_id
      AND e.season_number = s.season_number
      AND e.tmdb_id IS NULL
)
ORDER BY s.show_id, s.season_number`
	rows, err := d.Read(ctx, q)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var docs []seasonEpisodeDocument
	for rows.Next() {
		var doc seasonEpisodeDocument
		if err := rows.Scan(&doc.ShowID, &doc.SeasonNumber, &doc.MetadataJSON); err != nil {
			return nil, err
		}
		docs = append(docs, doc)
	}
	return docs, rows.Err()
}

// backfillEpisodeTMDBID gives one episode row its TMDB id, and reports whether
// it did. Two guards make it safe to repeat and safe beside the live writer:
// it only fills a row that has none (upsertEpisodes may have written a newer
// answer since the document was read), and it never hands out an id another
// row of the show already holds.
func backfillEpisodeTMDBID(ctx context.Context, tx db.Tx, showID int64, seasonNumber, episodeNumber int, tmdbID int64) (bool, error) {
	const q = `
UPDATE episodes SET tmdb_id = ?
WHERE show_id = ? AND season_number = ? AND episode_number = ?
  AND tmdb_id IS NULL
  AND NOT EXISTS (
      SELECT 1 FROM episodes o WHERE o.show_id = ? AND o.tmdb_id = ?
  )`
	res, err := tx.Exec(ctx, q, tmdbID, showID, seasonNumber, episodeNumber, showID, tmdbID)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n > 0, err
}
