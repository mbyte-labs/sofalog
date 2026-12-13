package discover

import (
	"context"
	"encoding/json"
	"math"
	"slices"
	"strings"
	"time"
)

// "For you" (D-046): the titles this user's own movies and shows recommend,
// ranked by how many recommend them and how much the user liked those. Every
// candidate comes out of the `recommendations` section D-024 already stores
// in each tracked item's snapshot, so this is a local read — no provider
// call, nothing written, and TMDB being down changes nothing.

// forYouPageSize is one "Load more" step, TMDB's own page size, so the three
// tabs of the Discover page grow alike.
const forYouPageSize = 20

// forYouBecauseMax bounds the "because you liked …" titles on one entry.
const forYouBecauseMax = 3

// ForYouParams carries the raw query strings of GET /video/for-you.
type ForYouParams struct {
	Type string // all | movie | show; "" defaults to all
	Page string // 1..500; "" defaults to 1
}

// ForYouEntry is a trending entry — the foreign title plus this user's
// library marks — and the titles of the user's own that put it on the list,
// the strongest first. Because is never empty: every listed title was
// recommended by at least one seed with a positive weight.
type ForYouEntry struct {
	TrendingEntry
	Because []string `json:"because"`
}

// ForYouPage is Trending's envelope plus Seeds, the number of titles the
// ranking started from — zero means the user has touched nothing yet, which
// the page words differently from "nothing new to suggest".
type ForYouPage struct {
	Entries    []ForYouEntry `json:"entries"`
	Page       int           `json:"page"`
	TotalPages int           `json:"total_pages"`
	Seeds      int           `json:"seeds"`
}

// storedRecommendations is the one section of a stored snapshot this feature
// reads. A movie body names its entries title/release_date, a show body
// name/first_air_date.
type storedRecommendations struct {
	Recommendations struct {
		Results []struct {
			ID           int64   `json:"id"`
			Title        string  `json:"title"`
			Name         string  `json:"name"`
			ReleaseDate  string  `json:"release_date"`
			FirstAirDate string  `json:"first_air_date"`
			Overview     string  `json:"overview"`
			PosterPath   string  `json:"poster_path"`
			VoteAverage  float64 `json:"vote_average"`
		} `json:"results"`
	} `json:"recommendations"`
}

// ForYou ranks the recommendations of every title this user has touched and
// returns one page of it, marked against the library like the other lists.
func (s *Service) ForYou(ctx context.Context, userID int64, p ForYouParams) (ForYouPage, error) {
	kind, err := listKind(p.Type)
	if err != nil {
		return ForYouPage{}, err
	}
	page, err := parsePage(p.Page)
	if err != nil {
		return ForYouPage{}, err
	}

	var seeds []forYouSeed
	if kind == "all" || kind == "movie" {
		movies, err := forYouMovieSeeds(ctx, s.DB, userID)
		if err != nil {
			return ForYouPage{}, err
		}
		seeds = append(seeds, movies...)
	}
	if kind == "all" || kind == "show" {
		shows, err := forYouShowSeeds(ctx, s.DB, userID)
		if err != nil {
			return ForYouPage{}, err
		}
		seeds = append(seeds, shows...)
	}

	ranked := rankForYou(seeds, s.Now())
	totalPages := (len(ranked) + forYouPageSize - 1) / forYouPageSize
	start := min((page-1)*forYouPageSize, len(ranked))
	end := min(start+forYouPageSize, len(ranked))
	slice := ranked[start:end]

	results := make([]SearchResult, 0, len(slice))
	for _, c := range slice {
		results = append(results, c.result)
	}
	marked, err := s.markResults(ctx, userID, results)
	if err != nil {
		return ForYouPage{}, err
	}
	entries := make([]ForYouEntry, 0, len(marked)) // never nil
	for i, e := range marked {
		entries = append(entries, ForYouEntry{TrendingEntry: e, Because: slice[i].because})
	}
	return ForYouPage{Entries: entries, Page: page, TotalPages: totalPages, Seeds: len(seeds)}, nil
}

// forYouCandidate is one recommended title being scored.
type forYouCandidate struct {
	result     SearchResult
	score      float64
	supporters int
	vote       float64
	// contributions per seed title, for Because; positive ones only.
	contrib map[string]float64
	because []string
}

// rankForYou is the pure half of ForYou: weigh every seed, sum each
// recommended title over the seeds naming it, drop what the user already
// touched and what scored nothing, and order the rest. now is the server
// clock the recency fade is measured from.
func rankForYou(seeds []forYouSeed, now time.Time) []forYouCandidate {
	type key struct {
		kind string
		id   int64
	}
	touched := make(map[key]bool, len(seeds))
	for _, sd := range seeds {
		touched[key{sd.Kind, sd.TMDBID}] = true
	}

	cands := map[key]*forYouCandidate{}
	for _, sd := range seeds {
		w := seedWeight(sd) * recencyFactor(seedLastActivity(sd), now)
		if w == 0 {
			continue
		}
		var snap storedRecommendations
		if err := json.Unmarshal([]byte(sd.MetadataJSON), &snap); err != nil {
			continue // a snapshot that does not parse recommends nothing
		}
		seen := map[int64]bool{} // a list naming a title twice counts once
		for pos, r := range snap.Recommendations.Results {
			if pos >= 20 { // TMDB serves one page of 20; the factor below assumes it
				break
			}
			k := key{sd.Kind, r.ID}
			if r.ID == 0 || seen[r.ID] || touched[k] {
				continue
			}
			seen[r.ID] = true
			c := cands[k]
			if c == nil {
				title, date := r.Title, r.ReleaseDate
				if sd.Kind == "show" {
					title, date = r.Name, r.FirstAirDate
				}
				if title == "" {
					continue
				}
				c = &forYouCandidate{
					result:  newSearchResult(sd.Kind, r.ID, title, date, r.Overview, r.PosterPath, r.VoteAverage),
					vote:    r.VoteAverage,
					contrib: map[string]float64{},
				}
				cands[k] = c
			}
			part := w * (1 - float64(pos)/40)
			c.score += part
			if part > 0 {
				c.supporters++
				c.contrib[sd.Title] += part
			}
		}
	}

	out := make([]forYouCandidate, 0, len(cands))
	for _, c := range cands {
		if c.score <= 0 || len(c.contrib) == 0 {
			continue
		}
		c.because = topContributors(c.contrib)
		c.contrib = nil
		out = append(out, *c)
	}
	slices.SortFunc(out, func(a, b forYouCandidate) int {
		switch {
		case a.score != b.score:
			return cmpDesc(a.score, b.score)
		case a.supporters != b.supporters:
			return b.supporters - a.supporters
		case a.vote != b.vote:
			return cmpDesc(a.vote, b.vote)
		case a.result.MediaType != b.result.MediaType:
			return strings.Compare(a.result.MediaType, b.result.MediaType)
		default:
			return int(a.result.TMDBID - b.result.TMDBID)
		}
	})
	return out
}

func cmpDesc(a, b float64) int {
	if a > b {
		return -1
	}
	return 1
}

// seedWeight is D-046's table: a rating speaks first; without one a dropped
// show counts against, a watched or started title for, a watchlist-only one
// half; a favorite lifts whatever it is to at least 2.
func seedWeight(sd forYouSeed) float64 {
	var w float64
	switch {
	case sd.Rating >= 9:
		w = 2
	case sd.Rating >= 7:
		w = 1.5
	case sd.Rating == 6:
		w = 1
	case sd.Rating == 5:
		w = 0.5
	case sd.Rating >= 1:
		w = -1
	case sd.Dropped:
		w = -1
	case sd.InHistory:
		w = 1
	case sd.WatchlistAt != "":
		w = 0.5
	}
	if sd.FavoritedAt != "" {
		w = math.Max(w, 2)
	}
	return w
}

// seedLastActivity is the latest of the seed's own timestamps; the zero time
// when none parses, which the fade reads as "long ago".
func seedLastActivity(sd forYouSeed) time.Time {
	var last time.Time
	for _, ts := range []string{sd.LastWatch, sd.RatedAt, sd.FavoritedAt, sd.WatchlistAt} {
		if ts == "" {
			continue
		}
		t, err := time.Parse(time.RFC3339Nano, ts)
		if err == nil && t.After(last) {
			last = t
		}
	}
	return last
}

// recencyFactor fades a seed toward half its weight over about a year:
// 0.5 + 0.5 × 2^(−days/365). An unknown or future time counts as now / long
// ago respectively, never more than 1 nor less than 0.5.
func recencyFactor(last, now time.Time) float64 {
	if last.IsZero() {
		return 0.5
	}
	days := now.Sub(last).Hours() / 24
	if days < 0 {
		days = 0
	}
	return 0.5 + 0.5*math.Pow(2, -days/365)
}

// topContributors names the seeds that gave a candidate the most, strongest
// first, title order breaking ties.
func topContributors(contrib map[string]float64) []string {
	titles := make([]string, 0, len(contrib))
	for t := range contrib {
		titles = append(titles, t)
	}
	slices.SortFunc(titles, func(a, b string) int {
		if contrib[a] != contrib[b] {
			return cmpDesc(contrib[a], contrib[b])
		}
		return strings.Compare(a, b)
	})
	if len(titles) > forYouBecauseMax {
		titles = titles[:forYouBecauseMax]
	}
	return titles
}
