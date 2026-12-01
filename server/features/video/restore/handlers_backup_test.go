package restore

import (
	"encoding/json"
	"net/http"
	"testing"
	"time"

	"mbyte.ro/sofalog/features/video/videotest"
)

const backupRoute = "/api/v1/video/sync/backup"

func TestBackupImportHandlers(t *testing.T) {
	t.Parallel()

	t.Run("GET before any start is a 404", func(t *testing.T) {
		t.Parallel()
		mux, userID := trackingTestMux(t, &videotest.ProviderStub{})
		rec := videotest.DoTracking(t, mux, userID, "GET", backupRoute, "")
		if rec.Code != http.StatusNotFound {
			t.Fatalf("status = %d, want 404: %s", rec.Code, rec.Body)
		}
		if code := videotest.ErrorCode(t, rec); code != "not_found" {
			t.Errorf("code = %q, want not_found", code)
		}
	})

	t.Run("POST accepts a backup and GET then reports it", func(t *testing.T) {
		t.Parallel()
		mux, userID := trackingTestMux(t, &videotest.ProviderStub{})
		// A file with one title that has no usable id: nothing to resolve, so
		// the job finishes at once, and the report still has something to say.
		rec := videotest.DoTracking(t, mux, userID, "POST", backupRoute,
			`{"format": "sofalog-backup", "schemaVersion": 1, "exportedAt": "2026-08-19T11:00:00Z", "appVersion": "1.0",
			  "movies": [{"title": "No id", "watches": ["2026-01-01T10:00:00Z"]}], "shows": []}`)
		if rec.Code != http.StatusAccepted {
			t.Fatalf("status = %d, want 202: %s", rec.Code, rec.Body)
		}
		var job RestoreJob
		if err := json.Unmarshal(rec.Body.Bytes(), &job); err != nil {
			t.Fatalf("body is not JSON: %v", err)
		}
		if job.Kind != "sofalog_backup" || job.Progress.GroupsTotal != 0 || job.Report.SkippedTotal != 1 {
			t.Errorf("job = %+v", job)
		}

		deadline := time.Now().Add(5 * time.Second)
		for {
			rec = videotest.DoTracking(t, mux, userID, "GET", backupRoute, "")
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
		// The additive counters are on the wire, and the skip keeps the kind
		// and the title the file gave.
		var wire struct {
			Report struct {
				CopiesInserted *int `json:"copies_inserted"`
				ShowsDropped   *int `json:"shows_dropped"`
				Skipped        []struct {
					Kind, Reason string
					Title        *string
				} `json:"skipped"`
			} `json:"report"`
		}
		if err := json.Unmarshal(rec.Body.Bytes(), &wire); err != nil {
			t.Fatalf("body is not JSON: %v", err)
		}
		if wire.Report.CopiesInserted == nil || wire.Report.ShowsDropped == nil {
			t.Errorf("report lacks copies_inserted / shows_dropped: %s", rec.Body)
		}
		if len(wire.Report.Skipped) != 1 || wire.Report.Skipped[0].Kind != "title" ||
			wire.Report.Skipped[0].Reason != "missing_tmdb_id" || wire.Report.Skipped[0].Title == nil {
			t.Errorf("skipped = %+v", wire.Report.Skipped)
		}

		// The Ticket Box route knows nothing of it.
		if rec := videotest.DoTracking(t, mux, userID, "GET", "/api/v1/video/restore/ticket-box", ""); rec.Code != http.StatusNotFound {
			t.Errorf("Ticket Box status = %d, want 404: %s", rec.Code, rec.Body)
		}
	})

	t.Run("malformed JSON is a 400", func(t *testing.T) {
		t.Parallel()
		mux, userID := trackingTestMux(t, &videotest.ProviderStub{})
		rec := videotest.DoTracking(t, mux, userID, "POST", backupRoute, `{`)
		if rec.Code != http.StatusBadRequest {
			t.Fatalf("status = %d, want 400: %s", rec.Code, rec.Body)
		}
		if code := videotest.ErrorCode(t, rec); code != "invalid_body" {
			t.Errorf("code = %q, want invalid_body", code)
		}
	})

	t.Run("a file that is not a backup is a 422", func(t *testing.T) {
		t.Parallel()
		mux, userID := trackingTestMux(t, &videotest.ProviderStub{})
		for name, body := range map[string]string{
			"a Ticket Box export": `{"schemaVersion": 5, "exportedAt": "x", "history": []}`,
			"a newer version":     `{"format": "sofalog-backup", "schemaVersion": 2}`,
			"an unknown field":    `{"format": "sofalog-backup", "schemaVersion": 1, "books": []}`,
		} {
			rec := videotest.DoTracking(t, mux, userID, "POST", backupRoute, body)
			if rec.Code != http.StatusUnprocessableEntity {
				t.Fatalf("%s: status = %d, want 422: %s", name, rec.Code, rec.Body)
			}
			if code := videotest.ErrorCode(t, rec); code != "validation" {
				t.Errorf("%s: code = %q, want validation", name, code)
			}
		}
	})
}
