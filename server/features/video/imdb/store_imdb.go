package imdb

import (
	"context"
	"database/sql"
	"errors"

	"mbyte.ro/sofalog/db"
)

// imdbRatingRow is one cached answer. Rating and Votes are nil when IMDb has
// no score for the title.
type imdbRatingRow struct {
	Rating    *float64
	Votes     *int64
	FetchedAt string
}

// getIMDbRating reads one cached answer; found is false when the title was
// never looked up.
func getIMDbRating(ctx context.Context, d *db.DB, lookup string) (row imdbRatingRow, found bool, err error) {
	const q = `SELECT rating, votes, fetched_at FROM imdb_ratings WHERE lookup = ?`
	var rating sql.NullFloat64
	var votes sql.NullInt64
	err = d.ReadRow(ctx, q, lookup).Scan(&rating, &votes, &row.FetchedAt)
	if errors.Is(err, sql.ErrNoRows) {
		return imdbRatingRow{}, false, nil
	}
	if err != nil {
		return imdbRatingRow{}, false, err
	}
	if rating.Valid {
		row.Rating = &rating.Float64
	}
	if votes.Valid {
		row.Votes = &votes.Int64
	}
	return row, true, nil
}

// upsertIMDbRating stores the latest answer for a title, replacing the
// previous one. Two requests racing on the same title both land here; the
// later answer wins, and both are OMDb's.
func upsertIMDbRating(ctx context.Context, tx db.Tx, lookup string, row imdbRatingRow) error {
	const q = `
		INSERT INTO imdb_ratings (lookup, rating, votes, fetched_at)
		VALUES (?, ?, ?, ?)
		ON CONFLICT (lookup) DO UPDATE SET
			rating     = excluded.rating,
			votes      = excluded.votes,
			fetched_at = excluded.fetched_at`
	var rating, votes any
	if row.Rating != nil {
		rating = *row.Rating
	}
	if row.Votes != nil {
		votes = *row.Votes
	}
	_, err := tx.Exec(ctx, q, lookup, rating, votes, row.FetchedAt)
	return err
}
