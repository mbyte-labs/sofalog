package imdb

import (
	"context"
	"errors"
	"testing"
	"time"

	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
	"mbyte.ro/sofalog/provider"
)

// OMDb has one endpoint, so the path-keyed stub scripts it under "/".
const omdbPath = "/"

const matrixBody = `{"Title":"The Matrix","imdbRating":"8.7","imdbVotes":"2,134,567","Response":"True"}`

// imdbService wires the feature against a stubbed OMDb, a temp DB and a clock
// the test can move. key "" is the unconfigured server.
func imdbService(t *testing.T, key string, stub *videotest.ProviderStub) (*Service, *time.Time) {
	t.Helper()
	clock := time.Date(2026, 12, 1, 12, 0, 0, 0, time.UTC)
	core := &common.Core{
		DB:   videotest.DB(t),
		OMDb: provider.NewOMDb(key, provider.WithOMDbHTTPDoer(stub)),
	}
	core.Now = func() time.Time { return clock }
	return NewService(core), &clock
}

func TestRating(t *testing.T) {
	t.Parallel()
	ctx := context.Background()

	t.Run("a first view fetches, a second within the day does not", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Bodies: map[string]string{omdbPath: matrixBody}}
		svc, clock := imdbService(t, "key", stub)

		got, err := svc.Rating(ctx, RatingParams{IMDBID: "tt0133093"})
		if err != nil {
			t.Fatalf("Rating: %v", err)
		}
		if got.Rating == nil || *got.Rating != 8.7 || got.Votes == nil || *got.Votes != 2134567 {
			t.Errorf("got %+v, want 8.7 / 2134567", got)
		}
		if got.FetchedAt == nil || *got.FetchedAt != "2026-12-01T12:00:00Z" {
			t.Errorf("fetched_at = %v", got.FetchedAt)
		}

		*clock = clock.Add(23 * time.Hour)
		if _, err := svc.Rating(ctx, RatingParams{IMDBID: "tt0133093"}); err != nil {
			t.Fatalf("second Rating: %v", err)
		}
		if n := stub.CallCount(omdbPath); n != 1 {
			t.Errorf("OMDb calls = %d, want 1 (the cache is a day long)", n)
		}
	})

	t.Run("a day-old score is fetched again", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Bodies: map[string]string{omdbPath: matrixBody}}
		svc, clock := imdbService(t, "key", stub)
		if _, err := svc.Rating(ctx, RatingParams{IMDBID: "tt0133093"}); err != nil {
			t.Fatalf("Rating: %v", err)
		}

		*clock = clock.Add(24 * time.Hour)
		stub.Mu.Lock()
		stub.Bodies[omdbPath] = `{"imdbRating":"8.8","imdbVotes":"2,200,000","Response":"True"}`
		stub.Mu.Unlock()
		got, err := svc.Rating(ctx, RatingParams{IMDBID: "tt0133093"})
		if err != nil {
			t.Fatalf("second Rating: %v", err)
		}
		if got.Rating == nil || *got.Rating != 8.8 || *got.FetchedAt != "2026-12-02T12:00:00Z" {
			t.Errorf("got %+v, want the refetched 8.8", got)
		}
	})

	t.Run("an outage serves the stale score, never an error", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Bodies: map[string]string{omdbPath: matrixBody}}
		svc, clock := imdbService(t, "key", stub)
		if _, err := svc.Rating(ctx, RatingParams{IMDBID: "tt0133093"}); err != nil {
			t.Fatalf("Rating: %v", err)
		}

		*clock = clock.Add(48 * time.Hour)
		stub.Mu.Lock()
		stub.Errs = map[string]error{omdbPath: errors.New("dial tcp: timeout")}
		stub.Mu.Unlock()
		got, err := svc.Rating(ctx, RatingParams{IMDBID: "tt0133093"})
		if err != nil {
			t.Fatalf("Rating during an outage: %v", err)
		}
		if got.Rating == nil || *got.Rating != 8.7 || *got.FetchedAt != "2026-12-01T12:00:00Z" {
			t.Errorf("got %+v, want the stale 8.7", got)
		}
	})

	for name, stub := range map[string]*videotest.ProviderStub{
		"an outage with nothing cached": {Errs: map[string]error{omdbPath: errors.New("dial tcp: timeout")}},
		"a refused key":                 {Statuses: map[string]int{omdbPath: 401}, Bodies: map[string]string{omdbPath: `{"Response":"False","Error":"Invalid API key!"}`}},
		"a spent daily limit":           {Statuses: map[string]int{omdbPath: 401}, Bodies: map[string]string{omdbPath: `{"Response":"False","Error":"Request limit reached!"}`}},
	} {
		t.Run(name+" is an unanswered score and stores nothing", func(t *testing.T) {
			t.Parallel()
			svc, _ := imdbService(t, "key", stub)
			got, err := svc.Rating(ctx, RatingParams{IMDBID: "tt0133093"})
			if err != nil {
				t.Fatalf("Rating: %v", err)
			}
			if got.Rating != nil || got.Votes != nil || got.FetchedAt != nil {
				t.Errorf("got %+v, want all null", got)
			}
			if _, found, _ := getIMDbRating(ctx, svc.DB, "tt0133093"); found {
				t.Error("a failed fetch was cached")
			}
		})
	}

	t.Run("a title OMDb does not know is cached as no score", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Bodies: map[string]string{omdbPath: `{"Response":"False","Error":"Incorrect IMDb ID."}`}}
		svc, _ := imdbService(t, "key", stub)
		for range 2 {
			got, err := svc.Rating(ctx, RatingParams{IMDBID: "tt9999999"})
			if err != nil {
				t.Fatalf("Rating: %v", err)
			}
			if got.Rating != nil || got.FetchedAt == nil {
				t.Errorf("got %+v, want a null rating with a fetched_at", got)
			}
		}
		if n := stub.CallCount(omdbPath); n != 1 {
			t.Errorf("OMDb calls = %d, want 1", n)
		}
	})

	t.Run("an episode is looked up and cached by its show and position", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Bodies: map[string]string{omdbPath: `{"imdbRating":"9.1","imdbVotes":"30,001","Response":"True"}`}}
		svc, _ := imdbService(t, "key", stub)
		if _, err := svc.Rating(ctx, RatingParams{IMDBID: "tt0903747", Season: "2", Episode: "5"}); err != nil {
			t.Fatalf("Rating: %v", err)
		}
		q := stub.LastQuery(omdbPath)
		if q.Get("i") != "tt0903747" || q.Get("Season") != "2" || q.Get("Episode") != "5" {
			t.Errorf("query = %v", q)
		}
		if _, found, _ := getIMDbRating(ctx, svc.DB, "tt0903747/2/5"); !found {
			t.Error("no row under the episode's lookup")
		}
		if _, found, _ := getIMDbRating(ctx, svc.DB, "tt0903747"); found {
			t.Error("the episode's score was stored as the show's")
		}
	})

	t.Run("bad requests are 422 and reach nobody", func(t *testing.T) {
		t.Parallel()
		for _, p := range []RatingParams{
			{},
			{IMDBID: "nm0000093"},
			{IMDBID: "tt0133093&apikey=x"},
			{IMDBID: "tt0903747", Season: "2"},
			{IMDBID: "tt0903747", Episode: "5"},
			{IMDBID: "tt0903747", Season: "0", Episode: "1"},
			{IMDBID: "tt0903747", Season: "two", Episode: "1"},
		} {
			stub := &videotest.ProviderStub{}
			svc, _ := imdbService(t, "key", stub)
			if _, err := svc.Rating(ctx, p); !errors.Is(err, httpx.ErrValidation) {
				t.Errorf("%+v: err = %v, want ErrValidation", p, err)
			}
			if n := stub.CallCount(omdbPath); n != 0 {
				t.Errorf("%+v: OMDb was called", p)
			}
		}
	})

	t.Run("no key configured is a 404 and reaches nobody", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{}
		svc, _ := imdbService(t, "", stub)
		if _, err := svc.Rating(ctx, RatingParams{IMDBID: "tt0133093"}); !errors.Is(err, httpx.ErrNotFound) {
			t.Errorf("err = %v, want ErrNotFound", err)
		}
		if n := stub.CallCount(omdbPath); n != 0 {
			t.Error("OMDb was called without a key")
		}
	})
}
