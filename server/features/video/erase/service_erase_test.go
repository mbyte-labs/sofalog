package erase

import (
	"context"
	"errors"
	"testing"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/features/video/devicesync"
	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
)

// eraseService is a Service over a fresh SQLite file with no provider client:
// the delete is a local write, and reaching TMDB would panic rather than pass.
func eraseService(t *testing.T, gates Gates) *Service {
	t.Helper()
	return NewService(&common.Core{Now: videotest.FixedClock, DB: videotest.DB(t), WatchRegion: videotest.WatchRegion}, gates)
}

type gate bool

func (g gate) ImportRunning(int64) bool { return bool(g) }
func (g gate) PullRunning(int64) bool   { return bool(g) }

func exec(t *testing.T, database *db.DB, query string, args ...any) {
	t.Helper()
	err := database.InTx(context.Background(), func(tx db.Tx) error {
		_, err := tx.Exec(context.Background(), query, args...)
		return err
	})
	if err != nil {
		t.Fatalf("seeding: %v", err)
	}
}

// seedLibrary gives the user a row in every library table, plus the three
// things the delete must leave: a TMDB link, a device command on the ledger
// and (shared) catalog rows.
func seedLibrary(t *testing.T, database *db.DB, user int64, movie, show, episode int64) {
	t.Helper()
	const at = "2026-03-01T20:00:00Z"
	videotest.SeedWatch(t, database, user, "movie", movie, at)
	videotest.SeedWatch(t, database, user, "episode", episode, at)
	exec(t, database, `INSERT INTO user_movie_states (user_id, movie_id, status, updated_at) VALUES (?, ?, 'watched', ?)`, user, movie, at)
	videotest.SeedShowStatus(t, database, user, show, "dropped")
	videotest.SeedRating(t, database, user, "movie", movie, 8)
	videotest.SeedRating(t, database, user, "episode", episode, 7)
	videotest.SeedWatchlist(t, database, user, "show", show, at)
	videotest.SeedFavorite(t, database, user, "movie", movie, at)
	videotest.SeedCopy(t, database, user, "movie", movie, "bluray")
	list := videotest.SeedCustomList(t, database, user, "Heists", "title", "asc")
	videotest.SeedCustomListItem(t, database, user, list, "movie", movie, at, 1)
	videotest.SeedTMDBLink(t, database, user, videotest.TMDBLink{Username: "bob", SessionID: "s", SetupDone: true,
		Sync: common.TMDBSyncKinds{Ratings: true, Watchlist: true, Favorites: true}})
	exec(t, database, `INSERT INTO user_tmdb_sync (user_id, kind, target_type, target_id, op, rating, created_at, updated_at)
		VALUES (?, 'rating', 'movie', ?, 'set', 8, ?, ?)`, user, movie, at, at)
	exec(t, database, `INSERT INTO user_sync_commands (user_id, command_id, outcome, recorded_at) VALUES (?, 'c1', 'applied', ?)`, user, at)
}

func libraryRows(t *testing.T, database *db.DB, user int64) map[string]int {
	t.Helper()
	out := map[string]int{}
	for _, table := range common.LibraryTables {
		out[table] = videotest.CountRows(t, database, `SELECT COUNT(*) FROM `+table+` WHERE user_id = ?`, user)
	}
	return out
}

func TestDeleteLibraryRemovesOnlyThisUsersLibrary(t *testing.T) {
	svc := eraseService(t, Gates{})
	a := videotest.SeedUser(t, svc.DB, "a@example.com")
	b := videotest.SeedUser(t, svc.DB, "b@example.com")
	movie := videotest.SeedMovie(t, svc.DB, 603, "The Matrix", nil, nil, `{}`).ID
	show := videotest.SeedShow(t, svc.DB, 10, "Show")
	episode := videotest.SeedEpisode(t, svc.DB, show, 1, 1, videotest.Ptr("2026-01-01"))
	seedLibrary(t, svc.DB, a, movie, show, episode)
	seedLibrary(t, svc.DB, b, movie, show, episode)
	before := libraryRows(t, svc.DB, b)
	for table, n := range before {
		if n == 0 {
			t.Fatalf("the seed left %s empty: the test would prove nothing about it", table)
		}
	}

	if err := svc.DeleteLibrary(context.Background(), a, false); err != nil {
		t.Fatalf("DeleteLibrary: %v", err)
	}

	for table, n := range libraryRows(t, svc.DB, a) {
		if n != 0 {
			t.Errorf("%s still holds %d of the user's rows", table, n)
		}
	}
	for table, n := range libraryRows(t, svc.DB, b) {
		if n != before[table] {
			t.Errorf("%s: the other user has %d rows, had %d", table, n, before[table])
		}
	}
	for _, q := range []string{
		`SELECT COUNT(*) FROM user_tmdb_accounts WHERE user_id = ?`,
		`SELECT COUNT(*) FROM user_sync_commands WHERE user_id = ?`,
	} {
		if n := videotest.CountRows(t, svc.DB, q, a); n != 1 {
			t.Errorf("%s = %d, want the row kept", q, n)
		}
	}
	for _, table := range []string{"movies", "shows", "episodes"} {
		if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM `+table); n != 1 {
			t.Errorf("%s has %d rows, want the catalog untouched", table, n)
		}
	}
}

// Nothing is pushed to TMDB: the queue is emptied, never filled with removals.
func TestDeleteLibraryEnqueuesNothingForTMDB(t *testing.T) {
	svc := eraseService(t, Gates{})
	a := videotest.SeedUser(t, svc.DB, "a@example.com")
	movie := videotest.SeedMovie(t, svc.DB, 603, "The Matrix", nil, nil, `{}`).ID
	show := videotest.SeedShow(t, svc.DB, 10, "Show")
	episode := videotest.SeedEpisode(t, svc.DB, show, 1, 1, nil)
	seedLibrary(t, svc.DB, a, movie, show, episode)

	if err := svc.DeleteLibrary(context.Background(), a, false); err != nil {
		t.Fatalf("DeleteLibrary: %v", err)
	}
	if rows := videotest.SyncRows(t, svc.DB, a); len(rows) != 0 {
		t.Errorf("outbox = %v, want empty", rows)
	}
}

func TestDeleteLibraryIsRefusedWhileAJobRuns(t *testing.T) {
	for name, gates := range map[string]Gates{
		"file import": {Imports: gate(true), Pulls: gate(false)},
		"TMDB pull":   {Imports: gate(false), Pulls: gate(true)},
	} {
		t.Run(name, func(t *testing.T) {
			svc := eraseService(t, gates)
			a := videotest.SeedUser(t, svc.DB, "a@example.com")
			movie := videotest.SeedMovie(t, svc.DB, 603, "The Matrix", nil, nil, `{}`).ID
			videotest.SeedWatch(t, svc.DB, a, "movie", movie, "2026-03-01T20:00:00Z")

			err := svc.DeleteLibrary(context.Background(), a, false)
			if !errors.Is(err, httpx.ErrConflict) {
				t.Fatalf("err = %v, want a conflict", err)
			}
			if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_watch_history WHERE user_id = ?`, a); n != 1 {
				t.Errorf("watches = %d, want nothing removed", n)
			}
		})
	}
}

func TestDeleteLibraryOfNothingSucceeds(t *testing.T) {
	svc := eraseService(t, Gates{})
	a := videotest.SeedUser(t, svc.DB, "a@example.com")
	if err := svc.DeleteLibrary(context.Background(), a, false); err != nil {
		t.Fatalf("DeleteLibrary on an empty library: %v", err)
	}
}

// A linked phone learns of the delete from the snapshot alone: its revision is
// a hash of the content, so the emptied library is a new one (D-040).
func TestDeleteLibraryChangesTheDeviceSnapshot(t *testing.T) {
	svc := eraseService(t, Gates{})
	a := videotest.SeedUser(t, svc.DB, "a@example.com")
	movie := videotest.SeedMovie(t, svc.DB, 603, "The Matrix", nil, nil, `{}`).ID
	videotest.SeedWatch(t, svc.DB, a, "movie", movie, "2026-03-01T20:00:00Z")
	sync := devicesync.NewService(svc.Core, devicesync.Writers{}, nil)
	ctx := context.Background()

	before, err := sync.Snapshot(ctx, a, "")
	if err != nil || before == nil || len(before.Movies) != 1 {
		t.Fatalf("snapshot before = %+v, %v; want one movie", before, err)
	}
	if err := svc.DeleteLibrary(ctx, a, false); err != nil {
		t.Fatalf("DeleteLibrary: %v", err)
	}
	after, err := sync.Snapshot(ctx, a, before.Revision)
	if err != nil {
		t.Fatalf("snapshot after: %v", err)
	}
	if after == nil {
		t.Fatal("snapshot after = unchanged: the phone would keep the deleted library")
	}
	if len(after.Movies) != 0 || len(after.Shows) != 0 {
		t.Errorf("snapshot after = %d movies, %d shows; want none", len(after.Movies), len(after.Shows))
	}
}
