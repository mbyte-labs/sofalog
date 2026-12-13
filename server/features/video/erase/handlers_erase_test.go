package erase

import (
	"net/http"
	"net/http/httptest"
	"testing"

	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
)

func doDelete(t *testing.T, svc *Service, userID, tokenID int64) *httptest.ResponseRecorder {
	t.Helper()
	mux := http.NewServeMux()
	NewHandler(svc).RegisterRoutes(mux)
	req := httptest.NewRequest("DELETE", "/api/v1/video/library", nil)
	ctx := httpx.WithUserID(req.Context(), userID)
	if tokenID != 0 {
		ctx = httpx.WithTokenID(ctx, tokenID)
	}
	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, req.WithContext(ctx))
	return rec
}

func TestDeleteLibraryRoute(t *testing.T) {
	svc := eraseService(t, Gates{})
	a := videotest.SeedUser(t, svc.DB, "a@example.com")
	movie := videotest.SeedMovie(t, svc.DB, 603, "The Matrix", nil, nil, `{}`).ID
	videotest.SeedWatch(t, svc.DB, a, "movie", movie, "2026-03-01T20:00:00Z")

	// A device token is refused before anything is removed.
	if rec := doDelete(t, svc, a, 7); rec.Code != http.StatusForbidden {
		t.Fatalf("with a device token: status = %d, want 403: %s", rec.Code, rec.Body)
	}
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_watch_history WHERE user_id = ?`, a); n != 1 {
		t.Fatalf("watches after the refusal = %d, want 1", n)
	}

	rec := doDelete(t, svc, a, 0)
	if rec.Code != http.StatusNoContent {
		t.Fatalf("status = %d, want 204: %s", rec.Code, rec.Body)
	}
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_watch_history WHERE user_id = ?`, a); n != 0 {
		t.Errorf("watches = %d, want none", n)
	}
}

func TestDeleteLibraryRouteConflict(t *testing.T) {
	svc := eraseService(t, Gates{Imports: gate(true)})
	a := videotest.SeedUser(t, svc.DB, "a@example.com")
	rec := doDelete(t, svc, a, 0)
	if rec.Code != http.StatusConflict {
		t.Fatalf("status = %d, want 409: %s", rec.Code, rec.Body)
	}
	if code := videotest.ErrorCode(t, rec); code != "conflict" {
		t.Errorf("error code = %q, want conflict", code)
	}
}
