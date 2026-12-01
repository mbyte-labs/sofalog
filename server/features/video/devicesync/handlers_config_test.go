package devicesync

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
	"mbyte.ro/sofalog/provider"
)

const (
	// testTokenID stands for "the request presented an API token": the
	// middleware stamps the token's id, and any non-zero one says so.
	testTokenID = 7
	// testSessionID is the secret a seeded TMDB link holds. No response may
	// ever contain it.
	testSessionID = "tmdb-session-never-leaves"
)

func configMux(svc *Service) *http.ServeMux {
	mux := http.NewServeMux()
	NewHandler(svc).RegisterRoutes(mux)
	return mux
}

// doConfig calls the route as the middleware would have left the request:
// the user's id always, the token's id only when one was presented (0 is a
// browser session).
func doConfig(t *testing.T, mux *http.ServeMux, userID, tokenID int64) *httptest.ResponseRecorder {
	t.Helper()
	req := httptest.NewRequest("GET", "/api/v1/video/sync/config", nil)
	ctx := httpx.WithUserID(req.Context(), userID)
	if tokenID != 0 {
		ctx = httpx.WithTokenID(ctx, tokenID)
	}
	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, req.WithContext(ctx))
	return rec
}

func TestGetConfigAnswersADevice(t *testing.T) {
	svc := syncService(t)
	svc.OMDb = provider.NewOMDb("omdb-test-key")
	user := videotest.SeedUser(t, svc.DB, "a@example.com")

	rec := doConfig(t, configMux(svc), user, testTokenID)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body %s", rec.Code, rec.Body)
	}
	// The body carries a key: nothing on the way may keep a copy.
	if got := rec.Header().Get("Cache-Control"); got != "no-store" {
		t.Errorf("Cache-Control = %q, want no-store", got)
	}
	if !strings.Contains(rec.Body.String(), `"omdbApiKey":"omdb-test-key"`) {
		t.Errorf("the server's OMDb key is not in the body: %s", rec.Body)
	}
}

// The one route that hands a key to a client answers a device token and
// nothing else: a browser session is a 403 and learns nothing, the key least
// of all.
func TestGetConfigRefusesASession(t *testing.T) {
	svc := syncService(t)
	svc.OMDb = provider.NewOMDb("omdb-test-key")
	user := videotest.SeedUser(t, svc.DB, "a@example.com")
	videotest.SeedTMDBLink(t, svc.DB, user, videotest.TMDBLink{Username: "mihai", SessionID: testSessionID})

	rec := doConfig(t, configMux(svc), user, 0)
	if rec.Code != http.StatusForbidden {
		t.Fatalf("status = %d, want 403; body %s", rec.Code, rec.Body)
	}
	if code := videotest.ErrorCode(t, rec); code != "forbidden" {
		t.Errorf("error code = %q, want forbidden", code)
	}
	for _, secret := range []string{"omdb-test-key", "mihai", testSessionID} {
		if strings.Contains(rec.Body.String(), secret) {
			t.Errorf("a refused session was told %q: %s", secret, rec.Body)
		}
	}
}
