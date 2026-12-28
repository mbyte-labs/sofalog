package restore

import (
	"encoding/json"
	"errors"
	"os"
	"slices"
	"testing"
	"time"

	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/httpx"
)

// The shared backup-restore fixtures (SPEC D-040): the Android app restores
// its own backup file on the device, and runs these same cases against the
// Kotlin reader and validator, so the two cannot drift. `files` is which
// documents are a backup at all; `validate` is which entries of one are
// skipped (kind, type and reason, in order) and which title groups remain,
// each with the number of entries it carries.
func TestBackupRestoreFixtures(t *testing.T) {
	t.Parallel()
	raw, err := os.ReadFile("../../../../fixtures/video-rules/backup-restore.json")
	if err != nil {
		t.Fatalf("reading fixtures: %v", err)
	}
	type skip struct {
		Kind   string `json:"kind"`
		Type   string `json:"type"`
		Reason string `json:"reason"`
	}
	type group struct {
		TMDBID  int64 `json:"tmdbId"`
		Entries int   `json:"entries"`
	}
	var file struct {
		Now       time.Time `json:"now"`
		CopyKinds []string  `json:"copy_kinds"`
		Files     []struct {
			Name    string          `json:"name"`
			File    json.RawMessage `json:"file"`
			Refused string          `json:"refused"`
		} `json:"files"`
		Validate []struct {
			Name   string          `json:"name"`
			Backup json.RawMessage `json:"backup"`
			Skips  []skip          `json:"skips"`
			Movies []group         `json:"movies"`
			Shows  []group         `json:"shows"`
			// The ids of the custom lists the plan keeps, in order (D-048);
			// absent for a case that names none.
			Lists []string `json:"lists"`
		} `json:"validate"`
	}
	if err := json.Unmarshal(raw, &file); err != nil {
		t.Fatalf("decoding fixtures: %v", err)
	}
	if len(file.Files) == 0 || len(file.Validate) == 0 {
		t.Fatal("no fixture cases")
	}
	// The fixture's kinds are the kinds: a kind added on one side only would
	// otherwise pass here and be refused by the other reader.
	if !slices.Equal(file.CopyKinds, common.CopyKinds) {
		t.Errorf("fixture copy_kinds = %v, the server's are %v", file.CopyKinds, common.CopyKinds)
	}

	for _, c := range file.Files {
		_, err := parseSofalogBackup(c.File)
		got := ""
		var refusal *backupRefusal
		switch {
		case err == nil:
		case errors.As(err, &refusal):
			got = refusal.code
			if !errors.Is(err, httpx.ErrValidation) {
				t.Errorf("%s: a refusal must be a validation error, got %v", c.Name, err)
			}
		default:
			t.Errorf("%s: unexpected error %v", c.Name, err)
		}
		if got != c.Refused {
			t.Errorf("%s: refused = %q, want %q (%v)", c.Name, got, c.Refused, err)
		}
	}

	for _, c := range file.Validate {
		doc, err := parseSofalogBackup(c.Backup)
		if err != nil {
			t.Fatalf("%s: parsing: %v", c.Name, err)
		}
		plan, skips := ValidateSofalogBackup(doc, file.Now, file.CopyKinds)

		got := make([]skip, 0, len(skips))
		for _, s := range skips {
			got = append(got, skip{s.Kind, s.Type, s.Reason})
		}
		if !slices.Equal(got, c.Skips) {
			t.Errorf("%s: skips\n got %+v\nwant %+v", c.Name, got, c.Skips)
		}
		movies := make([]group, 0, len(plan.movies))
		for _, g := range plan.movies {
			movies = append(movies, group{g.tmdbID, len(g.skips(""))})
		}
		shows := make([]group, 0, len(plan.shows))
		for _, g := range plan.shows {
			shows = append(shows, group{g.tmdbID, len(g.skips(""))})
		}
		lists := make([]string, 0, len(plan.lists))
		for _, l := range plan.lists {
			lists = append(lists, l.uid)
		}
		if !slices.Equal(lists, append([]string{}, c.Lists...)) {
			t.Errorf("%s: lists = %v, want %v", c.Name, lists, c.Lists)
		}
		if !slices.Equal(movies, c.Movies) || !slices.Equal(shows, c.Shows) {
			t.Errorf("%s: groups = movies %v shows %v, want movies %v shows %v", c.Name, movies, shows, c.Movies, c.Shows)
		}
	}
}
