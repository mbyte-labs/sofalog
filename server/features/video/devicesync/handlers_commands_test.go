package devicesync

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"mbyte.ro/sofalog/features/video/videotest"
)

func commandsTestMux(t *testing.T) (*http.ServeMux, *Service, int64) {
	t.Helper()
	svc, _ := commandService(t, bothTitles())
	user := videotest.SeedUser(t, svc.DB, "alice")
	mux := http.NewServeMux()
	NewHandler(svc).RegisterRoutes(mux)
	return mux, svc, user
}

func postCommands(t *testing.T, mux *http.ServeMux, userID int64, body string) *httptest.ResponseRecorder {
	t.Helper()
	return videotest.DoTracking(t, mux, userID, "POST", "/api/v1/video/sync/commands", body)
}

func TestPostCommandsAnswersEachCommandByID(t *testing.T) {
	mux, svc, user := commandsTestMux(t)
	body := `{"commands":[` +
		cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`) + `,` +
		cmd("c2", "rate", movie603+`,"rating":11,"at":"2026-08-02T09:00:00Z"`) + `,` +
		// A field this server has never heard of rides along untouched.
		cmd("c3", "watchlistAdd", movie603+`,"at":"2026-07-01T08:00:00Z","colour":"teal"`) +
		`]}`

	rec := postCommands(t, mux, user, body)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body %s", rec.Code, rec.Body)
	}
	// Only the fields with something to say: no reason on an applied command.
	got := strings.TrimSpace(rec.Body.String())
	const wantPrefix = `{"results":[{"id":"c1","status":"applied"},{"id":"c2","status":"refused","reason":"validation","message":"`
	const wantSuffix = `"},{"id":"c3","status":"applied"}]}`
	if !strings.HasPrefix(got, wantPrefix) || !strings.HasSuffix(got, wantSuffix) {
		t.Fatalf("body = %s", got)
	}
	if n := watchRows(t, svc, user); n != 1 {
		t.Errorf("watch rows = %d, want 1", n)
	}

	// A refused command is still a 200: the status is the request's, and the
	// request was fine. Sent again, nothing runs twice.
	rec = postCommands(t, mux, user, body)
	if rec.Code != http.StatusOK {
		t.Fatalf("replay status = %d, want 200; body %s", rec.Code, rec.Body)
	}
	if got := rec.Body.String(); !strings.Contains(got, `{"id":"c1","status":"alreadyApplied"}`) ||
		!strings.Contains(got, `{"id":"c3","status":"alreadyApplied"}`) {
		t.Errorf("replay body = %s", got)
	}
	if n := watchRows(t, svc, user); n != 1 {
		t.Errorf("watch rows after the replay = %d, want 1", n)
	}
}

func TestPostCommandsOfNothingNamesTheList(t *testing.T) {
	mux, _, user := commandsTestMux(t)
	for _, body := range []string{`{"commands":[]}`, `{}`} {
		rec := postCommands(t, mux, user, body)
		if rec.Code != http.StatusOK {
			t.Fatalf("%s: status = %d, want 200; body %s", body, rec.Code, rec.Body)
		}
		if got := strings.TrimSpace(rec.Body.String()); got != `{"results":[]}` {
			t.Errorf("%s: body = %s, want an empty list, never null", body, got)
		}
	}
}

// The app is usually the newer side. A field it added beside `commands` must
// not fail the request — refused, the same body would be sent at every sync
// and nothing the app queued would ever apply.
func TestPostCommandsIgnoresAnUnknownEnvelopeField(t *testing.T) {
	mux, svc, user := commandsTestMux(t)
	body := `{"device":"pixel","commands":[` +
		cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`) + `],"sentAt":"2026-08-19T12:00:00Z"}`

	rec := postCommands(t, mux, user, body)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body %s", rec.Code, rec.Body)
	}
	if got := strings.TrimSpace(rec.Body.String()); got != `{"results":[{"id":"c1","status":"applied"}]}` {
		t.Errorf("body = %s", got)
	}
	if n := watchRows(t, svc, user); n != 1 {
		t.Errorf("watch rows = %d, want 1", n)
	}
}

func TestPostCommandsRefusesAMalformedRequest(t *testing.T) {
	mux, svc, user := commandsTestMux(t)
	cases := []struct {
		name, body string
		status     int
		code       string
	}{
		{"not JSON", `{"commands":`, http.StatusBadRequest, "invalid_body"},
		{"trailing data", `{"commands":[]}{"commands":[]}`, http.StatusBadRequest, "invalid_body"},
		{"not an object", `[]`, http.StatusBadRequest, "invalid_body"},
		{"commands of the wrong kind", `{"commands":{}}`, http.StatusBadRequest, "invalid_body"},
		{"a command with no id", `{"commands":[{"type":"watch"}]}`, http.StatusUnprocessableEntity, "validation"},
		{"an id used twice", `{"commands":[` +
			cmd("c1", "watch", movie603+`,"at":"2026-08-01T20:00:00Z"`) + `,` +
			cmd("c1", "unrate", movie603) + `]}`, http.StatusUnprocessableEntity, "validation"},
	}
	for _, tt := range cases {
		t.Run(tt.name, func(t *testing.T) {
			rec := postCommands(t, mux, user, tt.body)
			if rec.Code != tt.status {
				t.Fatalf("status = %d, want %d; body %s", rec.Code, tt.status, rec.Body)
			}
			if code := videotest.ErrorCode(t, rec); code != tt.code {
				t.Errorf("error code = %q, want %q", code, tt.code)
			}
		})
	}
	if n := watchRows(t, svc, user); n != 0 {
		t.Errorf("watch rows = %d, want 0 — a refused request applies nothing", n)
	}
}
