package discover

import (
	"encoding/json"
	"fmt"
	"math"
	"os"
	"slices"
	"testing"
	"time"
)

// TestForYouFixtures runs the shared "For you" cases (D-046) — the same JSON
// the Android app's ForYouFixturesTest runs against its port of rankForYou.
func TestForYouFixtures(t *testing.T) {
	t.Parallel()
	raw, err := os.ReadFile("../../../../fixtures/video-rules/for-you.json")
	if err != nil {
		t.Fatalf("reading fixtures: %v", err)
	}
	var file struct {
		Now   string `json:"now"`
		Cases []struct {
			Name  string `json:"name"`
			Seeds []struct {
				Kind            string `json:"kind"`
				TMDBID          int64  `json:"tmdb_id"`
				Title           string `json:"title"`
				Rating          int    `json:"rating"`
				RatedAt         string `json:"rated_at"`
				Dropped         bool   `json:"dropped"`
				InHistory       bool   `json:"in_history"`
				LastWatch       string `json:"last_watch"`
				FavoritedAt     string `json:"favorited_at"`
				WatchlistAt     string `json:"watchlist_at"`
				Recommendations []struct {
					ID    int64   `json:"id"`
					Title string  `json:"title"`
					Vote  float64 `json:"vote"`
				} `json:"recommendations"`
			} `json:"seeds"`
			Want []struct {
				Key     string   `json:"key"`
				Score   float64  `json:"score"`
				Because []string `json:"because"`
			} `json:"want"`
		} `json:"cases"`
	}
	if err := json.Unmarshal(raw, &file); err != nil {
		t.Fatalf("decoding fixtures: %v", err)
	}
	now, err := time.Parse(time.RFC3339, file.Now)
	if err != nil {
		t.Fatalf("now: %v", err)
	}

	for _, tc := range file.Cases {
		t.Run(tc.Name, func(t *testing.T) {
			seeds := make([]forYouSeed, 0, len(tc.Seeds))
			for _, s := range tc.Seeds {
				// The body each kind stores: a movie names its entries `title`,
				// a show `name`.
				nameKey := "title"
				if s.Kind == "show" {
					nameKey = "name"
				}
				results := make([]map[string]any, 0, len(s.Recommendations))
				for _, r := range s.Recommendations {
					results = append(results, map[string]any{"id": r.ID, nameKey: r.Title, "vote_average": r.Vote})
				}
				body, _ := json.Marshal(map[string]any{"recommendations": map[string]any{"results": results}})
				seeds = append(seeds, forYouSeed{
					Kind: s.Kind, TMDBID: s.TMDBID, Title: s.Title, MetadataJSON: string(body),
					LastWatch: s.LastWatch, Rating: s.Rating, RatedAt: s.RatedAt,
					FavoritedAt: s.FavoritedAt, WatchlistAt: s.WatchlistAt,
					InHistory: s.InHistory, Dropped: s.Dropped,
				})
			}
			got := rankForYou(seeds, now)
			if len(got) != len(tc.Want) {
				t.Fatalf("got %d entries, want %d: %+v", len(got), len(tc.Want), got)
			}
			for i, w := range tc.Want {
				g := got[i]
				key := fmt.Sprintf("%s:%d", g.result.MediaType, g.result.TMDBID)
				if key != w.Key || math.Abs(g.score-w.Score) > 1e-9 || !slices.Equal(g.because, w.Because) {
					t.Errorf("#%d = %s %.6f %v, want %s %.6f %v", i, key, g.score, g.because, w.Key, w.Score, w.Because)
				}
			}
		})
	}
}
