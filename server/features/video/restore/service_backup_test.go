package restore

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/features/video/devicesync"
	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
	"mbyte.ro/sofalog/provider"
)

// The backup-file importer (D-040). The clock is detailsService's: 12:00 UTC
// on 2026-08-19.

const (
	t1 = "2026-01-01T10:00:00Z"
	t2 = "2026-02-01T10:00:00Z"
	t3 = "2026-03-01T10:00:00Z"
)

// backupDoc wraps title groups in the file's envelope.
func backupDoc(movies, shows string) json.RawMessage {
	return json.RawMessage(fmt.Sprintf(
		`{"format": "sofalog-backup", "schemaVersion": 1, "movies": [%s], "shows": [%s]}`, movies, shows))
}

// runImport drives the import synchronously against svc and returns the final
// snapshot — the runner is bypassed, so nothing here is asynchronous.
func runImport(t *testing.T, svc *Service, userID int64, raw json.RawMessage) RestoreJob {
	t.Helper()
	now := svc.Now().UTC()
	plan, skips, err := svc.planBackupImport(raw, now)
	if err != nil {
		t.Fatalf("planBackupImport: %v", err)
	}
	job := newJob(restoreKindSofalogBackup, now, plan, skips)
	svc.RunBackupImport(context.Background(), userID, plan, job)
	snap := job.Snapshot()
	if snap.State != restoreStateDone {
		t.Fatalf("job = %+v", snap)
	}
	return snap
}

func execSQL(t *testing.T, database *db.DB, q string, args ...any) {
	t.Helper()
	err := database.InTx(context.Background(), func(tx db.Tx) error {
		_, err := tx.Exec(context.Background(), q, args...)
		return err
	})
	if err != nil {
		t.Fatalf("%s: %v", q, err)
	}
}

// stateTables is every table a user's video state lives in, each with the
// columns that say everything about a row — the watch log's ids included,
// because "the same file twice changes nothing" means them too.
var stateTables = []string{
	`SELECT 'watch', user_id, id, target_type, target_id, watched_at, watch_type FROM user_watch_history ORDER BY id`,
	`SELECT 'rating', user_id, target_type, target_id, rating, updated_at FROM user_video_ratings ORDER BY user_id, target_type, target_id`,
	`SELECT 'watchlist', user_id, target_type, target_id, added_at FROM user_video_watchlist ORDER BY user_id, target_type, target_id`,
	`SELECT 'favorite', user_id, target_type, target_id, added_at FROM user_video_favorites ORDER BY user_id, target_type, target_id`,
	`SELECT 'copy', user_id, target_type, target_id, kind, added_at FROM user_video_copies ORDER BY user_id, target_type, target_id, kind`,
	`SELECT 'show_state', user_id, show_id, status, updated_at FROM user_show_states ORDER BY user_id, show_id`,
	`SELECT 'movie_state', user_id, movie_id, status, updated_at FROM user_movie_states ORDER BY user_id, movie_id`,
	`SELECT 'outbox', user_id, kind, target_type, target_id, op, rating FROM user_tmdb_sync ORDER BY user_id, kind, target_type, target_id`,
}

// allState dumps every user's whole video state as text, one row per line.
func allState(t *testing.T, database *db.DB) string {
	t.Helper()
	var b strings.Builder
	for _, q := range stateTables {
		rows, err := database.Read(context.Background(), q)
		if err != nil {
			t.Fatalf("%s: %v", q, err)
		}
		cols, _ := rows.Columns()
		for rows.Next() {
			vals := make([]any, len(cols))
			ptrs := make([]any, len(cols))
			for i := range vals {
				ptrs[i] = &vals[i]
			}
			if err := rows.Scan(ptrs...); err != nil {
				t.Fatalf("scanning %s: %v", q, err)
			}
			for _, v := range vals {
				if raw, ok := v.([]byte); ok {
					v = string(raw)
				}
				fmt.Fprintf(&b, "%v|", v)
			}
			b.WriteByte('\n')
		}
		if err := rows.Err(); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
		rows.Close()
	}
	return b.String()
}

func stringAt(t *testing.T, database *db.DB, q string, args ...any) string {
	t.Helper()
	var out string
	if err := database.ReadRow(context.Background(), q, args...).Scan(&out); err != nil {
		t.Fatalf("%s: %v", q, err)
	}
	return out
}

// seedBreakingBad is a tracked show with a pilot and a four-episode second
// season, all aired, whose stored season documents carry TMDB's episode ids —
// so the resolver finds an episode by id as well as by position. It returns
// the show's id, its episodes by "SxE", and its seasons by number.
func seedBreakingBad(t *testing.T, svc *Service) (int64, map[string]int64, map[int]int64) {
	t.Helper()
	showID := videotest.SeedShow(t, svc.DB, 1396, "Breaking Bad")
	seasons := map[int]int64{
		1: videotest.SeedSeasonSnapshot(t, svc.DB, showID, 1396, 1, nil,
			`{"episodes": [{"id": 62085, "episode_number": 1}]}`),
		2: videotest.SeedSeasonSnapshot(t, svc.DB, showID, 1396, 2, nil,
			`{"episodes": [{"id": 62091, "episode_number": 1}, {"id": 62092, "episode_number": 2},
			               {"id": 62094, "episode_number": 3}, {"id": 62095, "episode_number": 4}]}`),
	}
	aired := videotest.Ptr("2009-03-08")
	episodes := map[string]int64{"1x1": videotest.SeedEpisode(t, svc.DB, showID, 1, 1, aired)}
	for n := 1; n <= 4; n++ {
		episodes[fmt.Sprintf("2x%d", n)] = videotest.SeedEpisode(t, svc.DB, showID, 2, n, aired)
	}
	return showID, episodes, seasons
}

func seedMatrix(t *testing.T, svc *Service) int64 {
	t.Helper()
	return videotest.SeedMovie(t, svc.DB, 603, "The Matrix", nil, nil, `{"external_ids": {}, "images": {}}`).ID
}

func TestBackupImportReplacesAMovie(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	bob := videotest.SeedUser(t, svc.DB, "bob")
	movie := seedMatrix(t, svc)
	other := videotest.SeedMovie(t, svc.DB, 27205, "Inception", nil, nil, `{"external_ids": {}, "images": {}}`).ID

	// A show and an episode whose local ids are the movie's own (D-013): the
	// pair identifies a target, so nothing of theirs may move.
	showID, episodes, _ := seedBreakingBad(t, svc)
	if showID != movie || episodes["1x1"] != movie {
		t.Fatalf("fixture: movie %d, show %d, episode %d must share an id", movie, showID, episodes["1x1"])
	}
	videotest.SeedWatch(t, svc.DB, alice, "episode", episodes["1x1"], t1)
	videotest.SeedRating(t, svc.DB, alice, "show", showID, 4)
	videotest.SeedWatchlist(t, svc.DB, alice, "show", showID, t1)

	kept := videotest.SeedWatch(t, svc.DB, alice, "movie", movie, t1)
	execSQL(t, svc.DB, `UPDATE user_watch_history SET watch_type = 'checkin' WHERE id = ?`, kept)
	videotest.SeedWatch(t, svc.DB, alice, "movie", movie, t2)
	videotest.SeedRating(t, svc.DB, alice, "movie", movie, 7)
	videotest.SeedWatchlist(t, svc.DB, alice, "movie", movie, t1)
	videotest.SeedFavorite(t, svc.DB, alice, "movie", movie, t1)
	videotest.SeedCopy(t, svc.DB, alice, "movie", movie, "dvd")
	videotest.SeedCopy(t, svc.DB, alice, "movie", movie, "bluray")
	// What the file does not name, and what is not this user's.
	videotest.SeedWatch(t, svc.DB, alice, "movie", other, t1)
	videotest.SeedWatch(t, svc.DB, bob, "movie", movie, t2)
	videotest.SeedRating(t, svc.DB, bob, "movie", movie, 3)
	untouched := func() string {
		all := allState(t, svc.DB)
		var keep []string
		for _, line := range strings.Split(all, "\n") {
			mine := strings.Contains(line, fmt.Sprintf("|%d|", alice)) && strings.Contains(line, "|movie|"+fmt.Sprint(movie)+"|")
			if !mine && !strings.HasPrefix(line, "movie_state|") {
				keep = append(keep, line)
			}
		}
		return strings.Join(keep, "\n")
	}
	before := untouched()

	job := runImport(t, svc, alice, backupDoc(fmt.Sprintf(`{"tmdbId": 603, "title": "The Matrix",
		"watches": ["%s", "%s"],
		"rating": {"value": 9, "at": "%s"},
		"favoriteAt": "%s",
		"copies": [{"kind": "bluray", "addedAt": "2026-08-19T12:00:00Z"}, {"kind": "uhd", "addedAt": "%s"}]}`,
		t1, t3, t3, t2, t3), ""))

	r := job.Report
	if r.HistoryInserted != 1 || r.HistoryReplaced != 1 || r.RatingsUpserted != 1 ||
		r.WatchlistInserted != 0 || r.FavoritesInserted != 0 || r.CopiesInserted != 1 || r.SkippedTotal != 0 {
		t.Errorf("report = %+v", r)
	}
	if job.Kind != "sofalog_backup" || r.MoviesTotal != 1 || r.MoviesMaterialised != 0 {
		t.Errorf("job = %+v", job)
	}

	// The watch the file agrees with is the SAME row, provenance and all.
	if got := stringAt(t, svc.DB, `SELECT watch_type FROM user_watch_history WHERE id = ?`, kept); got != "checkin" {
		t.Errorf("kept watch's type = %q, want checkin", got)
	}
	wantRows := []struct{ q, want string }{
		{`SELECT GROUP_CONCAT(watched_at || '/' || watch_type, ',') FROM (SELECT watched_at, watch_type FROM user_watch_history
			WHERE user_id = ? AND target_type = 'movie' AND target_id = ? ORDER BY watched_at)`, t1 + "/checkin," + t3 + "/watch"},
		{`SELECT rating || '@' || updated_at FROM user_video_ratings WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`, "9@" + t3},
		{`SELECT added_at FROM user_video_favorites WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`, t2},
		{`SELECT GROUP_CONCAT(kind, ',') FROM (SELECT kind FROM user_video_copies
			WHERE user_id = ? AND target_type = 'movie' AND target_id = ? ORDER BY kind)`, "bluray,uhd"},
	}
	for _, c := range wantRows {
		if got := stringAt(t, svc.DB, c.q, alice, movie); got != c.want {
			t.Errorf("%s\n got %q\nwant %q", c.q, got, c.want)
		}
	}
	if n := videotest.CountRows(t, svc.DB,
		`SELECT COUNT(*) FROM user_video_watchlist WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`, alice, movie); n != 0 {
		t.Errorf("the watchlist row the file lacks is still there")
	}
	if st := videotest.MovieStatus(t, svc.DB, alice, movie); st != "watched" {
		t.Errorf("status = %q, want watched", st)
	}
	if after := untouched(); after != before {
		t.Errorf("rows outside the title changed\nbefore:\n%s\nafter:\n%s", before, after)
	}
}

func TestBackupImportEmptiesWhatTheFileLacks(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	movie := seedMatrix(t, svc)
	videotest.SeedWatch(t, svc.DB, alice, "movie", movie, t1)
	videotest.SeedRating(t, svc.DB, alice, "movie", movie, 7)
	execSQL(t, svc.DB, `INSERT INTO user_movie_states (user_id, movie_id, status, updated_at) VALUES (?, ?, 'watched', ?)`, alice, movie, t1)

	job := runImport(t, svc, alice, backupDoc(fmt.Sprintf(`{"tmdbId": 603, "favoriteAt": "%s"}`, t2), ""))
	if job.Report.HistoryReplaced != 1 || job.Report.FavoritesInserted != 1 {
		t.Errorf("report = %+v", job.Report)
	}
	for _, table := range []string{"user_watch_history", "user_video_ratings", "user_movie_states"} {
		if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM `+table+` WHERE user_id = ?`, alice); n != 0 {
			t.Errorf("%s still holds %d rows", table, n)
		}
	}
}

// richFile is one movie and one show with every kind of entry the file can
// carry — the state the idempotence and round-trip tests build and then
// expect to stay put.
func richFile() json.RawMessage {
	return backupDoc(fmt.Sprintf(`{"tmdbId": 603, "title": "The Matrix", "watches": ["%[1]s", "%[1]s", "%[2]s"],
		"rating": {"value": 9, "at": "%[2]s"}, "watchlistAt": "%[1]s", "favoriteAt": "%[2]s",
		"copies": [{"kind": "bluray", "addedAt": "%[1]s"}, {"kind": "jellyfin", "addedAt": "%[3]s"}]}`, t1, t2, t3),
		fmt.Sprintf(`{"tmdbId": 1396, "title": "Breaking Bad", "rating": {"value": 10, "at": "%[1]s"},
		"watchlistAt": "%[2]s", "favoriteAt": "%[1]s", "droppedAt": "%[3]s",
		"episodes": [
			{"tmdbId": 62085, "season": 1, "episode": 1, "watches": ["%[1]s", "%[2]s"], "rating": {"value": 8, "at": "%[2]s"}},
			{"tmdbId": 62094, "season": 2, "episode": 3, "watches": ["%[3]s"]},
			{"season": 2, "episode": 4, "rating": {"value": 6, "at": "%[3]s"}}],
		"seasonCopies": [{"season": 1, "kind": "dvd", "addedAt": "%[1]s"}, {"season": 2, "kind": "dvd", "addedAt": "%[2]s"}]}`, t1, t2, t3))
}

func TestBackupImportTwiceChangesNothing(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	seedMatrix(t, svc)
	seedBreakingBad(t, svc)
	videotest.SeedTMDBLink(t, svc.DB, alice, videotest.TMDBLink{Username: "alice", SessionID: "s", SetupDone: true,
		Sync: common.TMDBSyncKinds{Ratings: true, Watchlist: true, Favorites: true}})

	first := runImport(t, svc, alice, richFile())
	r := first.Report
	if r.HistoryInserted != 6 || r.RatingsUpserted != 4 || r.WatchlistInserted != 2 || r.FavoritesInserted != 2 ||
		r.CopiesInserted != 4 || r.ShowsDropped != 1 || r.SkippedTotal != 0 {
		t.Fatalf("first report = %+v", r)
	}
	// The worker would have sent and deleted these; an empty outbox is what
	// the second run must leave empty.
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_tmdb_sync WHERE user_id = ?`, alice); n != 8 {
		t.Fatalf("first run queued %d rows, want 8 (4 ratings, 2 watchlist, 2 favorites)", n)
	}
	execSQL(t, svc.DB, `DELETE FROM user_tmdb_sync`)
	state := allState(t, svc.DB)

	*svcClock(svc) = svc.Now().Add(48 * time.Hour) // a later day: nothing may be re-stamped
	second := runImport(t, svc, alice, richFile())
	r = second.Report
	if r.HistoryInserted != 0 || r.HistoryReplaced != 0 || r.RatingsUpserted != 0 || r.WatchlistInserted != 0 ||
		r.FavoritesInserted != 0 || r.CopiesInserted != 0 || r.ShowsDropped != 0 {
		t.Errorf("second report = %+v, want nothing written", r)
	}
	if after := allState(t, svc.DB); after != state {
		t.Errorf("the same file twice changed something\nbefore:\n%s\nafter:\n%s", state, after)
	}
}

// svcClock swaps the service's clock for one the test can move.
func svcClock(svc *Service) *time.Time {
	now := svc.Now()
	svc.Now = func() time.Time { return now }
	return &now
}

func TestBackupImportOfTheServersOwnSnapshotChangesNothing(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	seedMatrix(t, svc)
	seedBreakingBad(t, svc)
	runImport(t, svc, alice, richFile())

	sync := devicesync.NewService(svc.Core, devicesync.Writers{}, nil)
	snapshot, err := sync.Snapshot(context.Background(), alice, "")
	if err != nil || snapshot == nil {
		t.Fatalf("Snapshot = %v, %v", snapshot, err)
	}
	// The file the web's Settings page downloads (D-043).
	backup, _, err := sync.BackupFile(context.Background(), alice)
	if err != nil {
		t.Fatalf("BackupFile: %v", err)
	}
	file, err := json.Marshal(backup)
	if err != nil {
		t.Fatalf("encoding the backup file: %v", err)
	}
	state := allState(t, svc.DB)

	job := runImport(t, svc, alice, file)
	if job.Report.SkippedTotal != 0 || job.Report.MoviesTotal != 1 || job.Report.ShowsTotal != 1 {
		t.Errorf("report = %+v", job.Report)
	}
	if after := allState(t, svc.DB); after != state {
		t.Errorf("the server's own snapshot changed its state\nbefore:\n%s\nafter:\n%s", state, after)
	}
	again, err := sync.Snapshot(context.Background(), alice, snapshot.Revision)
	if err != nil || again != nil {
		t.Errorf("the revision moved: %v, %v", again, err)
	}
}

// One account's downloaded file restored into another (D-043) gives the second
// account the same state: its own download then holds the same title groups.
func TestBackupFileRestoresIntoAnotherAccount(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	seedMatrix(t, svc)
	seedBreakingBad(t, svc)
	runImport(t, svc, alice, richFile())
	bob := videotest.SeedUser(t, svc.DB, "bob")

	sync := devicesync.NewService(svc.Core, devicesync.Writers{}, nil)
	download := func(userID int64) devicesync.BackupFile {
		t.Helper()
		file, _, err := sync.BackupFile(context.Background(), userID)
		if err != nil {
			t.Fatalf("BackupFile: %v", err)
		}
		return file
	}
	aliceFile := download(alice)
	raw, err := json.Marshal(aliceFile)
	if err != nil {
		t.Fatalf("encoding: %v", err)
	}

	job := runImport(t, svc, bob, raw)
	if job.Report.SkippedTotal != 0 {
		t.Errorf("report = %+v, want nothing skipped", job.Report)
	}
	want, _ := json.Marshal(struct{ M, S any }{aliceFile.Movies, aliceFile.Shows})
	bobFile := download(bob)
	got, _ := json.Marshal(struct{ M, S any }{bobFile.Movies, bobFile.Shows})
	if string(got) != string(want) {
		t.Errorf("bob's state after the restore\n got %s\nwant %s", got, want)
	}
}

func TestBackupImportQueuesOnlyWhatChangedForTMDB(t *testing.T) {
	t.Parallel()
	const stored = "2026-08-18T00:00:00Z" // videotest.SeedRating's updated_at
	movies := func(t *testing.T, svc *Service, alice int64) map[string]int64 {
		ids := map[string]int64{}
		for i, name := range []string{"new", "changed", "redated", "same", "absent"} {
			ids[name] = videotest.SeedMovie(t, svc.DB, int64(i+1), name, nil, nil, `{"external_ids": {}, "images": {}}`).ID
		}
		for _, name := range []string{"changed", "redated", "same", "absent"} {
			videotest.SeedRating(t, svc.DB, alice, "movie", ids[name], 7)
		}
		// Lists: "changed" is on both with another date, "absent" is on both
		// and the file drops it, "new" joins both.
		for _, name := range []string{"changed", "absent"} {
			videotest.SeedWatchlist(t, svc.DB, alice, "movie", ids[name], t1)
			videotest.SeedFavorite(t, svc.DB, alice, "movie", ids[name], t1)
		}
		return ids
	}
	file := backupDoc(fmt.Sprintf(`
		{"tmdbId": 1, "rating": {"value": 9, "at": "%[1]s"}, "watchlistAt": "%[1]s", "favoriteAt": "%[1]s"},
		{"tmdbId": 2, "rating": {"value": 8, "at": "%[1]s"}, "watchlistAt": "%[2]s", "favoriteAt": "%[2]s"},
		{"tmdbId": 3, "rating": {"value": 7, "at": "%[1]s"}},
		{"tmdbId": 4, "rating": {"value": 7, "at": "%[3]s"}},
		{"tmdbId": 5, "watches": ["%[1]s"]}`, t1, t2, stored), "")

	all := common.TMDBSyncKinds{Ratings: true, Watchlist: true, Favorites: true}
	cases := []struct {
		name string
		link *videotest.TMDBLink
		want []string // "<key> <op>"
	}{
		{"a working link hears of new and changed values only",
			&videotest.TMDBLink{Username: "a", SessionID: "s", SetupDone: true, Sync: all},
			[]string{"movie:new set 9", "movie:changed set 8", "watchlist/movie:new set", "favorite/movie:new set"}},
		{"a kind switched off is not queued",
			&videotest.TMDBLink{Username: "a", SessionID: "s", SetupDone: true, Sync: common.TMDBSyncKinds{Favorites: true}},
			[]string{"favorite/movie:new set"}},
		{"a broken link hears nothing",
			&videotest.TMDBLink{Username: "a", SessionID: "s", SetupDone: true, Sync: all, Broken: true}, nil},
		{"no link hears nothing", nil, nil},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			svc, alice := restoreService(t, &videotest.ProviderStub{})
			ids := movies(t, svc, alice)
			if c.link != nil {
				videotest.SeedTMDBLink(t, svc.DB, alice, *c.link)
			}
			job := runImport(t, svc, alice, file)
			if job.Report.RatingsUpserted != 3 || job.Report.WatchlistInserted != 1 || job.Report.FavoritesInserted != 1 {
				t.Errorf("report = %+v", job.Report)
			}

			names := map[int64]string{}
			for name, id := range ids {
				names[id] = name
			}
			outbox := videotest.SyncRows(t, svc.DB, alice)
			got := map[string]bool{}
			for key, row := range outbox {
				// Keys end in the local id; name the movie instead.
				cut := strings.LastIndex(key, ":")
				var id int64
				fmt.Sscan(key[cut+1:], &id)
				line := key[:cut+1] + names[id] + " " + row.Op
				if row.Rating != nil {
					line += fmt.Sprintf(" %d", *row.Rating)
				}
				got[line] = true
				if row.Op != "set" {
					t.Errorf("the import queued a %q for %s — it never removes on TMDB", row.Op, key)
				}
			}
			if len(got) != len(c.want) {
				t.Errorf("outbox = %v, want %v", got, c.want)
			}
			for _, w := range c.want {
				if !got[w] {
					t.Errorf("outbox = %v, missing %q", got, w)
				}
			}

			// The local rows follow the file whatever TMDB is told.
			rating := func(name string) string {
				return stringAt(t, svc.DB, `SELECT rating || '@' || updated_at FROM user_video_ratings
					WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`, alice, ids[name])
			}
			if rating("redated") != "7@"+t1 || rating("same") != "7@"+stored || rating("changed") != "8@"+t1 {
				t.Errorf("ratings = redated %s, same %s, changed %s", rating("redated"), rating("same"), rating("changed"))
			}
			if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_video_ratings
				WHERE user_id = ? AND target_id = ?`, alice, ids["absent"]); n != 0 {
				t.Errorf("the rating the file lacks is still there")
			}
			if at := stringAt(t, svc.DB, `SELECT added_at FROM user_video_watchlist
				WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`, alice, ids["changed"]); at != t2 {
				t.Errorf("re-dated watchlist row = %s, want %s", at, t2)
			}
			for _, table := range []string{"user_video_watchlist", "user_video_favorites"} {
				if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM `+table+`
					WHERE user_id = ? AND target_id = ?`, alice, ids["absent"]); n != 0 {
					t.Errorf("%s: the row the file lacks is still there", table)
				}
			}
		})
	}
}

func TestBackupImportShowStatusAndDrop(t *testing.T) {
	t.Parallel()
	const dropAt = "2026-05-05T05:05:05Z"
	everyEpisode := fmt.Sprintf(`"episodes": [
		{"season": 1, "episode": 1, "watches": ["%[1]s"]}, {"season": 2, "episode": 1, "watches": ["%[1]s"]},
		{"season": 2, "episode": 2, "watches": ["%[1]s"]}, {"season": 2, "episode": 3, "watches": ["%[1]s"]},
		{"season": 2, "episode": 4, "watches": ["%[1]s"]}]`, t1)
	pilot := fmt.Sprintf(`"episodes": [{"season": 1, "episode": 1, "watches": ["%s"]}]`, t1)

	cases := []struct {
		name string
		// seed is the state before: watch the pilot, and/or a stored status.
		watchPilot bool
		status     string
		show       string
		wantStatus string // "" = no state row
		wantAt     string // the state row's updated_at, when it matters
		wantDrops  int
	}{
		{name: "every aired episode watched is watched",
			show: everyEpisode, wantStatus: "watched"},
		{name: "a started show is watching",
			show: pilot, wantStatus: "watching"},
		{name: "a file that empties the log leaves no state row",
			watchPilot: true, status: "watching",
			show: fmt.Sprintf(`"favoriteAt": "%s"`, t1), wantStatus: ""},
		{name: "the drop is stamped with the file's instant",
			show: pilot + fmt.Sprintf(`, "droppedAt": "%s"`, dropAt), wantStatus: "dropped", wantAt: dropAt, wantDrops: 1},
		{name: "a drop with no watch left creates the row",
			show: fmt.Sprintf(`"droppedAt": "%s"`, dropAt), wantStatus: "dropped", wantAt: dropAt, wantDrops: 1},
		{name: "a show dropped here and not in the file is recomputed",
			watchPilot: true, status: "dropped",
			show: everyEpisode, wantStatus: "watched"},
		{name: "a show dropped here and not in the file, with nothing watched, has no row",
			status: "dropped",
			show:   fmt.Sprintf(`"favoriteAt": "%s"`, t1), wantStatus: ""},
		{name: "a drop at another instant is re-stamped, the log untouched",
			watchPilot: true, status: "dropped",
			show: pilot + fmt.Sprintf(`, "droppedAt": "%s"`, dropAt), wantStatus: "dropped", wantAt: dropAt, wantDrops: 1},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			svc, alice := restoreService(t, &videotest.ProviderStub{})
			showID, episodes, _ := seedBreakingBad(t, svc)
			var seeded int64
			if c.watchPilot {
				seeded = videotest.SeedWatch(t, svc.DB, alice, "episode", episodes["1x1"], t1)
			}
			if c.status != "" {
				videotest.SeedShowStatus(t, svc.DB, alice, showID, c.status)
			}

			job := runImport(t, svc, alice, backupDoc("", `{"tmdbId": 1396, `+c.show+`}`))
			if got := videotest.ShowStatus(t, svc.DB, alice, showID); got != c.wantStatus {
				t.Errorf("status = %q, want %q", got, c.wantStatus)
			}
			if job.Report.ShowsDropped != c.wantDrops {
				t.Errorf("shows_dropped = %d, want %d", job.Report.ShowsDropped, c.wantDrops)
			}
			if c.wantAt != "" {
				if at := stringAt(t, svc.DB, `SELECT updated_at FROM user_show_states WHERE user_id = ? AND show_id = ?`,
					alice, showID); at != c.wantAt {
					t.Errorf("state row stamped %s, want %s", at, c.wantAt)
				}
			}
			if c.watchPilot && strings.Contains(c.show, `"season": 1, "episode": 1`) {
				if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_watch_history WHERE id = ?`, seeded); n != 1 {
					t.Errorf("the pilot's watch row was rewritten")
				}
			}
		})
	}
}

func TestBackupImportReplacesAShow(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	showID, episodes, seasons := seedBreakingBad(t, svc)
	special := videotest.SeedEpisode(t, svc.DB, showID, 0, 1, videotest.Ptr("2009-01-01"))
	specials := videotest.SeedSeasonSnapshot(t, svc.DB, showID, 1396, 0, nil, `{"episodes": []}`)

	// Before: a special and S2E1 watched, three episodes rated, copies on
	// Specials and season 1.
	videotest.SeedWatch(t, svc.DB, alice, "episode", special, t1)
	videotest.SeedWatch(t, svc.DB, alice, "episode", episodes["2x1"], t1)
	videotest.SeedRating(t, svc.DB, alice, "episode", episodes["2x1"], 5)
	videotest.SeedRating(t, svc.DB, alice, "episode", episodes["2x2"], 6)
	videotest.SeedRating(t, svc.DB, alice, "show", showID, 6)
	videotest.SeedCopy(t, svc.DB, alice, "season", specials, "dvd")
	videotest.SeedCopy(t, svc.DB, alice, "season", seasons[1], "dvd")

	// The file: S2E3 by a stale position but TMDB's id, S2E1 kept, a rating
	// on S2E2 kept and one on S2E4 added, a copy of season 2.
	job := runImport(t, svc, alice, backupDoc("", fmt.Sprintf(`{"tmdbId": 1396,
		"episodes": [
			{"tmdbId": 62094, "season": 0, "episode": 401, "watches": ["%[2]s"]},
			{"season": 2, "episode": 1, "watches": ["%[1]s"]},
			{"season": 2, "episode": 2, "rating": {"value": 6, "at": "2026-08-18T00:00:00Z"}},
			{"season": 2, "episode": 4, "rating": {"value": 10, "at": "%[2]s"}}],
		"seasonCopies": [{"season": 2, "kind": "bluray", "addedAt": "%[1]s"}]}`, t1, t2)))

	r := job.Report
	if r.HistoryInserted != 1 || r.HistoryReplaced != 1 || r.RatingsUpserted != 1 || r.CopiesInserted != 1 || r.SkippedTotal != 0 {
		t.Errorf("report = %+v", r)
	}
	watched := stringAt(t, svc.DB, `SELECT GROUP_CONCAT(target_id, ',') FROM (SELECT target_id FROM user_watch_history
		WHERE user_id = ? AND target_type = 'episode' ORDER BY target_id)`, alice)
	if want := fmt.Sprintf("%d,%d", episodes["2x1"], episodes["2x3"]); watched != want {
		t.Errorf("watched episodes = %s, want %s (S2E1 and S2E3)", watched, want)
	}
	rated := stringAt(t, svc.DB, `SELECT GROUP_CONCAT(target_type || ':' || target_id || '=' || rating, ',') FROM (
		SELECT target_type, target_id, rating FROM user_video_ratings WHERE user_id = ? ORDER BY target_type, target_id)`, alice)
	if want := fmt.Sprintf("episode:%d=6,episode:%d=10", episodes["2x2"], episodes["2x4"]); rated != want {
		t.Errorf("ratings = %s, want %s", rated, want)
	}
	copies := stringAt(t, svc.DB, `SELECT GROUP_CONCAT(target_id || ':' || kind, ',') FROM user_video_copies WHERE user_id = ?`, alice)
	if want := fmt.Sprintf("%d:bluray", seasons[2]); copies != want {
		t.Errorf("copies = %s, want %s", copies, want)
	}
	if st := videotest.ShowStatus(t, svc.DB, alice, showID); st != "watching" {
		t.Errorf("status = %q, want watching", st)
	}
}

func TestBackupImportRefreshesASeasonItDoesNotHold(t *testing.T) {
	t.Parallel()
	file := func(episode int) json.RawMessage {
		return backupDoc("", fmt.Sprintf(`{"tmdbId": 1396,
			"episodes": [{"season": 2, "episode": %d, "watches": ["%[2]s"]},
			             {"season": 2, "episode": 1, "rating": {"value": 8, "at": "%[2]s"}}],
			"seasonCopies": [{"season": 2, "kind": "dvd", "addedAt": "%[2]s"}]}`, episode, t1))
	}
	// The show is tracked with its first season only, as it was before TMDB
	// listed the second.
	seed := func(t *testing.T, svc *Service) int64 {
		showID := videotest.SeedShow(t, svc.DB, 1396, "Breaking Bad")
		videotest.SeedSeasonSnapshot(t, svc.DB, showID, 1396, 1, nil, `{"episodes": [{"id": 62085, "episode_number": 1}]}`)
		videotest.SeedEpisode(t, svc.DB, showID, 1, 1, videotest.Ptr("2008-01-20"))
		return showID
	}

	t.Run("one fetch for the season, then everything in it lands", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Bodies: map[string]string{"/3/tv/1396": videotest.ShowWithSeasonBody}}
		svc, alice := restoreService(t, stub)
		seed(t, svc)

		job := runImport(t, svc, alice, file(3))
		r := job.Report
		if r.HistoryInserted != 1 || r.RatingsUpserted != 1 || r.CopiesInserted != 1 || r.SkippedTotal != 0 {
			t.Errorf("report = %+v", r)
		}
		if n := stub.CallCount("/3/tv/1396"); n != 1 {
			t.Errorf("TMDB was asked %d times, want once for the one season", n)
		}
		if r.ShowsMaterialised != 0 {
			t.Errorf("a season refresh is not a materialised show: %+v", r)
		}
	})

	t.Run("an episode TMDB does not list either is skipped with its hint", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Bodies: map[string]string{"/3/tv/1396": videotest.ShowWithSeasonBody}}
		svc, alice := restoreService(t, stub)
		seed(t, svc)

		job := runImport(t, svc, alice, file(9))
		r := job.Report
		if r.HistoryInserted != 0 || r.RatingsUpserted != 1 || r.SkippedTotal != 1 || r.SkippedByReason[common.SkipEpisodeNotFound] != 1 {
			t.Fatalf("report = %+v", r)
		}
		sk := r.Skipped[0]
		if sk.Hint == nil || *sk.Hint != hintPastSeasonEnd || sk.TMDBLastEpisode == nil || *sk.TMDBLastEpisode != 4 ||
			sk.Title == nil || *sk.Title != "Breaking Bad" {
			t.Errorf("skip = %+v", sk)
		}
		if n := stub.CallCount("/3/tv/1396"); n != 1 {
			t.Errorf("TMDB was asked %d times, want once", n)
		}
	})

	t.Run("a recent entry TMDB does not list is not listed yet, and not found a day on", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Bodies: map[string]string{"/3/tv/1396": videotest.ShowWithSeasonBody}}
		svc, alice := restoreService(t, stub)
		seed(t, svc)
		// The file's entries were stamped two hours ago: TMDB may simply not
		// have handed this server the episode yet.
		stamped, err := time.Parse(time.RFC3339, t1)
		if err != nil {
			t.Fatal(err)
		}
		clock := svcClock(svc)
		*clock = stamped.Add(2 * time.Hour)
		doc := backupDoc("", fmt.Sprintf(`{"tmdbId": 1396,
			"episodes": [{"season": 2, "episode": 9, "watches": ["%[1]s"], "rating": {"value": 7, "at": "%[1]s"}},
			             {"season": 2, "episode": 1, "watches": ["%[1]s"]}],
			"seasonCopies": [{"season": 7, "kind": "dvd", "addedAt": "%[1]s"}]}`, t1))

		r := runImport(t, svc, alice, doc).Report
		// The watch, the rating and the copy of a season TMDB does not list.
		if r.SkippedByReason[skipNotListedYet] != 3 || r.SkippedTotal != 3 || r.HistoryInserted != 1 {
			t.Fatalf("report = %+v", r)
		}
		for _, sk := range r.Skipped {
			if sk.Hint != nil || sk.Title == nil || *sk.Title != "Breaking Bad" {
				t.Errorf("skip = %+v: want the show's title and no not-found hint", sk)
			}
		}

		// Past the grace the same entries are positions TMDB does not list.
		*clock = stamped.Add(common.NotListedGrace)
		r = runImport(t, svc, alice, doc).Report
		if r.SkippedByReason[common.SkipEpisodeNotFound] != 2 || r.SkippedByReason[skipSeasonNotFound] != 1 || r.SkippedTotal != 3 {
			t.Errorf("report a day on = %+v", r)
		}
	})

	t.Run("with TMDB down the entries are skipped and the job still finishes", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Errs: map[string]error{"/3/tv/1396": videotest.ErrTimeout}}
		svc, alice := restoreService(t, stub)
		showID := seed(t, svc)
		videotest.SeedFavorite(t, svc.DB, alice, "show", showID, t1)

		job := runImport(t, svc, alice, file(3))
		r := job.Report
		// Not "not found": TMDB was never heard on this season, and the app
		// reads provider_unavailable as "upload again before pulling".
		if r.SkippedByReason[common.SkipProviderUnavailable] != 3 || r.SkippedTotal != 3 {
			t.Errorf("report = %+v", r)
		}
		for _, sk := range r.Skipped {
			if sk.Hint != nil || sk.Title == nil || *sk.Title != "Breaking Bad" {
				t.Errorf("skip = %+v: want the show's title and no not-found hint", sk)
			}
		}
		// The group was still written: what it lacks is gone.
		if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_video_favorites WHERE user_id = ?`, alice); n != 0 {
			t.Errorf("the favorite the file lacks is still there")
		}
	})

	t.Run("a season the open breaker never asked about is unavailable too", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Errs: map[string]error{
			"/3/movie/1": videotest.ErrTimeout, "/3/movie/2": videotest.ErrTimeout, "/3/movie/3": videotest.ErrTimeout,
		}, Bodies: map[string]string{"/3/tv/1396": videotest.ShowWithSeasonBody}}
		svc, alice := restoreService(t, stub)
		seed(t, svc)

		// Movies run first: three outages open the breaker before the show.
		var movies []string
		for _, id := range []int{1, 2, 3} {
			movies = append(movies, fmt.Sprintf(`{"tmdbId": %d, "watches": ["%s"]}`, id, t1))
		}
		show := fmt.Sprintf(`{"tmdbId": 1396, "episodes": [{"season": 1, "episode": 1, "watches": ["%[1]s"]},
			{"season": 2, "episode": 3, "watches": ["%[1]s"]}]}`, t1)
		job := runImport(t, svc, alice, backupDoc(strings.Join(movies, ","), show))
		r := job.Report
		if r.SkippedByReason[common.SkipMovieUnavailable] != 3 || r.SkippedByReason[common.SkipProviderUnavailable] != 1 ||
			r.SkippedTotal != 4 || r.HistoryInserted != 1 {
			t.Errorf("report = %+v", r)
		}
		if n := stub.CallCount("/3/tv/1396"); n != 0 {
			t.Errorf("the open breaker still asked TMDB %d times", n)
		}
	})

	t.Run("a show fetched whole a moment ago is not asked again", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Bodies: map[string]string{"/3/tv/1396": videotest.ShowWithSeasonBody}}
		svc, alice := restoreService(t, stub)

		job := runImport(t, svc, alice, backupDoc("", fmt.Sprintf(`{"tmdbId": 1396,
			"episodes": [{"season": 9, "episode": 9, "watches": ["%[1]s"]}, {"season": 2, "episode": 1, "watches": ["%[1]s"]}]}`, t1)))
		if job.Report.ShowsMaterialised != 1 || job.Report.HistoryInserted != 1 || job.Report.SkippedByReason[common.SkipEpisodeNotFound] != 1 {
			t.Errorf("report = %+v", job.Report)
		}
		materialising := stub.CallCount("/3/tv/1396")

		// Now it is held; the same unknown season costs exactly one more call.
		runImport(t, svc, alice, backupDoc("", fmt.Sprintf(`{"tmdbId": 1396,
			"episodes": [{"season": 9, "episode": 9, "watches": ["%[1]s"]}, {"season": 2, "episode": 1, "watches": ["%[1]s"]}]}`, t1)))
		if n := stub.CallCount("/3/tv/1396"); n != materialising+1 {
			t.Errorf("calls went %d → %d, want one more", materialising, n)
		}
	})
}

// The position is a fallback, and not one to take while a refresh could still
// settle it: here the server lists S2E3 under another episode's id, and the
// one the file names is nowhere. Taken by position the watch would be handed
// back to the phone under the stale id — on a different episode there.
func TestBackupImportRefreshesAStalePositionBeforeTrustingIt(t *testing.T) {
	t.Parallel()
	const from = `{"episode_number": 3, "name": "Break-In",`
	current := strings.Replace(videotest.ShowWithSeasonBody, from, `{"id": 62087, "episode_number": 3, "name": "Break-In",`, 1)
	if current == videotest.ShowWithSeasonBody {
		t.Fatal("the show body no longer has the S2E3 line this test rewrites")
	}
	file := backupDoc("", fmt.Sprintf(`{"tmdbId": 1396,
		"episodes": [{"tmdbId": 62087, "season": 2, "episode": 3, "watches": ["%s"]}]}`, t1))
	// Season 2 as the server last fetched it: S2E3 was another episode then.
	seed := func(t *testing.T, svc *Service) map[string]int64 {
		showID := videotest.SeedShow(t, svc.DB, 1396, "Breaking Bad")
		videotest.SeedSeasonSnapshot(t, svc.DB, showID, 1396, 2, nil,
			`{"episodes": [{"id": 62091, "episode_number": 1}, {"id": 555, "episode_number": 3}]}`)
		aired := videotest.Ptr("2009-03-08")
		return map[string]int64{
			"2x1": videotest.SeedEpisode(t, svc.DB, showID, 2, 1, aired),
			"2x3": videotest.SeedEpisode(t, svc.DB, showID, 2, 3, aired),
		}
	}
	onS2E3 := func(t *testing.T, svc *Service, alice, episodeID int64) int {
		return videotest.CountRows(t, svc.DB,
			`SELECT COUNT(*) FROM user_watch_history WHERE user_id = ? AND target_type = 'episode' AND target_id = ?`,
			alice, episodeID)
	}

	t.Run("one fetch, and the id resolves", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Bodies: map[string]string{"/3/tv/1396": current}}
		svc, alice := restoreService(t, stub)
		episodes := seed(t, svc)

		job := runImport(t, svc, alice, file)
		if r := job.Report; r.HistoryInserted != 1 || r.SkippedTotal != 0 {
			t.Errorf("report = %+v", r)
		}
		if n := stub.CallCount("/3/tv/1396"); n != 1 {
			t.Errorf("TMDB was asked %d times, want once for the one season", n)
		}
		if n := onS2E3(t, svc, alice, episodes["2x3"]); n != 1 {
			t.Errorf("watches on S2E3 = %d, want 1", n)
		}
		// The second run finds the id where the refresh put it: no call at all.
		runImport(t, svc, alice, file)
		if n := stub.CallCount("/3/tv/1396"); n != 1 {
			t.Errorf("TMDB was asked %d times after the second run, want still 1", n)
		}
	})

	t.Run("with TMDB down the position is still taken", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Errs: map[string]error{"/3/tv/1396": videotest.ErrTimeout}}
		svc, alice := restoreService(t, stub)
		episodes := seed(t, svc)

		job := runImport(t, svc, alice, file)
		if r := job.Report; r.HistoryInserted != 1 || r.SkippedTotal != 0 {
			t.Errorf("report = %+v", r)
		}
		if n := onS2E3(t, svc, alice, episodes["2x3"]); n != 1 {
			t.Errorf("watches on S2E3 = %d, want 1 — an outage must not cost the entry", n)
		}
	})
}

func TestBackupImportLeavesTheJellyfinKindToTheScan(t *testing.T) {
	t.Parallel()
	file := backupDoc(fmt.Sprintf(`{"tmdbId": 603,
		"copies": [{"kind": "jellyfin", "addedAt": "%[1]s"}, {"kind": "bluray", "addedAt": "%[1]s"}]}`, t2),
		fmt.Sprintf(`{"tmdbId": 1396, "seasonCopies": [{"season": 1, "kind": "jellyfin", "addedAt": "%s"}]}`, t2))
	seed := func(t *testing.T, svc *Service, alice int64) {
		movie := seedMatrix(t, svc)
		_, _, seasons := seedBreakingBad(t, svc)
		videotest.SeedCopy(t, svc.DB, alice, "movie", movie, "jellyfin") // hand-set, before the server was configured
		videotest.SeedCopy(t, svc.DB, alice, "movie", movie, "dvd")
		videotest.SeedCopy(t, svc.DB, alice, "season", seasons[2], "jellyfin")
		videotest.SeedCopy(t, svc.DB, alice, "season", seasons[2], "dvd")
	}
	copies := func(t *testing.T, svc *Service, alice int64) string {
		return stringAt(t, svc.DB, `SELECT COALESCE(GROUP_CONCAT(target_type || ':' || kind || '@' || added_at, ','), '') FROM (
			SELECT target_type, kind, added_at FROM user_video_copies WHERE user_id = ? ORDER BY target_type, kind)`, alice)
	}
	const seeded = "2026-08-19T12:00:00Z" // videotest.SeedCopy's added_at

	t.Run("configured: a file's jellyfin copy is skipped and the stored one spared", func(t *testing.T) {
		t.Parallel()
		svc, alice := restoreService(t, &videotest.ProviderStub{})
		svc.Jellyfin = provider.NewJellyfin("http://jellyfin.test", "key")
		seed(t, svc, alice)

		job := runImport(t, svc, alice, file)
		r := job.Report
		// The show's only entry was the jellyfin copy, so it is no group at
		// all and its season's rows — the dvd included — are untouched.
		if r.SkippedByReason[skipCopyKindManaged] != 2 || r.SkippedTotal != 2 || r.MoviesTotal != 1 || r.ShowsTotal != 0 || r.CopiesInserted != 1 {
			t.Errorf("report = %+v", r)
		}
		want := "movie:bluray@" + t2 + ",movie:jellyfin@" + seeded + ",season:dvd@" + seeded + ",season:jellyfin@" + seeded
		if got := copies(t, svc, alice); got != want {
			t.Errorf("copies\n got %s\nwant %s", got, want)
		}
	})

	t.Run("not configured: jellyfin is a kind like any other", func(t *testing.T) {
		t.Parallel()
		svc, alice := restoreService(t, &videotest.ProviderStub{})
		seed(t, svc, alice)

		job := runImport(t, svc, alice, file)
		if job.Report.SkippedTotal != 0 || job.Report.CopiesInserted != 2 {
			t.Errorf("report = %+v", job.Report)
		}
		want := "movie:bluray@" + t2 + ",movie:jellyfin@" + t2 + ",season:jellyfin@" + t2
		if got := copies(t, svc, alice); got != want {
			t.Errorf("copies\n got %s\nwant %s", got, want)
		}
	})
}

func TestBackupImportSkipsWhatItCannotResolve(t *testing.T) {
	t.Parallel()

	t.Run("a title TMDB does not know is skipped whole, entry by entry", func(t *testing.T) {
		t.Parallel()
		svc, alice := restoreService(t, &videotest.ProviderStub{})
		job := runImport(t, svc, alice, backupDoc(
			fmt.Sprintf(`{"tmdbId": 700, "title": "Lost Film", "watches": ["%[1]s"], "copies": [{"kind": "dvd", "addedAt": "%[1]s"}]}`, t1),
			fmt.Sprintf(`{"tmdbId": 800, "title": "Lost Show", "droppedAt": "%[1]s", "seasonCopies": [{"season": 1, "kind": "dvd", "addedAt": "%[1]s"}]}`, t1)))
		r := job.Report
		if r.SkippedByReason[common.SkipMovieNotFound] != 2 || r.SkippedByReason[common.SkipShowNotFound] != 2 || r.SkippedTotal != 4 {
			t.Fatalf("report = %+v", r)
		}
		kinds := map[string]int{}
		for _, sk := range r.Skipped {
			kinds[sk.Kind]++
			if sk.Title == nil || !strings.HasPrefix(*sk.Title, "Lost") {
				t.Errorf("skip %+v: want the file's own title", sk)
			}
		}
		if kinds["history"] != 1 || kinds["copy"] != 2 || kinds["dropped"] != 1 {
			t.Errorf("skipped kinds = %v", kinds)
		}
	})

	t.Run("three outages stop the run asking; a title already held still lands", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Errs: map[string]error{
			"/3/movie/1": videotest.ErrTimeout, "/3/movie/2": videotest.ErrTimeout, "/3/movie/3": videotest.ErrTimeout,
		}}
		svc, alice := restoreService(t, stub)
		seedMatrix(t, svc)
		var movies []string
		for _, id := range []int{1, 2, 3, 603, 700} {
			movies = append(movies, fmt.Sprintf(`{"tmdbId": %d, "watches": ["%s"]}`, id, t1))
		}
		job := runImport(t, svc, alice, backupDoc(strings.Join(movies, ","), ""))
		r := job.Report
		if r.SkippedByReason[common.SkipMovieUnavailable] != 3 || r.SkippedByReason[common.SkipProviderUnavailable] != 1 || r.HistoryInserted != 1 {
			t.Errorf("report = %+v", r)
		}
		if stub.CallCount("/3/movie/700") != 0 {
			t.Errorf("the open breaker still called TMDB: %v", stub.Calls)
		}
	})

	t.Run("an untracked title is materialised, as any tracking action would", func(t *testing.T) {
		t.Parallel()
		svc, alice := restoreService(t, &videotest.ProviderStub{Bodies: map[string]string{"/3/movie/603": videotest.MatrixDetailsBody}})
		job := runImport(t, svc, alice, backupDoc(fmt.Sprintf(`{"tmdbId": 603, "watchlistAt": "%s"}`, t1), ""))
		if job.Report.MoviesMaterialised != 1 || job.Report.WatchlistInserted != 1 {
			t.Errorf("report = %+v", job.Report)
		}
	})
}

func TestBackupImportAllowsAPhoneClockTenMinutesAhead(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	movie := seedMatrix(t, svc)
	// The server's clock reads 12:00:00.
	job := runImport(t, svc, alice, backupDoc(
		`{"tmdbId": 603, "watches": ["2026-08-19T12:09:59Z", "2026-08-19T12:10:01Z"]}`, ""))
	if job.Report.HistoryInserted != 1 || job.Report.SkippedByReason[skipFutureTimestamp] != 1 {
		t.Errorf("report = %+v", job.Report)
	}
	if at := stringAt(t, svc.DB, `SELECT watched_at FROM user_watch_history WHERE user_id = ? AND target_id = ?`, alice, movie); at != "2026-08-19T12:09:59Z" {
		t.Errorf("stored %s, want the instant as sent", at)
	}
}

func TestBackupImportRefusesWhatIsNotABackup(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	for name, body := range map[string]string{
		"a Ticket Box export": `{"schemaVersion": 5, "history": []}`,
		"a newer version":     `{"format": "sofalog-backup", "schemaVersion": 2}`,
		"an unknown field":    `{"format": "sofalog-backup", "schemaVersion": 1, "books": []}`,
	} {
		_, err := svc.StartBackupImport(context.Background(), alice, json.RawMessage(body))
		if !errors.Is(err, httpx.ErrValidation) {
			t.Errorf("%s: err = %v, want ErrValidation", name, err)
		}
	}
	if _, err := svc.BackupImportStatus(alice); !errors.Is(err, httpx.ErrNotFound) {
		t.Errorf("a refused file left a job behind: %v", err)
	}
}

// waitForImport polls the user's backup import until it leaves running.
func waitForImport(t *testing.T, svc *Service, userID int64) RestoreJob {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for {
		job, err := svc.BackupImportStatus(userID)
		if err != nil {
			t.Fatalf("BackupImportStatus: %v", err)
		}
		if job.State != "running" {
			return job
		}
		if time.Now().After(deadline) {
			t.Fatalf("job still running: %+v", job)
		}
		time.Sleep(5 * time.Millisecond)
	}
}

func TestBackupImportRunner(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	backup := backupDoc(fmt.Sprintf(`{"tmdbId": 603, "watches": ["%s"]}`, t1), "")
	ticketBox := json.RawMessage(`{"schemaVersion": 5, "exportedAt": "x", "history": [
		{"type": "movie", "tmdbId": 603, "addedAt": "2026-08-01T10:00:00.000Z", "historyType": "watch"}]}`)
	gated := func(t *testing.T) (*Service, int64, chan struct{}) {
		stub := &videotest.ProviderStub{Bodies: map[string]string{"/3/movie/603": videotest.MatrixDetailsBody}}
		gate := &videotest.GatedDoer{Inner: stub, Gate: make(chan struct{})}
		svc, _ := detailsService(t, stub)
		svc.TMDB = videotest.NewGatedTMDB(gate)
		return svc, videotest.SeedUser(t, svc.DB, "alice"), gate.Gate
	}

	t.Run("status before any start is a 404, whatever the other kind has done", func(t *testing.T) {
		t.Parallel()
		svc, alice := restoreService(t, &videotest.ProviderStub{})
		if _, err := svc.StartTicketBoxRestore(ctx, alice, json.RawMessage(`{"schemaVersion": 5}`)); err != nil {
			t.Fatalf("start: %v", err)
		}
		waitFor(t, svc, alice)
		if _, err := svc.BackupImportStatus(alice); !errors.Is(err, httpx.ErrNotFound) {
			t.Errorf("err = %v, want ErrNotFound", err)
		}
	})

	t.Run("one job per user across both kinds, each keeping its own report", func(t *testing.T) {
		t.Parallel()
		svc, alice, gate := gated(t)

		first, err := svc.StartBackupImport(ctx, alice, backup)
		if err != nil || first.State != "running" || first.Kind != "sofalog_backup" || first.Progress.GroupsTotal != 1 {
			t.Fatalf("first start = %+v, %v", first, err)
		}
		if _, err := svc.StartBackupImport(ctx, alice, backup); !errors.Is(err, httpx.ErrConflict) {
			t.Errorf("second import err = %v, want ErrConflict", err)
		}
		if _, err := svc.StartTicketBoxRestore(ctx, alice, ticketBox); !errors.Is(err, httpx.ErrConflict) {
			t.Errorf("Ticket Box start during an import err = %v, want ErrConflict", err)
		}
		// The device command batch's gate: this user's commands wait, nobody
		// else's do.
		if !svc.ImportRunning(alice) {
			t.Error("ImportRunning = false while the import runs")
		}
		if svc.ImportRunning(alice + 1) {
			t.Error("ImportRunning = true for a user with no job")
		}
		close(gate)
		if done := waitForImport(t, svc, alice); done.State != "done" || done.Report.HistoryInserted != 1 {
			t.Errorf("import = %+v", done)
		}
		if svc.ImportRunning(alice) {
			t.Error("ImportRunning = true after the import finished")
		}

		// The other way round, and afterwards each route still has its own.
		if _, err := svc.StartTicketBoxRestore(ctx, alice, ticketBox); err != nil {
			t.Fatalf("Ticket Box start after the import: %v", err)
		}
		if tb := waitFor(t, svc, alice); tb.Kind != "ticket_box" || tb.State != "done" {
			t.Errorf("Ticket Box job = %+v", tb)
		}
		if again, err := svc.BackupImportStatus(alice); err != nil || again.Kind != "sofalog_backup" || again.Report.HistoryInserted != 1 {
			t.Errorf("the import's report was replaced: %+v, %v", again, err)
		}
	})

	t.Run("an import is refused while a Ticket Box restore runs", func(t *testing.T) {
		t.Parallel()
		svc, alice, gate := gated(t)
		if _, err := svc.StartTicketBoxRestore(ctx, alice, ticketBox); err != nil {
			t.Fatalf("start: %v", err)
		}
		if _, err := svc.StartBackupImport(ctx, alice, backup); !errors.Is(err, httpx.ErrConflict) {
			t.Errorf("err = %v, want ErrConflict", err)
		}
		close(gate)
		waitFor(t, svc, alice)
	})

	t.Run("shutdown cancels a running import, which fails as cancelled", func(t *testing.T) {
		t.Parallel()
		svc, alice, _ := gated(t)
		if _, err := svc.StartBackupImport(ctx, alice, backup); err != nil {
			t.Fatalf("start: %v", err)
		}
		shutdown, stop := context.WithCancel(ctx)
		stop()
		svc.Run(shutdown) // returns once the job has stopped

		job, err := svc.BackupImportStatus(alice)
		if err != nil {
			t.Fatalf("status: %v", err)
		}
		if job.State != "failed" || job.Error == nil || job.Error.Code != "cancelled" {
			t.Errorf("job = %+v, want failed/cancelled", job)
		}
		if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_watch_history`); n != 0 {
			t.Errorf("a cancelled group left %d rows", n)
		}
	})
}
