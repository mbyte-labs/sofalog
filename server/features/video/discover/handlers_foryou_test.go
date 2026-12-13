package discover

import (
	"context"
	"encoding/json"
	"fmt"
	"math"
	"net/http"
	"net/http/httptest"
	"slices"
	"strings"
	"testing"
	"time"

	"mbyte.ro/sofalog/assets"
	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
	"mbyte.ro/sofalog/provider"
)

// forYouMux wires the routes over a database the test seeds itself, with a
// TMDB stub that answers nothing: "For you" must never call it (D-046).
func forYouMux(t *testing.T) (*http.ServeMux, *db.DB, *videotest.ProviderStub) {
	t.Helper()
	stub := &videotest.ProviderStub{Bodies: map[string]string{}}
	tmdb := provider.NewTMDB(provider.TMDBCredentials{APIKeyV3: "test-key"}, provider.WithHTTPDoer(stub))
	database, dataDir := videotest.DB(t), t.TempDir()
	cache, tree := assets.NewCache(dataDir), assets.NewTree(dataDir)
	core := common.NewCore(database, tmdb, cache, provider.NewYouTube(provider.WithYouTubeHTTPDoer(stub)),
		tree, assets.NewQueue(database, tree, cache, nil), videotest.WatchRegion, 0, 0, videotest.LinkRedirectURI,
		provider.NewJellyfin("", ""), 0)
	core.Now = videotest.FixedClock
	mux := http.NewServeMux()
	allHandlers(NewService(core), videotest.Cookie).RegisterRoutes(mux)
	return mux, database, stub
}

type forYouBody struct {
	Entries []struct {
		MediaType string   `json:"media_type"`
		TMDBID    int64    `json:"tmdb_id"`
		Title     string   `json:"title"`
		ID        *int64   `json:"id"`
		Watched   bool     `json:"watched"`
		Poster    *string  `json:"poster"`
		Because   []string `json:"because"`
	} `json:"entries"`
	Page       int `json:"page"`
	TotalPages int `json:"total_pages"`
	Seeds      int `json:"seeds"`
}

func getForYou(t *testing.T, mux *http.ServeMux, userID int64, query string) (int, forYouBody, string) {
	t.Helper()
	req := httptest.NewRequest("GET", "/api/v1/video/for-you"+query, nil)
	req = req.WithContext(httpx.WithUserID(req.Context(), userID))
	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, req)
	var body forYouBody
	if rec.Code == http.StatusOK {
		if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
			t.Fatalf("decoding %s: %v", rec.Body, err)
		}
	}
	return rec.Code, body, rec.Body.String()
}

// recsJSON is a stored snapshot whose recommendations name the given ids, in
// order; nameKey is "title" in a movie body and "name" in a show body.
func recsJSON(nameKey string, ids ...int64) string {
	rows := make([]string, 0, len(ids))
	for _, id := range ids {
		rows = append(rows, fmt.Sprintf(`{"id":%d,%q:"Rec %d","poster_path":"/r%d.jpg","vote_average":7}`, id, nameKey, id, id))
	}
	return fmt.Sprintf(`{"external_ids":{},"images":{},"recommendations":{"results":[%s]}}`, strings.Join(rows, ","))
}

func seedShowSnapshot(t *testing.T, database *db.DB, tmdbID int64, title, metadata string) int64 {
	t.Helper()
	var row common.ShowRow
	err := database.InTx(context.Background(), func(tx db.Tx) error {
		var err error
		row, err = common.UpsertShowByTMDBID(context.Background(), tx, common.ShowRow{
			TMDBID: tmdbID, Title: title, MetadataJSON: metadata, FetchedAt: "2026-08-18T00:00:00Z",
		})
		return err
	})
	if err != nil {
		t.Fatalf("seeding show: %v", err)
	}
	return row.ID
}

func TestGetForYou(t *testing.T) {
	t.Parallel()
	mux, database, stub := forYouMux(t)
	user := videotest.SeedUser(t, database, "me@example.com")
	other := videotest.SeedUser(t, database, "other@example.com")
	const at = "2026-08-18T00:00:00Z"

	// A: watched and rated 9 (weight 2). B: watched, unrated (1) — and A
	// recommends it, which must not list it. C: rated 3 (−1), which cancels
	// what B alone says for 102.
	a := videotest.SeedMovie(t, database, 1, "Alpha", nil, nil, recsJSON("title", 100, 101, 2))
	b := videotest.SeedMovie(t, database, 2, "Bravo", nil, nil, recsJSON("title", 101, 102))
	c := videotest.SeedMovie(t, database, 3, "Charlie", nil, nil, recsJSON("title", 102))
	videotest.SeedWatch(t, database, user, "movie", a.ID, at)
	videotest.SeedRating(t, database, user, "movie", a.ID, 9)
	videotest.SeedWatch(t, database, user, "movie", b.ID, at)
	videotest.SeedRating(t, database, user, "movie", c.ID, 3)

	// 100 is in the catalog because ANOTHER user watched it: it is still a
	// suggestion for this one, linked by its local id and not marked watched.
	hundred := videotest.SeedMovie(t, database, 100, "Rec 100", nil, nil, recsJSON("title", 900))
	videotest.SeedWatch(t, database, other, "movie", hundred.ID, at)

	// S dropped (−1); T only on the watchlist (0.5), recommending S back.
	s := seedShowSnapshot(t, database, 50, "Sierra", recsJSON("name", 500))
	videotest.SeedShowStatus(t, database, user, s, "dropped")
	tShow := seedShowSnapshot(t, database, 51, "Tango", recsJSON("name", 501, 50))
	videotest.SeedWatchlist(t, database, user, "show", tShow, at)

	t.Run("ranks, excludes what the user touched, says why", func(t *testing.T) {
		code, body, raw := getForYou(t, mux, user, "")
		if code != http.StatusOK {
			t.Fatalf("status = %d: %s", code, raw)
		}
		var got []string
		for _, e := range body.Entries {
			got = append(got, fmt.Sprintf("%s:%d", e.MediaType, e.TMDBID))
		}
		want := []string{"movie:101", "movie:100", "show:501"}
		if !slices.Equal(got, want) {
			t.Fatalf("entries = %v, want %v", got, want)
		}
		if body.Seeds != 5 || body.Page != 1 || body.TotalPages != 1 {
			t.Errorf("envelope = seeds %d page %d/%d, want 5, 1/1", body.Seeds, body.Page, body.TotalPages)
		}
		if e := body.Entries[0]; !slices.Equal(e.Because, []string{"Alpha", "Bravo"}) {
			t.Errorf("101 because = %v, want [Alpha Bravo]", e.Because)
		}
		if e := body.Entries[1]; e.ID == nil || *e.ID != hundred.ID || e.Watched {
			t.Errorf("100 = id %v watched %v, want the catalog id and not watched", e.ID, e.Watched)
		}
		if e := body.Entries[0]; e.ID != nil || e.Poster == nil || !strings.HasPrefix(*e.Poster, "api/v1/video/posters/") {
			t.Errorf("101 = id %v poster %v, want no local id and a proxied poster", e.ID, e.Poster)
		}
		if raw := strings.Contains(raw, `"tmdb_id":900`); raw {
			t.Error("another user's title leaked its recommendations")
		}
	})

	t.Run("type narrows to one kind", func(t *testing.T) {
		_, body, _ := getForYou(t, mux, user, "?type=show")
		if len(body.Entries) != 1 || body.Entries[0].TMDBID != 501 || body.Seeds != 2 {
			t.Errorf("show list = %+v", body)
		}
	})

	t.Run("past the end is an empty page", func(t *testing.T) {
		_, body, raw := getForYou(t, mux, user, "?page=2")
		if len(body.Entries) != 0 || !strings.Contains(raw, `"entries":[]`) {
			t.Errorf("page 2 = %s, want entries []", raw)
		}
	})

	t.Run("a user with nothing gets zero seeds", func(t *testing.T) {
		fresh := videotest.SeedUser(t, database, "fresh@example.com")
		_, body, raw := getForYou(t, mux, fresh, "")
		if body.Seeds != 0 || body.TotalPages != 0 || !strings.Contains(raw, `"entries":[]`) {
			t.Errorf("fresh user = %s", raw)
		}
	})

	t.Run("bad parameters are 422", func(t *testing.T) {
		for _, q := range []string{"?type=book", "?page=0", "?page=x"} {
			if code, _, raw := getForYou(t, mux, user, q); code != http.StatusUnprocessableEntity {
				t.Errorf("%s: status = %d: %s", q, code, raw)
			}
		}
	})

	stub.Mu.Lock()
	defer stub.Mu.Unlock()
	if len(stub.Calls) != 0 {
		t.Errorf("TMDB was called %v; For you must never call it", stub.Calls)
	}
}

func TestSeedWeight(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name string
		seed forYouSeed
		want float64
	}{
		{"rated 10", forYouSeed{Rating: 10, InHistory: true}, 2},
		{"rated 7", forYouSeed{Rating: 7}, 1.5},
		{"rated 6", forYouSeed{Rating: 6}, 1},
		{"rated 5", forYouSeed{Rating: 5}, 0.5},
		{"rated 4 beats watched", forYouSeed{Rating: 4, InHistory: true}, -1},
		{"rating beats dropped", forYouSeed{Rating: 8, Dropped: true}, 1.5},
		{"dropped", forYouSeed{Dropped: true}, -1},
		{"watched", forYouSeed{InHistory: true}, 1},
		{"watchlist only", forYouSeed{WatchlistAt: "x"}, 0.5},
		{"favorite lifts", forYouSeed{Rating: 6, FavoritedAt: "x"}, 2},
		{"favorite lifts a dislike too", forYouSeed{Rating: 2, FavoritedAt: "x"}, 2},
	}
	for _, tc := range cases {
		if got := seedWeight(tc.seed); got != tc.want {
			t.Errorf("%s: weight = %v, want %v", tc.name, got, tc.want)
		}
	}
}

func TestRecencyFactor(t *testing.T) {
	t.Parallel()
	now := videotest.FixedClock()
	for _, tc := range []struct {
		last time.Time
		want float64
	}{
		{now, 1},
		{now.Add(24 * time.Hour), 1}, // a future instant is "now"
		{now.AddDate(0, 0, -365), 0.75},
		{time.Time{}, 0.5},
	} {
		if got := recencyFactor(tc.last, now); math.Abs(got-tc.want) > 0.001 {
			t.Errorf("recencyFactor(%v) = %v, want %v", tc.last, got, tc.want)
		}
	}
}
