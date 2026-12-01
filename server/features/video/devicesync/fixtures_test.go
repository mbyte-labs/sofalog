package devicesync

import (
	"context"
	"encoding/json"
	"testing"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/provider"
)

// syncService is a Service over a fresh SQLite file with the fixed clock and
// no provider client — the snapshot is a local read, and reaching TMDB would
// panic here rather than pass.
func syncService(t *testing.T) *Service {
	t.Helper()
	return &Service{Core: &common.Core{Now: videotest.FixedClock, DB: videotest.DB(t), WatchRegion: videotest.WatchRegion}}
}

// withJellyfin makes the library scan own the jellyfin copy kind (D-033). The
// client is only asked whether it is configured; nothing here calls it.
func withJellyfin(svc *Service) {
	svc.Jellyfin = provider.NewJellyfin("http://jellyfin.test", "key")
}

// snapshotFor returns the user's full snapshot, failing the test on an error
// or on "unchanged" — no revision is offered, so there is always one.
func snapshotFor(t *testing.T, svc *Service, userID int64) *Snapshot {
	t.Helper()
	snapshot, err := svc.Snapshot(context.Background(), userID, "")
	if err != nil {
		t.Fatalf("Snapshot: %v", err)
	}
	if snapshot == nil {
		t.Fatal("Snapshot = nil without a revision offered")
	}
	return snapshot
}

// titlesJSON renders the snapshot's two lists exactly as they are served and
// hashed, so a test can state a whole document on one line.
func titlesJSON(t *testing.T, s *Snapshot) string {
	t.Helper()
	body, err := json.Marshal(struct {
		Movies []common.BackupMovie `json:"movies"`
		Shows  []common.BackupShow  `json:"shows"`
	}{s.Movies, s.Shows})
	if err != nil {
		t.Fatalf("encoding the snapshot: %v", err)
	}
	return string(body)
}

func exec(t *testing.T, database *db.DB, q string, args ...any) {
	t.Helper()
	err := database.InTx(context.Background(), func(tx db.Tx) error {
		_, err := tx.Exec(context.Background(), q, args...)
		return err
	})
	if err != nil {
		t.Fatalf("%s: %v", q, err)
	}
}

func movie(t *testing.T, svc *Service, tmdbID int64, title string) int64 {
	t.Helper()
	return videotest.SeedMovie(t, svc.DB, tmdbID, title, nil, nil, `{}`).ID
}

// season seeds the season row a copy hangs off.
func season(t *testing.T, svc *Service, showID, showTMDBID int64, number int) int64 {
	t.Helper()
	return videotest.SeedSeasonSnapshot(t, svc.DB, showID, showTMDBID, number, nil, `{}`)
}

// episode seeds one episode; tmdbID 0 leaves episodes.tmdb_id NULL, as a row
// whose season document names no id.
func episode(t *testing.T, svc *Service, showID int64, seasonNumber, number int, tmdbID int64) int64 {
	t.Helper()
	id := videotest.SeedEpisode(t, svc.DB, showID, seasonNumber, number, nil)
	if tmdbID != 0 {
		exec(t, svc.DB, `UPDATE episodes SET tmdb_id = ? WHERE id = ?`, tmdbID, id)
	}
	return id
}

// drop writes a dropped state row at an instant of the test's choosing.
func drop(t *testing.T, svc *Service, userID, showID int64, at string) {
	t.Helper()
	videotest.SeedShowStatus(t, svc.DB, userID, showID, "dropped")
	exec(t, svc.DB, `UPDATE user_show_states SET updated_at = ? WHERE user_id = ? AND show_id = ?`, at, userID, showID)
}
