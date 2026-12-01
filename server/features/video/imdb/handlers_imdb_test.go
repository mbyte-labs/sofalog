package imdb

import (
	"net/http"
	"net/http/httptest"
	"testing"

	"mbyte.ro/sofalog/features/video/videotest"
)

func TestGetIMDbRating(t *testing.T) {
	t.Parallel()
	stub := &videotest.ProviderStub{Bodies: map[string]string{omdbPath: matrixBody}}
	svc, _ := imdbService(t, "key", stub)
	mux := http.NewServeMux()
	NewHandler(svc).RegisterRoutes(mux)

	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, httptest.NewRequest("GET", "/api/v1/video/imdb-rating?imdb_id=tt0133093", nil))
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d: %s", rec.Code, rec.Body)
	}
	if want := `{"rating":8.7,"votes":2134567,"fetched_at":"2026-12-01T12:00:00Z"}`; rec.Body.String() != want+"\n" {
		t.Errorf("body = %s, want %s", rec.Body, want)
	}

	rec = httptest.NewRecorder()
	mux.ServeHTTP(rec, httptest.NewRequest("GET", "/api/v1/video/imdb-rating?imdb_id=nope", nil))
	if rec.Code != http.StatusUnprocessableEntity {
		t.Errorf("status = %d, want 422", rec.Code)
	}
}
