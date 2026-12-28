package devicesync

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
)

func doBackupFile(t *testing.T, mux *http.ServeMux, userID int64) *httptest.ResponseRecorder {
	t.Helper()
	req := httptest.NewRequest("GET", "/api/v1/video/backup", nil)
	req = req.WithContext(httpx.WithUserID(req.Context(), userID))
	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, req)
	return rec
}

// The download is the snapshot's two lists under the app's envelope, named
// for the user's own day, and carries nothing the app's strict reader refuses.
func TestGetBackupFileServesTheAppsFile(t *testing.T) {
	mux, user := snapshotTestMux(t)
	rec := doBackupFile(t, mux, user)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body %s", rec.Code, rec.Body)
	}
	if got, want := rec.Header().Get("Content-Disposition"), `attachment; filename="sofalog-backup-2026-08-18.json"`; got != want {
		t.Errorf("Content-Disposition = %q, want %q", got, want)
	}

	var body map[string]json.RawMessage
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatalf("decoding: %v", err)
	}
	keys := make([]string, 0, len(body))
	for k := range body {
		keys = append(keys, k)
	}
	if len(body) != 6 {
		t.Errorf("keys = %v, want format, schemaVersion, exportedAt, movies, shows, lists", keys)
	}
	for k, want := range map[string]string{
		"format":        `"sofalog-backup"`,
		"schemaVersion": `2`,
		"lists":         `[]`,
		"exportedAt":    `"2026-08-18T12:00:00Z"`,
		"movies":        `[{"tmdbId":603,"title":"The Matrix","watches":["2024-01-02T20:00:00Z"]}]`,
	} {
		if string(body[k]) != want {
			t.Errorf("%s = %s, want %s", k, body[k], want)
		}
	}
	if strings.Contains(rec.Body.String(), "revision") {
		t.Errorf("the file carries the snapshot's revision: %s", rec.Body)
	}
}

// The file's name is the user's day, not the server's: at 12:00 UTC it is
// already tomorrow in Kiritimati.
func TestGetBackupFileIsNamedForTheUsersDay(t *testing.T) {
	svc := syncService(t)
	user := videotest.SeedUser(t, svc.DB, "a@example.com")
	videotest.SetUserTimezone(t, svc.DB, user, "Pacific/Kiritimati")
	mux := http.NewServeMux()
	NewHandler(svc).RegisterRoutes(mux)

	rec := doBackupFile(t, mux, user)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body %s", rec.Code, rec.Body)
	}
	if got, want := rec.Header().Get("Content-Disposition"), `attachment; filename="sofalog-backup-2026-08-19.json"`; got != want {
		t.Errorf("Content-Disposition = %q, want %q", got, want)
	}
	// An empty library is still a file with both lists named.
	for _, want := range []string{`"movies":[]`, `"shows":[]`} {
		if !strings.Contains(rec.Body.String(), want) {
			t.Errorf("body %s lacks %s", rec.Body, want)
		}
	}
}
