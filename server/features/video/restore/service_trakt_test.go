package restore

import (
	"archive/zip"
	"bytes"
	"context"
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"

	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
)

// The Trakt restore (D-045). The clock is detailsService's: 12:00 UTC on
// 2026-08-19.

// traktZip builds an archive of the given files, name to content.
func traktZip(t *testing.T, files map[string]string) []byte {
	t.Helper()
	var buf bytes.Buffer
	zw := zip.NewWriter(&buf)
	for name, body := range files {
		w, err := zw.Create(name)
		if err != nil {
			t.Fatalf("zip %s: %v", name, err)
		}
		if _, err := w.Write([]byte(body)); err != nil {
			t.Fatalf("zip %s: %v", name, err)
		}
	}
	if err := zw.Close(); err != nil {
		t.Fatalf("closing zip: %v", err)
	}
	return buf.Bytes()
}

// Entry builders, in Trakt's own shape.

func traktMovieRef(tmdb int64, title string) string {
	return fmt.Sprintf(`"movie": {"title": %q, "year": 1999, "ids": {"trakt": 1, "tmdb": %d}}`, title, tmdb)
}

func traktEpisodeRef(season, number int, tmdb int64) string {
	return fmt.Sprintf(`"episode": {"season": %d, "number": %d, "ids": {"tmdb": %d}}`, season, number, tmdb)
}

const (
	traktMatrix = `"movie": {"title": "The Matrix", "year": 1999, "ids": {"trakt": 1, "tmdb": 603}}`
	traktBB     = `"show": {"title": "Breaking Bad", "ids": {"trakt": 1, "tmdb": 1396}}`
)

// traktAccount is a small account: the Matrix watched once (a check-in), rated
// and a favorite; Breaking Bad's pilot and 2x1 watched, 2x1 rated, the show
// rated, hidden from progress; Inception on the watchlist. It also carries
// what the import skips and what it never opens.
func traktAccount() map[string]string {
	return map[string]string{
		"watched-history-1.json": fmt.Sprintf(`[
			{"id": 1, "watched_at": "%[1]s", "action": "checkin", "type": "movie", %[2]s},
			{"id": 2, "watched_at": "%[1]s", "action": "watch", "type": "episode", %[3]s, %[4]s}]`,
			t3, traktMatrix, traktEpisodeRef(1, 1, 62085), traktBB),
		"watched-history-2.json": fmt.Sprintf(`[
			{"id": 3, "watched_at": "2026-03-02T10:00:00.000Z", "action": "scrobble", "type": "episode", %s, %s}]`,
			traktEpisodeRef(2, 1, 62091), traktBB),
		"ratings-movies-1.json":   fmt.Sprintf(`[{"rated_at": "%s", "rating": 9, "type": "movie", %s}]`, t3, traktMatrix),
		"ratings-shows.json":      fmt.Sprintf(`[{"rated_at": "%s", "rating": 10, "type": "show", %s}]`, t2, traktBB),
		"ratings-seasons.json":    fmt.Sprintf(`[{"rated_at": "%s", "rating": 8, "type": "season", "season": {"number": 2}, %s}]`, t2, traktBB),
		"ratings-episodes-1.json": fmt.Sprintf(`[{"rated_at": "%s", "rating": 7, "type": "episode", %s, %s}]`, t2, traktEpisodeRef(2, 1, 62091), traktBB),
		"lists-watchlist.json":    fmt.Sprintf(`[{"type": "movie", "listed_at": "%s", %s}]`, t1, traktMovieRef(27205, "Inception")),
		"lists-favorites.json":    fmt.Sprintf(`[{"type": "movie", "listed_at": "%s", %s}]`, t2, traktMatrix),
		"hidden-progress-watched.json": fmt.Sprintf(`[{"hidden_at": "2026-05-05T05:05:05.000Z", "type": "show", %s}]`,
			traktBB),
		"user-profile.json":     `{"username": "someone"}`,
		"watched-movies-1.json": `[{"plays": 1}]`,
		"notes-movies.json":     `[]`,
	}
}

// runTrakt drives the restore synchronously against svc and returns the final
// snapshot — the runner is bypassed, so nothing here is asynchronous.
func runTrakt(t *testing.T, svc *Service, userID int64, files map[string]string, overwrite bool) RestoreJob {
	t.Helper()
	export, err := openTraktArchive(traktZip(t, files))
	if err != nil {
		t.Fatalf("openTraktArchive: %v", err)
	}
	now := svc.Now().UTC()
	plan, skips := ValidateTraktExport(export, now)
	job := newJob(restoreKindTrakt, now, plan, skips)
	svc.RunTraktRestore(context.Background(), userID, plan, overwrite, job)
	snap := job.Snapshot()
	if snap.State != restoreStateDone {
		t.Fatalf("job = %+v", snap)
	}
	return snap
}

// seedTraktLibrary is a library that overlaps the account above and goes past
// it: the Matrix and Breaking Bad with state the export disagrees with, and a
// third title — Up — the export never names. Inception is in the catalog and
// untouched. It returns the ids the assertions need.
type traktLibrary struct {
	matrix, inception, up int64
	show                  int64
	episodes              map[string]int64
	seasons               map[int]int64
}

func seedTraktLibrary(t *testing.T, svc *Service, alice int64) traktLibrary {
	t.Helper()
	lib := traktLibrary{matrix: seedMatrix(t, svc)}
	lib.inception = videotest.SeedMovie(t, svc.DB, 27205, "Inception", nil, nil, `{"external_ids": {}, "images": {}}`).ID
	lib.up = videotest.SeedMovie(t, svc.DB, 14160, "Up", nil, nil, `{"external_ids": {}, "images": {}}`).ID
	lib.show, lib.episodes, lib.seasons = seedBreakingBad(t, svc)

	// The Matrix: a watch the export lacks, a rating it changes, a watchlist
	// row it lacks, and a copy — which no export speaks for.
	videotest.SeedWatch(t, svc.DB, alice, "movie", lib.matrix, t1)
	videotest.SeedRating(t, svc.DB, alice, "movie", lib.matrix, 4)
	videotest.SeedWatchlist(t, svc.DB, alice, "movie", lib.matrix, t1)
	videotest.SeedCopy(t, svc.DB, alice, "movie", lib.matrix, "dvd")
	// Breaking Bad: an episode the export lacks, and a season's copy.
	videotest.SeedWatch(t, svc.DB, alice, "episode", lib.episodes["2x4"], t1)
	videotest.SeedCopy(t, svc.DB, alice, "season", lib.seasons[2], "bluray")
	// Up: only here.
	videotest.SeedWatch(t, svc.DB, alice, "movie", lib.up, t2)
	videotest.SeedRating(t, svc.DB, alice, "movie", lib.up, 8)
	videotest.SeedFavorite(t, svc.DB, alice, "movie", lib.up, t2)
	videotest.SeedCopy(t, svc.DB, alice, "movie", lib.up, "uhd")
	return lib
}

// rowsOf is one user's rows of a table as text, in a stable order.
func rowsOf(t *testing.T, svc *Service, userID int64) string {
	t.Helper()
	var keep []string
	for _, line := range strings.Split(allState(t, svc.DB), "\n") {
		parts := strings.SplitN(line, "|", 3)
		if len(parts) == 3 && parts[1] == fmt.Sprint(userID) {
			keep = append(keep, line)
		}
	}
	return strings.Join(keep, "\n")
}

// assertTraktTitles checks the state the account above leaves on the titles it
// names, which is the same in both modes.
func assertTraktTitles(t *testing.T, svc *Service, alice int64, lib traktLibrary) {
	t.Helper()
	rows := []struct {
		q    string
		args []any
		want string
	}{
		{`SELECT GROUP_CONCAT(watched_at || '/' || watch_type, ',') FROM (SELECT watched_at, watch_type FROM user_watch_history
			WHERE user_id = ? AND target_type = 'movie' AND target_id = ? ORDER BY watched_at)`,
			[]any{alice, lib.matrix}, t3 + "/checkin"},
		{`SELECT rating || '@' || updated_at FROM user_video_ratings WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`,
			[]any{alice, lib.matrix}, "9@" + t3},
		{`SELECT added_at FROM user_video_favorites WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`,
			[]any{alice, lib.matrix}, t2},
		{`SELECT added_at FROM user_video_watchlist WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`,
			[]any{alice, lib.inception}, t1},
		{`SELECT GROUP_CONCAT(target_id || '@' || watched_at || '/' || watch_type, ',') FROM (
			SELECT target_id, watched_at, watch_type FROM user_watch_history
			WHERE user_id = ? AND target_type = 'episode' ORDER BY watched_at)`,
			[]any{alice}, fmt.Sprintf("%d@%s/watch,%d@2026-03-02T10:00:00Z/scrobble", lib.episodes["1x1"], t3, lib.episodes["2x1"])},
		{`SELECT rating || '@' || updated_at FROM user_video_ratings WHERE user_id = ? AND target_type = 'show' AND target_id = ?`,
			[]any{alice, lib.show}, "10@" + t2},
		{`SELECT rating || '@' || updated_at FROM user_video_ratings WHERE user_id = ? AND target_type = 'episode' AND target_id = ?`,
			[]any{alice, lib.episodes["2x1"]}, "7@" + t2},
		{`SELECT status || '@' || updated_at FROM user_show_states WHERE user_id = ? AND show_id = ?`,
			[]any{alice, lib.show}, "dropped@2026-05-05T05:05:05Z"},
	}
	for _, c := range rows {
		if got := stringAt(t, svc.DB, c.q, c.args...); got != c.want {
			t.Errorf("%s\n got %q\nwant %q", c.q, got, c.want)
		}
	}
	if n := videotest.CountRows(t, svc.DB,
		`SELECT COUNT(*) FROM user_video_watchlist WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`, alice, lib.matrix); n != 0 {
		t.Errorf("the Matrix is still on the watchlist, which the export does not say")
	}
	if n := videotest.CountRows(t, svc.DB,
		`SELECT COUNT(*) FROM user_video_ratings WHERE user_id = ? AND target_type = 'season'`, alice); n != 0 {
		t.Errorf("a season rating was written")
	}
	if st := videotest.MovieStatus(t, svc.DB, alice, lib.matrix); st != "watched" {
		t.Errorf("the Matrix's status = %q, want watched", st)
	}
}

func TestTraktRestoreMergeMatchesTheExportAndLeavesOtherTitles(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	bob := videotest.SeedUser(t, svc.DB, "bob")
	lib := seedTraktLibrary(t, svc, alice)
	videotest.SeedWatch(t, svc.DB, bob, "movie", lib.matrix, t2)
	videotest.SeedRating(t, svc.DB, bob, "movie", lib.matrix, 3)
	bobBefore := rowsOf(t, svc, bob)

	job := runTrakt(t, svc, alice, traktAccount(), false)

	r := job.Report
	if job.Kind != "trakt" || r.MoviesTotal != 2 || r.ShowsTotal != 1 || r.MoviesMaterialised != 0 || r.ShowsMaterialised != 0 {
		t.Errorf("job = %+v", job)
	}
	// In: the Matrix's check-in, two episodes. Out: the Matrix's old watch and 2x4.
	if r.HistoryInserted != 3 || r.HistoryReplaced != 2 || r.RatingsUpserted != 3 ||
		r.WatchlistInserted != 1 || r.FavoritesInserted != 1 || r.ShowsDropped != 1 || r.CopiesInserted != 0 {
		t.Errorf("report = %+v", r)
	}
	if r.SkippedTotal != 1 || r.SkippedByReason[skipSeasonRating] != 1 {
		t.Errorf("skipped = %+v", r.SkippedByReason)
	}
	assertTraktTitles(t, svc, alice, lib)

	// The export carries no copies, so a title it names keeps its own.
	for _, c := range []struct {
		targetType string
		id         int64
		want       string
	}{{"movie", lib.matrix, "dvd"}, {"season", lib.seasons[2], "bluray"}, {"movie", lib.up, "uhd"}} {
		got := stringAt(t, svc.DB, `SELECT COALESCE(GROUP_CONCAT(kind, ','), '') FROM user_video_copies
			WHERE user_id = ? AND target_type = ? AND target_id = ?`, alice, c.targetType, c.id)
		if got != c.want {
			t.Errorf("copies of %s %d = %q, want %q", c.targetType, c.id, got, c.want)
		}
	}
	// A title the export does not name is exactly as it was.
	if got := stringAt(t, svc.DB, `SELECT watched_at FROM user_watch_history WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`,
		alice, lib.up); got != t2 {
		t.Errorf("Up's watch = %q, want %q", got, t2)
	}
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_video_ratings WHERE user_id = ? AND target_type = 'movie' AND target_id = ? AND rating = 8`,
		alice, lib.up); n != 1 {
		t.Errorf("Up's rating changed")
	}
	if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_video_favorites WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`,
		alice, lib.up); n != 1 {
		t.Errorf("Up is no longer a favorite")
	}
	if after := rowsOf(t, svc, bob); after != bobBefore {
		t.Errorf("another user's rows changed\nbefore:\n%s\nafter:\n%s", bobBefore, after)
	}
}

func TestTraktRestoreOverwriteLeavesOnlyWhatTheExportHas(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	bob := videotest.SeedUser(t, svc.DB, "bob")
	lib := seedTraktLibrary(t, svc, alice)
	videotest.SeedWatch(t, svc.DB, bob, "movie", lib.up, t2)
	videotest.SeedCopy(t, svc.DB, bob, "movie", lib.up, "dvd")
	bobBefore := rowsOf(t, svc, bob)

	job := runTrakt(t, svc, alice, traktAccount(), true)

	// Nothing was there to replace: the library was empty when the import began.
	r := job.Report
	if r.HistoryInserted != 3 || r.HistoryReplaced != 0 || r.RatingsUpserted != 3 ||
		r.WatchlistInserted != 1 || r.FavoritesInserted != 1 || r.ShowsDropped != 1 {
		t.Errorf("report = %+v", r)
	}
	assertTraktTitles(t, svc, alice, lib)

	// Up is gone, and so is every owned copy — the whole library went first.
	for _, c := range []struct {
		what, q string
		args    []any
	}{
		{"Up's watch", `SELECT COUNT(*) FROM user_watch_history WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`, []any{alice, lib.up}},
		{"Up's rating", `SELECT COUNT(*) FROM user_video_ratings WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`, []any{alice, lib.up}},
		{"Up's favorite", `SELECT COUNT(*) FROM user_video_favorites WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`, []any{alice, lib.up}},
		{"Up's state", `SELECT COUNT(*) FROM user_movie_states WHERE user_id = ? AND movie_id = ?`, []any{alice, lib.up}},
		{"any copy", `SELECT COUNT(*) FROM user_video_copies WHERE user_id = ?`, []any{alice}},
	} {
		if n := videotest.CountRows(t, svc.DB, c.q, c.args...); n != 0 {
			t.Errorf("%s survived the overwrite (%d rows)", c.what, n)
		}
	}
	if after := rowsOf(t, svc, bob); after != bobBefore {
		t.Errorf("another user's rows changed\nbefore:\n%s\nafter:\n%s", bobBefore, after)
	}
}

func TestTraktRestoreTwiceChangesNothing(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	seedTraktLibrary(t, svc, alice)

	runTrakt(t, svc, alice, traktAccount(), false)
	before := allState(t, svc.DB)

	again := runTrakt(t, svc, alice, traktAccount(), false)
	r := again.Report
	if r.HistoryInserted != 0 || r.HistoryReplaced != 0 || r.RatingsUpserted != 0 ||
		r.WatchlistInserted != 0 || r.FavoritesInserted != 0 || r.ShowsDropped != 0 {
		t.Errorf("the second run wrote: %+v", r)
	}
	if after := allState(t, svc.DB); after != before {
		t.Errorf("the second run changed rows\nbefore:\n%s\nafter:\n%s", before, after)
	}
}

func TestTraktRestoreNeverDropsAShowNobodyStarted(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	showID, _, _ := seedBreakingBad(t, svc)

	// Hidden, rated, and never watched: the rating is taken, the drop is not.
	job := runTrakt(t, svc, alice, map[string]string{
		"ratings-shows.json":           fmt.Sprintf(`[{"rated_at": "%s", "rating": 6, "type": "show", %s}]`, t2, traktBB),
		"hidden-progress-watched.json": fmt.Sprintf(`[{"hidden_at": "%s", "type": "show", %s}]`, t3, traktBB),
	}, false)

	if got := videotest.ShowStatus(t, svc.DB, alice, showID); got != "" {
		t.Errorf("status = %q, want no state row", got)
	}
	r := job.Report
	if r.ShowsDropped != 0 || r.RatingsUpserted != 1 || r.SkippedByReason[skipDroppedNotStarted] != 1 {
		t.Errorf("report = %+v", r)
	}
	if len(r.Skipped) != 1 || r.Skipped[0].Kind != restoreKindDropped || r.Skipped[0].Title == nil || *r.Skipped[0].Title != "Breaking Bad" {
		t.Errorf("skipped = %+v", r.Skipped)
	}
}

func TestOpenTraktArchive(t *testing.T) {
	t.Parallel()
	refused := func(t *testing.T, err error, code string) {
		t.Helper()
		var refusal *backupRefusal
		if !errors.As(err, &refusal) || refusal.code != code {
			t.Fatalf("err = %v, want a %q refusal", err, code)
		}
		if !errors.Is(err, httpx.ErrValidation) {
			t.Errorf("a refusal must be a validation error: %v", err)
		}
	}

	t.Run("a file is found by its bare name, wherever the archive keeps it", func(t *testing.T) {
		t.Parallel()
		export, err := openTraktArchive(traktZip(t, map[string]string{
			"trakt-export-someone/watched-history-1.json":            fmt.Sprintf(`[{"watched_at": "%s", "action": "watch", "type": "movie", %s}]`, t1, traktMatrix),
			"trakt-export-someone/user-profile.json":                 `{"username": "someone"}`,
			"__MACOSX/trakt-export-someone/._watched-history-1.json": "not json at all",
			"trakt-export-someone/watched-movies-1.json":             "not json either, and never opened",
		}))
		if err != nil {
			t.Fatalf("openTraktArchive: %v", err)
		}
		if len(export.History) != 1 || export.Username == nil || *export.Username != "someone" {
			t.Errorf("export = %+v", export)
		}
	})

	t.Run("not a zip", func(t *testing.T) {
		t.Parallel()
		_, err := openTraktArchive([]byte(`{"schemaVersion": 5}`))
		refused(t, err, traktRefusedNotZip)
	})

	t.Run("a zip that is not an export", func(t *testing.T) {
		t.Parallel()
		_, err := openTraktArchive(traktZip(t, map[string]string{"holiday.txt": "sun"}))
		refused(t, err, traktRefusedNotExport)
	})

	t.Run("a damaged page refuses the whole export", func(t *testing.T) {
		t.Parallel()
		_, err := openTraktArchive(traktZip(t, map[string]string{
			"watched-history-1.json": `[]`, "watched-history-2.json": `{"error": "rate limited"}`}))
		refused(t, err, traktRefusedUnreadable)
	})

	t.Run("files that inflate past the budget are refused, unread ones do not count", func(t *testing.T) {
		t.Parallel()
		padding := strings.Repeat(" ", 4096)
		archive := traktZip(t, map[string]string{
			"watched-history-1.json": "[]" + padding,
			"watched-history-2.json": "[]" + padding,
			"comments-movies.json":   strings.Repeat("x", 1<<20),
		})
		if _, err := openTraktArchiveWithin(archive, 3*4096); err != nil {
			t.Errorf("within the budget: %v", err)
		}
		_, err := openTraktArchiveWithin(archive, 4096+1000)
		refused(t, err, traktRefusedTooLarge)
	})

	// The byte budget does not bound what decoding allocates: a list of empty
	// objects is three bytes an entry. The entries are counted as they are
	// read, across every file.
	t.Run("more entries than the limit are refused, however small the file", func(t *testing.T) {
		t.Parallel()
		files := map[string][]byte{
			"watched-history-1.json": []byte("[" + strings.Repeat("{},", 39) + "{}]"),
			"ratings-episodes.json":  []byte("[" + strings.Repeat("null,", 59) + "null]"),
		}
		export, err := readTraktExportWithin(files, 100)
		if err != nil {
			t.Fatalf("at the limit: %v", err)
		}
		if len(export.History) != 40 || len(export.Ratings) != 60 {
			t.Errorf("read %d history and %d rating entries, want 40 and 60", len(export.History), len(export.Ratings))
		}
		_, err = readTraktExportWithin(files, 99)
		refused(t, err, traktRefusedTooLarge)
	})

	t.Run("a page reads as a whole document or not at all", func(t *testing.T) {
		t.Parallel()
		for _, page := range []string{``, `[`, `[{}`, `[{},]`, `[{}] []`, `[{}] x`, `{}`, `7`, `"list"`, `[7]`} {
			_, err := readTraktExport(map[string][]byte{"watched-history.json": []byte(page)})
			var refusal *backupRefusal
			if !errors.As(err, &refusal) || refusal.code != traktRefusedUnreadable {
				t.Errorf("page %q: err = %v, want an unreadable refusal", page, err)
			}
		}
		// A null page is an empty one, and white space around a list is not content.
		export, err := readTraktExport(map[string][]byte{
			"watched-history-1.json": []byte("null"), "watched-history-2.json": []byte(" [ {} , null ] \n")})
		if err != nil {
			t.Fatalf("readTraktExport: %v", err)
		}
		if len(export.History) != 2 {
			t.Errorf("read %d entries, want 2", len(export.History))
		}
	})
}

func TestPreviewTraktExport(t *testing.T) {
	t.Parallel()
	svc, alice := restoreService(t, &videotest.ProviderStub{})
	seedTraktLibrary(t, svc, alice)
	before := allState(t, svc.DB)

	got, err := svc.PreviewTraktExport(traktZip(t, traktAccount()))
	if err != nil {
		t.Fatalf("PreviewTraktExport: %v", err)
	}
	want := TraktPreview{Username: videotest.Ptr("someone"), Movies: 2, Shows: 1,
		Watches: 3, Ratings: 3, Watchlist: 1, Favorites: 1, Dropped: 1, Skipped: 1}
	if got.Username == nil || *got.Username != *want.Username {
		t.Errorf("username = %v", got.Username)
	}
	got.Username, want.Username = nil, nil
	if got != want {
		t.Errorf("preview = %+v, want %+v", got, want)
	}
	if after := allState(t, svc.DB); after != before {
		t.Errorf("a preview wrote rows")
	}
	if _, err := svc.TraktRestoreStatus(alice); !errors.Is(err, httpx.ErrNotFound) {
		t.Errorf("a preview started a job: %v", err)
	}
}

// waitForTrakt polls the user's Trakt restore until it leaves running.
func waitForTrakt(t *testing.T, svc *Service, userID int64) RestoreJob {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for {
		job, err := svc.TraktRestoreStatus(userID)
		if err != nil {
			t.Fatalf("TraktRestoreStatus: %v", err)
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

type pullGate bool

func (g pullGate) PullRunning(int64) bool { return bool(g) }

func TestStartTraktRestore(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	oneMovie := map[string]string{
		"watched-history.json": fmt.Sprintf(`[{"watched_at": "%s", "action": "watch", "type": "movie", %s}]`, t1, traktMatrix)}

	t.Run("status before any start is a 404", func(t *testing.T) {
		t.Parallel()
		svc, alice := restoreService(t, &videotest.ProviderStub{})
		if _, err := svc.TraktRestoreStatus(alice); !errors.Is(err, httpx.ErrNotFound) {
			t.Errorf("err = %v, want ErrNotFound", err)
		}
	})

	t.Run("the mode is one of two", func(t *testing.T) {
		t.Parallel()
		svc, alice := restoreService(t, &videotest.ProviderStub{})
		for _, mode := range []string{"", "replace", "Merge"} {
			if _, err := svc.StartTraktRestore(ctx, alice, traktZip(t, oneMovie), mode); !errors.Is(err, httpx.ErrValidation) {
				t.Errorf("mode %q: err = %v, want ErrValidation", mode, err)
			}
		}
	})

	t.Run("an archive that is not an export starts nothing", func(t *testing.T) {
		t.Parallel()
		svc, alice := restoreService(t, &videotest.ProviderStub{})
		seedTraktLibrary(t, svc, alice)
		before := allState(t, svc.DB)
		for name, archive := range map[string][]byte{
			"not a zip":          []byte("hello"),
			"some other archive": traktZip(t, map[string]string{"holiday.txt": "sun"}),
		} {
			if _, err := svc.StartTraktRestore(ctx, alice, archive, TraktModeOverwrite); !errors.Is(err, httpx.ErrValidation) {
				t.Errorf("%s: err = %v, want ErrValidation", name, err)
			}
		}
		if after := allState(t, svc.DB); after != before {
			t.Errorf("a refused overwrite deleted rows")
		}
	})

	t.Run("an overwrite with nothing to import is refused, a merge of it is not", func(t *testing.T) {
		t.Parallel()
		svc, alice := restoreService(t, &videotest.ProviderStub{})
		seedTraktLibrary(t, svc, alice)
		before := allState(t, svc.DB)
		empty := traktZip(t, map[string]string{"watched-history.json": `[]`, "ratings-seasons.json": fmt.Sprintf(
			`[{"rated_at": "%s", "rating": 8, "type": "season", "season": {"number": 2}, %s}]`, t2, traktBB)})

		if _, err := svc.StartTraktRestore(ctx, alice, empty, TraktModeOverwrite); !errors.Is(err, httpx.ErrValidation) {
			t.Errorf("overwrite err = %v, want ErrValidation", err)
		}
		if _, err := svc.StartTraktRestore(ctx, alice, empty, TraktModeMerge); err != nil {
			t.Fatalf("merge: %v", err)
		}
		if job := waitForTrakt(t, svc, alice); job.State != "done" || job.Report.SkippedTotal != 1 {
			t.Errorf("job = %+v", job)
		}
		if after := allState(t, svc.DB); after != before {
			t.Errorf("an export naming no title changed rows")
		}
	})

	t.Run("an overwrite waits for the TMDB setup pull, a merge does not", func(t *testing.T) {
		t.Parallel()
		svc, alice := restoreService(t, &videotest.ProviderStub{})
		seedMatrix(t, svc)
		svc.GatePulls(pullGate(true))
		if _, err := svc.StartTraktRestore(ctx, alice, traktZip(t, oneMovie), TraktModeOverwrite); !errors.Is(err, httpx.ErrConflict) {
			t.Errorf("overwrite err = %v, want ErrConflict", err)
		}
		if _, err := svc.StartTraktRestore(ctx, alice, traktZip(t, oneMovie), TraktModeMerge); err != nil {
			t.Fatalf("merge: %v", err)
		}
		if job := waitForTrakt(t, svc, alice); job.State != "done" || job.Report.HistoryInserted != 1 {
			t.Errorf("job = %+v", job)
		}
	})

	t.Run("the runner overwrites, and keeps one job per user across the three kinds", func(t *testing.T) {
		t.Parallel()
		stub := &videotest.ProviderStub{Bodies: map[string]string{"/3/movie/603": videotest.MatrixDetailsBody}}
		gate := &videotest.GatedDoer{Inner: stub, Gate: make(chan struct{})}
		svc, _ := detailsService(t, stub)
		svc.TMDB = videotest.NewGatedTMDB(gate)
		alice := videotest.SeedUser(t, svc.DB, "alice")
		up := videotest.SeedMovie(t, svc.DB, 14160, "Up", nil, nil, `{"external_ids": {}, "images": {}}`).ID
		videotest.SeedWatch(t, svc.DB, alice, "movie", up, t2)

		first, err := svc.StartTraktRestore(ctx, alice, traktZip(t, oneMovie), TraktModeOverwrite)
		if err != nil || first.State != "running" || first.Kind != "trakt" || first.Progress.GroupsTotal != 1 {
			t.Fatalf("first start = %+v, %v", first, err)
		}
		if _, err := svc.StartTraktRestore(ctx, alice, traktZip(t, oneMovie), TraktModeMerge); !errors.Is(err, httpx.ErrConflict) {
			t.Errorf("second Trakt start err = %v, want ErrConflict", err)
		}
		if _, err := svc.StartBackupImport(ctx, alice, backupDoc("", "")); !errors.Is(err, httpx.ErrConflict) {
			t.Errorf("backup start during a Trakt restore err = %v, want ErrConflict", err)
		}
		if !svc.ImportRunning(alice) {
			t.Error("ImportRunning = false while the Trakt restore runs")
		}
		close(gate.Gate)
		done := waitForTrakt(t, svc, alice)
		if done.State != "done" || done.Report.HistoryInserted != 1 || done.Report.MoviesMaterialised != 1 {
			t.Errorf("job = %+v", done)
		}
		if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_watch_history WHERE user_id = ? AND target_id = ?`, alice, up); n != 0 {
			t.Errorf("the overwrite kept a watch the export does not have")
		}
		// The two other routes know nothing of it.
		if _, err := svc.TicketBoxRestoreStatus(alice); !errors.Is(err, httpx.ErrNotFound) {
			t.Errorf("Ticket Box status err = %v, want ErrNotFound", err)
		}
		if _, err := svc.BackupImportStatus(alice); !errors.Is(err, httpx.ErrNotFound) {
			t.Errorf("backup status err = %v, want ErrNotFound", err)
		}
	})
}
