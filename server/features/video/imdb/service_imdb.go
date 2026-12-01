package imdb

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"regexp"
	"strconv"
	"time"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/httpx"
	"mbyte.ro/sofalog/provider"
)

// imdbStaleAfter is how long a cached score — or a cached "IMDb has none" —
// is served before a view asks OMDb again (D-042). OMDb's free key allows
// 1,000 requests a day for the whole server, and a score barely moves in a
// day; only viewed titles are ever asked for.
const imdbStaleAfter = 24 * time.Hour

// imdbTitleID is an IMDb title id as TMDB's external ids carry it. Anything
// else is refused before it can reach OMDb: the value comes from the client.
var imdbTitleID = regexp.MustCompile(`^tt\d{5,12}$`)

// RatingParams addresses one score: a movie or a show by its own IMDb id, or
// an episode by its SHOW's id plus Season and Episode (both or neither).
type RatingParams struct {
	IMDBID  string
	Season  string
	Episode string
}

// IMDbRating is a title's IMDb score. FetchedAt is null when there is no
// answer yet — OMDb could not be reached and nothing was cached — which the
// page renders as a dash; a non-null FetchedAt with a null Rating is IMDb
// having no score for the title.
type IMDbRating struct {
	Rating    *float64 `json:"rating"`
	Votes     *int64   `json:"votes"`
	FetchedAt *string  `json:"fetched_at"`
}

// Rating serves a title's IMDb score from the cache, asking OMDb only when
// the cached answer is missing or a day old. It never fails a page: an
// outage, a spent daily limit or a refused key serves the stale answer, or an
// unanswered one when nothing was ever cached — this route never returns a
// 503. With no key configured it is a 404, like every unconfigured feature.
func (s *Service) Rating(ctx context.Context, p RatingParams) (IMDbRating, error) {
	if !imdbTitleID.MatchString(p.IMDBID) {
		return IMDbRating{}, fmt.Errorf("%w: imdb_id must be an IMDb title id like tt0133093", httpx.ErrValidation)
	}
	season, episode, err := episodePosition(p.Season, p.Episode)
	if err != nil {
		return IMDbRating{}, err
	}
	if !s.IMDbRatings() {
		return IMDbRating{}, fmt.Errorf("%w: IMDb ratings are not configured", httpx.ErrNotFound)
	}

	lookup := p.IMDBID
	if season > 0 {
		lookup = fmt.Sprintf("%s/%d/%d", p.IMDBID, season, episode)
	}
	now := s.Now().UTC()
	held, found, err := getIMDbRating(ctx, s.DB, lookup)
	if err != nil {
		return IMDbRating{}, err
	}
	if found && !stale(held.FetchedAt, now) {
		return project(held), nil
	}

	answer, err := s.OMDb.Rating(ctx, p.IMDBID, season, episode)
	switch {
	case err == nil:
	case errors.Is(err, httpx.ErrNotFound):
		// IMDb not knowing the title is an answer worth keeping.
		answer = provider.OMDbRating{}
	default:
		// The provider already redacted the key out of err.
		slog.Warn("imdb: could not fetch a score, serving what is cached", "lookup", lookup, "cached", found, "err", err)
		if found {
			return project(held), nil
		}
		return IMDbRating{}, nil
	}

	fresh := imdbRatingRow{Rating: answer.Rating, Votes: answer.Votes, FetchedAt: now.Format(time.RFC3339)}
	if err := s.DB.InTx(ctx, func(tx db.Tx) error { return upsertIMDbRating(ctx, tx, lookup, fresh) }); err != nil {
		return IMDbRating{}, err
	}
	return project(fresh), nil
}

// episodePosition parses the optional season/episode pair. Both absent is a
// title lookup (0, 0). Specials are refused: IMDb has no season 0, so OMDb
// would answer for nothing, or for the wrong episode.
func episodePosition(seasonParam, episodeParam string) (season, episode int, err error) {
	if seasonParam == "" && episodeParam == "" {
		return 0, 0, nil
	}
	if seasonParam == "" || episodeParam == "" {
		return 0, 0, fmt.Errorf("%w: season and episode go together", httpx.ErrValidation)
	}
	season, serr := strconv.Atoi(seasonParam)
	episode, eerr := strconv.Atoi(episodeParam)
	if serr != nil || eerr != nil || season < 1 || episode < 1 {
		return 0, 0, fmt.Errorf("%w: season and episode must be positive integers", httpx.ErrValidation)
	}
	return season, episode, nil
}

// stale reports whether a cached answer is due again. An unreadable timestamp
// counts as stale, so a damaged row heals on its next view.
func stale(fetchedAt string, now time.Time) bool {
	at, err := time.Parse(time.RFC3339, fetchedAt)
	return err != nil || now.Sub(at) >= imdbStaleAfter
}

func project(row imdbRatingRow) IMDbRating {
	return IMDbRating{Rating: row.Rating, Votes: row.Votes, FetchedAt: &row.FetchedAt}
}
