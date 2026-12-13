package restore

import (
	"encoding/json"
	"errors"
	"os"
	"reflect"
	"testing"
	"time"
)

// The shared rule fixtures (SPEC D-045): the Android app reads a Trakt export
// on the device and runs these same cases against its Kotlin port — which
// files of the archive are read, in what order their pages are joined, which
// entries are skipped and why, and the title groups that remain.

type traktWantRating struct {
	Value int    `json:"value"`
	At    string `json:"at"`
}

type traktWantWatch struct {
	Season  *int   `json:"season,omitempty"`
	Episode *int   `json:"episode,omitempty"`
	TMDBID  *int64 `json:"tmdbId,omitempty"`
	At      string `json:"at"`
	Type    string `json:"type"`
}

type traktWantEpisodeRating struct {
	Season  int    `json:"season"`
	Episode int    `json:"episode"`
	TMDBID  *int64 `json:"tmdbId"`
	Value   int    `json:"value"`
	At      string `json:"at"`
}

type traktWantGroup struct {
	TMDBID         int64                    `json:"tmdbId"`
	Title          *string                  `json:"title"`
	Watches        []traktWantWatch         `json:"watches"`
	Rating         *traktWantRating         `json:"rating"`
	EpisodeRatings []traktWantEpisodeRating `json:"episodeRatings,omitempty"`
	WatchlistAt    *string                  `json:"watchlistAt"`
	FavoriteAt     *string                  `json:"favoriteAt"`
	DroppedAt      *string                  `json:"droppedAt"`
}

func traktWantRatingOf(r *plannedRating) *traktWantRating {
	if r == nil {
		return nil
	}
	return &traktWantRating{Value: r.value, At: r.at}
}

func traktGroupsOf(plan restorePlan) (movies, shows []traktWantGroup) {
	movies, shows = []traktWantGroup{}, []traktWantGroup{}
	for _, g := range plan.movies {
		w := traktWantGroup{TMDBID: g.tmdbID, Title: g.title, Watches: []traktWantWatch{},
			Rating: traktWantRatingOf(g.rating), WatchlistAt: g.watchlistAt, FavoriteAt: g.favoriteAt}
		for _, x := range g.watches {
			w.Watches = append(w.Watches, traktWantWatch{At: x.at, Type: x.watchType})
		}
		movies = append(movies, w)
	}
	for _, g := range plan.shows {
		w := traktWantGroup{TMDBID: g.tmdbID, Title: g.title, Watches: []traktWantWatch{},
			Rating: traktWantRatingOf(g.showRating), WatchlistAt: g.watchlistAt, FavoriteAt: g.favoriteAt, DroppedAt: g.droppedAt}
		for _, x := range g.watches {
			season, episode := x.season, x.episode
			w.Watches = append(w.Watches, traktWantWatch{Season: &season, Episode: &episode, TMDBID: x.tmdbID, At: x.at, Type: x.watchType})
		}
		for _, r := range g.episodeRatings {
			w.EpisodeRatings = append(w.EpisodeRatings, traktWantEpisodeRating{
				Season: r.season, Episode: r.episode, TMDBID: r.tmdbID, Value: r.rating.value, At: r.rating.at})
		}
		shows = append(shows, w)
	}
	return movies, shows
}

func TestTraktRuleFixtures(t *testing.T) {
	t.Parallel()
	raw, err := os.ReadFile("../../../../fixtures/video-rules/trakt-restore.json")
	if err != nil {
		t.Fatalf("reading fixtures: %v", err)
	}
	type skip struct {
		Kind   string  `json:"kind"`
		Reason string  `json:"reason"`
		Type   string  `json:"type"`
		Title  *string `json:"title"`
	}
	var file struct {
		Now   time.Time `json:"now"`
		Names []struct {
			Name string `json:"name"`
			Read bool   `json:"read"`
		} `json:"names"`
		Cases []struct {
			Name    string                     `json:"name"`
			Files   map[string]json.RawMessage `json:"files"`
			Refused string                     `json:"refused"`
			// MaxRecords is the entry limit the case is read under; absent,
			// the real one.
			MaxRecords int              `json:"maxRecords"`
			Username   *string          `json:"username"`
			Skips      []skip           `json:"skips"`
			Movies     []traktWantGroup `json:"movies"`
			Shows      []traktWantGroup `json:"shows"`
		} `json:"cases"`
	}
	if err := json.Unmarshal(raw, &file); err != nil {
		t.Fatalf("decoding fixtures: %v", err)
	}
	if len(file.Names) == 0 || len(file.Cases) == 0 {
		t.Fatal("no fixture cases")
	}

	for _, c := range file.Names {
		if got := traktRecognised(c.Name); got != c.Read {
			t.Errorf("traktRecognised(%q) = %v, want %v", c.Name, got, c.Read)
		}
	}

	for _, c := range file.Cases {
		files := map[string][]byte{}
		for name, body := range c.Files {
			files[name] = body
		}
		limit := traktMaxRecords
		if c.MaxRecords > 0 {
			limit = c.MaxRecords
		}
		export, err := readTraktExportWithin(files, limit)
		if c.Refused != "" {
			var refusal *backupRefusal
			if !errors.As(err, &refusal) || refusal.code != c.Refused {
				t.Errorf("%s: err = %v, want a %q refusal", c.Name, err, c.Refused)
			}
			continue
		}
		if err != nil {
			t.Fatalf("%s: reading: %v", c.Name, err)
		}
		if !reflect.DeepEqual(export.Username, c.Username) {
			t.Errorf("%s: username = %v, want %v", c.Name, export.Username, c.Username)
		}

		plan, skips := ValidateTraktExport(export, file.Now)
		got := make([]skip, 0, len(skips))
		for _, s := range skips {
			got = append(got, skip{Kind: s.Kind, Reason: s.Reason, Type: s.Type, Title: s.Title})
		}
		if !reflect.DeepEqual(got, c.Skips) {
			gotJSON, _ := json.Marshal(got)
			wantJSON, _ := json.Marshal(c.Skips)
			t.Errorf("%s: skips\n got %s\nwant %s", c.Name, gotJSON, wantJSON)
		}

		for _, g := range plan.movies {
			if !g.keepCopies {
				t.Errorf("%s: movie %d does not keep its copies", c.Name, g.tmdbID)
			}
		}
		for _, g := range plan.shows {
			if !g.keepCopies {
				t.Errorf("%s: show %d does not keep its copies", c.Name, g.tmdbID)
			}
		}
		movies, shows := traktGroupsOf(plan)
		// The fixture leaves a show's empty rating list as []; so does this.
		for i := range c.Shows {
			if len(c.Shows[i].EpisodeRatings) == 0 {
				c.Shows[i].EpisodeRatings = nil
			}
		}
		for name, pair := range map[string][2][]traktWantGroup{"movies": {movies, c.Movies}, "shows": {shows, c.Shows}} {
			if !reflect.DeepEqual(pair[0], pair[1]) {
				gotJSON, _ := json.Marshal(pair[0])
				wantJSON, _ := json.Marshal(pair[1])
				t.Errorf("%s: %s\n got %s\nwant %s", c.Name, name, gotJSON, wantJSON)
			}
		}
	}
}
