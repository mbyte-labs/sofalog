package devicesync

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"

	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
)

// snapshotTestMux wires the route over one watched movie and one show with a
// rated, unwatched episode — enough for both lists to be non-empty and for an
// absent field to be observable.
func snapshotTestMux(t *testing.T) (*http.ServeMux, int64) {
	t.Helper()
	svc := syncService(t)
	user := videotest.SeedUser(t, svc.DB, "a@example.com")
	videotest.SeedWatch(t, svc.DB, user, "movie", movie(t, svc, 603, "The Matrix"), "2024-01-02T20:00:00Z")
	show := videotest.SeedShow(t, svc.DB, 1396, "Breaking Bad")
	videotest.SeedRating(t, svc.DB, user, "episode", episode(t, svc, show, 1, 1, 0), 8)

	mux := http.NewServeMux()
	NewHandler(svc).RegisterRoutes(mux)
	return mux, user
}

func doSnapshot(t *testing.T, mux *http.ServeMux, userID int64, query string) *httptest.ResponseRecorder {
	t.Helper()
	req := httptest.NewRequest("GET", "/api/v1/video/sync/snapshot"+query, nil)
	req = req.WithContext(httpx.WithUserID(req.Context(), userID))
	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, req)
	return rec
}

func TestGetSnapshotServesTheDocument(t *testing.T) {
	mux, user := snapshotTestMux(t)
	rec := doSnapshot(t, mux, user, "")
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body %s", rec.Code, rec.Body)
	}

	var body struct {
		Revision string            `json:"revision"`
		Movies   []json.RawMessage `json:"movies"`
		Shows    []json.RawMessage `json:"shows"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatalf("decoding: %v", err)
	}
	if len(body.Revision) != 64 {
		t.Errorf("revision = %q, want 64 hex characters", body.Revision)
	}
	// Absent means not there: the names are the backup file's, and a field
	// with nothing to say is left out rather than sent as null or [].
	const wantMovie = `{"tmdbId":603,"title":"The Matrix","watches":["2024-01-02T20:00:00Z"]}`
	const wantShow = `{"tmdbId":1396,"title":"Breaking Bad",` +
		`"episodes":[{"season":1,"episode":1,"rating":{"value":8,"at":"2026-08-18T00:00:00Z"}}]}`
	if len(body.Movies) != 1 || string(body.Movies[0]) != wantMovie {
		t.Errorf("movies = %s, want [%s]", body.Movies, wantMovie)
	}
	if len(body.Shows) != 1 || string(body.Shows[0]) != wantShow {
		t.Errorf("shows = %s, want [%s]", body.Shows, wantShow)
	}
	if raw := rec.Body.String(); strings.Contains(raw, "null") {
		t.Errorf("the document carries a null: %s", raw)
	}
}

// A user with nothing still gets both lists by name.
func TestGetSnapshotOfNothingNamesBothLists(t *testing.T) {
	svc := syncService(t)
	user := videotest.SeedUser(t, svc.DB, "a@example.com")
	mux := http.NewServeMux()
	NewHandler(svc).RegisterRoutes(mux)

	rec := doSnapshot(t, mux, user, "")
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200", rec.Code)
	}
	for _, want := range []string{`"movies":[]`, `"shows":[]`} {
		if !strings.Contains(rec.Body.String(), want) {
			t.Errorf("body %s lacks %s", rec.Body, want)
		}
	}
}

func revisionOf(t *testing.T, rec *httptest.ResponseRecorder) string {
	t.Helper()
	var body struct {
		Revision string `json:"revision"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatalf("decoding: %v", err)
	}
	return body.Revision
}

// Offering the current revision back answers 204 with no body at all; any
// other value — stale, malformed, empty — is answered in full, never refused.
func TestGetSnapshotAnswersNoBodyWhenUnchanged(t *testing.T) {
	mux, user := snapshotTestMux(t)
	revision := revisionOf(t, doSnapshot(t, mux, user, ""))

	rec := doSnapshot(t, mux, user, "?revision="+revision)
	if rec.Code != http.StatusNoContent {
		t.Fatalf("status = %d, want 204; body %s", rec.Code, rec.Body)
	}
	if rec.Body.Len() != 0 {
		t.Errorf("a 204 carried a body: %s", rec.Body)
	}

	for _, stale := range []string{"", "nonsense", strings.Repeat("0", 64), "'; --"} {
		rec := doSnapshot(t, mux, user, "?revision="+url.QueryEscape(stale))
		if rec.Code != http.StatusOK {
			t.Errorf("revision %q: status = %d, want 200", stale, rec.Code)
			continue
		}
		if got := revisionOf(t, rec); got != revision {
			t.Errorf("revision %q: answered revision %s, want %s", stale, got, revision)
		}
	}
}
