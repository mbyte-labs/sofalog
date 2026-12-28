package devicesync

import (
	"encoding/json"
	"os"
	"reflect"
	"testing"

	"mbyte.ro/sofalog/features/video/common"
)

// The shared backup-document fixtures (SPEC D-040): the snapshot is "in the
// backup file's shape", and that file is written by the Android app's Kotlin
// fold (buildBackup), which runs these same cases (BackupFixturesTest). Flat
// rows in, the two title lists out — compared as JSON, so a field renamed,
// reordered into a different list position, or sent as null instead of left
// out fails here or there.
func TestBackupDocumentFixtures(t *testing.T) {
	raw, err := os.ReadFile("../../../../fixtures/video-rules/backup-document.json")
	if err != nil {
		t.Fatalf("reading the shared fixture: %v", err)
	}
	var file struct {
		Cases []struct {
			Name string          `json:"name"`
			Rows snapshotRows    `json:"rows"`
			Want json.RawMessage `json:"want"`
		} `json:"cases"`
	}
	if err := json.Unmarshal(raw, &file); err != nil {
		t.Fatalf("decoding the shared fixture: %v", err)
	}
	if len(file.Cases) == 0 {
		t.Fatal("the shared fixture holds no cases")
	}

	for _, c := range file.Cases {
		t.Run(c.Name, func(t *testing.T) {
			movies, shows, lists := foldSnapshot(c.Rows)
			// A case written before custom lists (D-048) names no `lists`:
			// its rows hold none, and the two title lists are the document.
			var doc any = struct {
				Movies []common.BackupMovie `json:"movies"`
				Shows  []common.BackupShow  `json:"shows"`
			}{movies, shows}
			if len(lists) > 0 {
				doc = struct {
					Movies []common.BackupMovie `json:"movies"`
					Shows  []common.BackupShow  `json:"shows"`
					Lists  []common.BackupList  `json:"lists"`
				}{movies, shows, lists}
			}
			encoded, err := json.Marshal(doc)
			if err != nil {
				t.Fatalf("encoding: %v", err)
			}
			var got, want any
			if err := json.Unmarshal(encoded, &got); err != nil {
				t.Fatalf("decoding the result: %v", err)
			}
			if err := json.Unmarshal(c.Want, &want); err != nil {
				t.Fatalf("decoding want: %v", err)
			}
			if !reflect.DeepEqual(got, want) {
				t.Errorf("document differs\n got: %s\nwant: %s", encoded, c.Want)
			}
		})
	}
}
