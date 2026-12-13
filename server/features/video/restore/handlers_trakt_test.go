package restore

import (
	"encoding/json"
	"fmt"
	"net/http"
	"testing"
	"time"

	"mbyte.ro/sofalog/features/video/videotest"
)

const traktRoute = "/api/v1/video/restore/trakt"

func TestTraktRestoreHandlers(t *testing.T) {
	t.Parallel()
	// An export whose one entry can never be taken: nothing to resolve, so the
	// job finishes at once, and the report still has something to say.
	skipOnly := func(t *testing.T) string {
		return string(traktZip(t, map[string]string{
			"user-profile.json": `{"username": "someone"}`,
			"ratings-seasons.json": fmt.Sprintf(
				`[{"rated_at": "%s", "rating": 8, "type": "season", "season": {"number": 2}, %s}]`, t2, traktBB),
		}))
	}

	t.Run("GET before any start is a 404", func(t *testing.T) {
		t.Parallel()
		mux, userID := trackingTestMux(t, &videotest.ProviderStub{})
		rec := videotest.DoTracking(t, mux, userID, "GET", traktRoute, "")
		if rec.Code != http.StatusNotFound {
			t.Fatalf("status = %d, want 404: %s", rec.Code, rec.Body)
		}
		if code := videotest.ErrorCode(t, rec); code != "not_found" {
			t.Errorf("code = %q, want not_found", code)
		}
	})

	t.Run("the preview reports an export and starts nothing", func(t *testing.T) {
		t.Parallel()
		mux, userID := trackingTestMux(t, &videotest.ProviderStub{})
		rec := videotest.DoTracking(t, mux, userID, "POST", traktRoute+"/preview", string(traktZip(t, traktAccount())))
		if rec.Code != http.StatusOK {
			t.Fatalf("status = %d, want 200: %s", rec.Code, rec.Body)
		}
		var wire map[string]any
		if err := json.Unmarshal(rec.Body.Bytes(), &wire); err != nil {
			t.Fatalf("body is not JSON: %v", err)
		}
		want := map[string]any{"username": "someone", "movies": 2.0, "shows": 1.0, "watches": 3.0, "ratings": 3.0,
			"watchlist": 1.0, "favorites": 1.0, "dropped": 1.0, "skipped": 1.0}
		for key, value := range want {
			if wire[key] != value {
				t.Errorf("%s = %v, want %v", key, wire[key], value)
			}
		}
		if len(wire) != len(want) {
			t.Errorf("preview = %s", rec.Body)
		}
		if rec := videotest.DoTracking(t, mux, userID, "GET", traktRoute, ""); rec.Code != http.StatusNotFound {
			t.Errorf("status after a preview = %d, want 404", rec.Code)
		}
	})

	t.Run("POST accepts an export and GET then reports it", func(t *testing.T) {
		t.Parallel()
		mux, userID := trackingTestMux(t, &videotest.ProviderStub{})
		rec := videotest.DoTracking(t, mux, userID, "POST", traktRoute+"?mode=merge", skipOnly(t))
		if rec.Code != http.StatusAccepted {
			t.Fatalf("status = %d, want 202: %s", rec.Code, rec.Body)
		}
		var job RestoreJob
		if err := json.Unmarshal(rec.Body.Bytes(), &job); err != nil {
			t.Fatalf("body is not JSON: %v", err)
		}
		if job.Kind != "trakt" || job.Progress.GroupsTotal != 0 || job.Report.SkippedTotal != 1 {
			t.Errorf("job = %+v", job)
		}

		deadline := time.Now().Add(5 * time.Second)
		for {
			rec = videotest.DoTracking(t, mux, userID, "GET", traktRoute, "")
			if rec.Code != http.StatusOK {
				t.Fatalf("status = %d, want 200: %s", rec.Code, rec.Body)
			}
			if err := json.Unmarshal(rec.Body.Bytes(), &job); err != nil {
				t.Fatalf("body is not JSON: %v", err)
			}
			if job.State != "running" || time.Now().After(deadline) {
				break
			}
			time.Sleep(10 * time.Millisecond)
		}
		if job.State != "done" || job.FinishedAt == nil {
			t.Errorf("job = %+v, want done", job)
		}
		if len(job.Report.Skipped) != 1 || job.Report.Skipped[0].Reason != "season_rating_unsupported" ||
			job.Report.Skipped[0].Title == nil || *job.Report.Skipped[0].Title != "Breaking Bad" {
			t.Errorf("skipped = %+v", job.Report.Skipped)
		}
		// The two other routes know nothing of it.
		for _, route := range []string{"/api/v1/video/restore/ticket-box", backupRoute} {
			if rec := videotest.DoTracking(t, mux, userID, "GET", route, ""); rec.Code != http.StatusNotFound {
				t.Errorf("%s status = %d, want 404: %s", route, rec.Code, rec.Body)
			}
		}
	})

	t.Run("what cannot be restored is a 422", func(t *testing.T) {
		t.Parallel()
		mux, userID := trackingTestMux(t, &videotest.ProviderStub{})
		for name, c := range map[string]struct{ path, body string }{
			"no mode":                    {traktRoute, skipOnly(t)},
			"an unknown mode":            {traktRoute + "?mode=replace", skipOnly(t)},
			"an overwrite with no title": {traktRoute + "?mode=overwrite", skipOnly(t)},
			"not a zip":                  {traktRoute + "?mode=merge", `{"schemaVersion": 5}`},
			"an empty body":              {traktRoute + "?mode=merge", ""},
			"a preview of no zip":        {traktRoute + "/preview", "hello"},
			"some other archive":         {traktRoute + "/preview", string(traktZip(t, map[string]string{"holiday.txt": "sun"}))},
		} {
			rec := videotest.DoTracking(t, mux, userID, "POST", c.path, c.body)
			if rec.Code != http.StatusUnprocessableEntity {
				t.Fatalf("%s: status = %d, want 422: %s", name, rec.Code, rec.Body)
			}
			if code := videotest.ErrorCode(t, rec); code != "validation" {
				t.Errorf("%s: code = %q, want validation", name, code)
			}
		}
		if rec := videotest.DoTracking(t, mux, userID, "GET", traktRoute, ""); rec.Code != http.StatusNotFound {
			t.Errorf("a refused start left a job: %d", rec.Code)
		}
	})
}
