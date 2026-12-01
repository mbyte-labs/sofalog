package devicesync

import (
	"context"
	"testing"
	"time"

	"mbyte.ro/sofalog/features/video/videotest"
)

const emptyTitles = `{"movies":[],"shows":[]}`

// One mixed library, stated whole. The comparison is byte for byte because
// these bytes are what the revision hashes: an order that drifted or a null
// that crept in would be a different snapshot for the same state.
func TestSnapshotIsTheUsersWholeState(t *testing.T) {
	svc := syncService(t)
	user := videotest.SeedUser(t, svc.DB, "a@example.com")

	matrix := movie(t, svc, 603, "The Matrix")
	videotest.SeedWatch(t, svc.DB, user, "movie", matrix, "2025-03-01T20:00:00Z")
	videotest.SeedWatch(t, svc.DB, user, "movie", matrix, "2024-01-02T20:00:00Z")
	videotest.SeedRating(t, svc.DB, user, "movie", matrix, 9)
	videotest.SeedWatchlist(t, svc.DB, user, "movie", matrix, "2024-05-01T10:00:00Z")
	videotest.SeedCopy(t, svc.DB, user, "movie", matrix, "bluray")

	inception := movie(t, svc, 27205, "Inception")
	videotest.SeedFavorite(t, svc.DB, user, "movie", inception, "2024-05-02T10:00:00Z")

	movie(t, svc, 11, "Star Wars") // in the catalog, nothing of the user's

	bb := videotest.SeedShow(t, svc.DB, 1396, "Breaking Bad")
	e11 := episode(t, svc, bb, 1, 1, 62085)
	e12 := episode(t, svc, bb, 1, 2, 0)
	episode(t, svc, bb, 1, 3, 62087) // neither watched nor rated
	videotest.SeedWatch(t, svc.DB, user, "episode", e11, "2024-02-01T20:00:00Z")
	videotest.SeedWatch(t, svc.DB, user, "episode", e12, "2024-02-02T20:00:00Z")
	videotest.SeedRating(t, svc.DB, user, "episode", e12, 8)
	videotest.SeedRating(t, svc.DB, user, "show", bb, 10)
	videotest.SeedCopy(t, svc.DB, user, "season", season(t, svc, bb, 1396, 1), "dvd")
	// A status that is not the drop never travels: the device rebuilds it.
	videotest.SeedShowStatus(t, svc.DB, user, bb, "watching")

	got := videotest.SeedShow(t, svc.DB, 1399, "Game of Thrones")
	videotest.SeedWatch(t, svc.DB, user, "episode", episode(t, svc, got, 1, 1, 0), "2024-04-01T20:00:00Z")
	drop(t, svc, user, got, "2024-06-01T10:00:00Z")

	const want = `{"movies":[` +
		`{"tmdbId":603,"title":"The Matrix","watches":["2024-01-02T20:00:00Z","2025-03-01T20:00:00Z"],` +
		`"rating":{"value":9,"at":"2026-08-18T00:00:00Z"},"watchlistAt":"2024-05-01T10:00:00Z",` +
		`"copies":[{"kind":"bluray","addedAt":"2026-08-19T12:00:00Z"}]},` +
		`{"tmdbId":27205,"title":"Inception","favoriteAt":"2024-05-02T10:00:00Z"}],` +
		`"shows":[` +
		`{"tmdbId":1396,"title":"Breaking Bad","rating":{"value":10,"at":"2026-08-18T00:00:00Z"},` +
		`"episodes":[{"tmdbId":62085,"season":1,"episode":1,"watches":["2024-02-01T20:00:00Z"]},` +
		`{"season":1,"episode":2,"watches":["2024-02-02T20:00:00Z"],"rating":{"value":8,"at":"2026-08-18T00:00:00Z"}}],` +
		`"seasonCopies":[{"season":1,"kind":"dvd","addedAt":"2026-08-19T12:00:00Z"}]},` +
		`{"tmdbId":1399,"title":"Game of Thrones","droppedAt":"2024-06-01T10:00:00Z",` +
		`"episodes":[{"season":1,"episode":1,"watches":["2024-04-01T20:00:00Z"]}]}]}`
	if body := titlesJSON(t, snapshotFor(t, svc, user)); body != want {
		t.Errorf("snapshot differs\n got: %s\nwant: %s", body, want)
	}
}

// A user with nothing gets two lists, not two nulls, and still a revision.
func TestSnapshotOfNothingIsTwoEmptyLists(t *testing.T) {
	svc := syncService(t)
	user := videotest.SeedUser(t, svc.DB, "a@example.com")
	movie(t, svc, 603, "The Matrix")

	s := snapshotFor(t, svc, user)
	if body := titlesJSON(t, s); body != emptyTitles {
		t.Errorf("snapshot = %s, want %s", body, emptyTitles)
	}
	if len(s.Revision) != 64 {
		t.Errorf("revision = %q, want 64 hex characters", s.Revision)
	}
}

// Every read filters on the user: another account's state is never in it.
func TestSnapshotNeverHoldsAnotherUsersState(t *testing.T) {
	svc := syncService(t)
	me := videotest.SeedUser(t, svc.DB, "a@example.com")
	other := videotest.SeedUser(t, svc.DB, "b@example.com")

	m := movie(t, svc, 603, "The Matrix")
	show := videotest.SeedShow(t, svc.DB, 1396, "Breaking Bad")
	e := episode(t, svc, show, 1, 1, 62085)
	videotest.SeedWatch(t, svc.DB, other, "movie", m, "2024-01-02T20:00:00Z")
	videotest.SeedWatch(t, svc.DB, other, "episode", e, "2024-02-01T20:00:00Z")
	videotest.SeedRating(t, svc.DB, other, "movie", m, 9)
	videotest.SeedRating(t, svc.DB, other, "show", show, 9)
	videotest.SeedRating(t, svc.DB, other, "episode", e, 9)
	videotest.SeedWatchlist(t, svc.DB, other, "movie", m, "2024-05-01T10:00:00Z")
	videotest.SeedWatchlist(t, svc.DB, other, "show", show, "2024-05-01T10:00:00Z")
	videotest.SeedFavorite(t, svc.DB, other, "movie", m, "2024-05-02T10:00:00Z")
	videotest.SeedFavorite(t, svc.DB, other, "show", show, "2024-05-02T10:00:00Z")
	videotest.SeedCopy(t, svc.DB, other, "movie", m, "dvd")
	videotest.SeedCopy(t, svc.DB, other, "season", season(t, svc, show, 1396, 1), "dvd")
	drop(t, svc, other, show, "2024-06-01T10:00:00Z")

	if body := titlesJSON(t, snapshotFor(t, svc, me)); body != emptyTitles {
		t.Errorf("my snapshot = %s, want nothing of the other account's", body)
	}
	if body := titlesJSON(t, snapshotFor(t, svc, other)); body == emptyTitles {
		t.Error("the other account's snapshot is empty; the seeds did not land")
	}
}

// In a fresh database the first movie, show, season and episode all get id 1.
// The pair identifies a target, the id alone identifies nothing (D-013): one
// row per kind, each on "1", must land on four different things.
func TestSnapshotKeepsTargetsWithTheSameIDApart(t *testing.T) {
	svc := syncService(t)
	user := videotest.SeedUser(t, svc.DB, "a@example.com")

	m := movie(t, svc, 603, "The Matrix")
	show := videotest.SeedShow(t, svc.DB, 1396, "Breaking Bad")
	se := season(t, svc, show, 1396, 1)
	e := episode(t, svc, show, 1, 1, 62085)
	if m != show || show != se || se != e {
		t.Fatalf("ids = movie %d, show %d, season %d, episode %d; the test needs them equal", m, show, se, e)
	}

	videotest.SeedWatch(t, svc.DB, user, "movie", m, "2024-01-02T20:00:00Z")
	videotest.SeedRating(t, svc.DB, user, "episode", e, 7)
	videotest.SeedWatchlist(t, svc.DB, user, "show", show, "2024-05-01T10:00:00Z")
	videotest.SeedCopy(t, svc.DB, user, "season", se, "dvd")

	const want = `{"movies":[{"tmdbId":603,"title":"The Matrix","watches":["2024-01-02T20:00:00Z"]}],` +
		`"shows":[{"tmdbId":1396,"title":"Breaking Bad","watchlistAt":"2024-05-01T10:00:00Z",` +
		`"episodes":[{"tmdbId":62085,"season":1,"episode":1,"rating":{"value":7,"at":"2026-08-18T00:00:00Z"}}],` +
		`"seasonCopies":[{"season":1,"kind":"dvd","addedAt":"2026-08-19T12:00:00Z"}]}]}`
	if body := titlesJSON(t, snapshotFor(t, svc, user)); body != want {
		t.Errorf("snapshot differs\n got: %s\nwant: %s", body, want)
	}
}

// Rows the document has no place for are not sent: a target that no longer
// exists (polymorphic columns have no foreign key), a season rating (D-020),
// a copy on the CHECK-admitted show and episode targets (D-021), and a state
// row that is not a drop.
func TestSnapshotLeavesOutRowsWithNoPlaceInIt(t *testing.T) {
	svc := syncService(t)
	user := videotest.SeedUser(t, svc.DB, "a@example.com")
	show := videotest.SeedShow(t, svc.DB, 1396, "Breaking Bad")
	se := season(t, svc, show, 1396, 1)
	e := episode(t, svc, show, 1, 1, 62085)

	const gone = 999
	videotest.SeedWatch(t, svc.DB, user, "movie", gone, "2024-01-02T20:00:00Z")
	videotest.SeedWatch(t, svc.DB, user, "episode", gone, "2024-01-02T20:00:00Z")
	videotest.SeedRating(t, svc.DB, user, "movie", gone, 5)
	videotest.SeedRating(t, svc.DB, user, "show", gone, 5)
	videotest.SeedRating(t, svc.DB, user, "episode", gone, 5)
	videotest.SeedWatchlist(t, svc.DB, user, "movie", gone, "2024-05-01T10:00:00Z")
	videotest.SeedWatchlist(t, svc.DB, user, "show", gone, "2024-05-01T10:00:00Z")
	videotest.SeedFavorite(t, svc.DB, user, "movie", gone, "2024-05-02T10:00:00Z")
	videotest.SeedFavorite(t, svc.DB, user, "show", gone, "2024-05-02T10:00:00Z")
	videotest.SeedCopy(t, svc.DB, user, "movie", gone, "dvd")
	videotest.SeedCopy(t, svc.DB, user, "season", gone, "dvd")

	videotest.SeedRating(t, svc.DB, user, "season", se, 6)
	videotest.SeedCopy(t, svc.DB, user, "show", show, "dvd")
	videotest.SeedCopy(t, svc.DB, user, "episode", e, "dvd")
	videotest.SeedShowStatus(t, svc.DB, user, show, "watched")

	if body := titlesJSON(t, snapshotFor(t, svc, user)); body != emptyTitles {
		t.Errorf("snapshot = %s, want none of those rows", body)
	}
}

// While the library scan owns the jellyfin kind (D-033) a hand-set row of it
// is ignored by every details view, so the device is not told about it —
// other kinds on the same title still travel. With no server configured it is
// a shelf label like any other.
func TestSnapshotJellyfinCopiesFollowTheScan(t *testing.T) {
	svc := syncService(t)
	user := videotest.SeedUser(t, svc.DB, "a@example.com")
	m := movie(t, svc, 603, "The Matrix")
	show := videotest.SeedShow(t, svc.DB, 1396, "Breaking Bad")
	se := season(t, svc, show, 1396, 1)
	videotest.SeedCopy(t, svc.DB, user, "movie", m, "jellyfin")
	videotest.SeedCopy(t, svc.DB, user, "movie", m, "dvd")
	videotest.SeedCopy(t, svc.DB, user, "season", se, "jellyfin")

	const handSet = `{"movies":[{"tmdbId":603,"title":"The Matrix","copies":[` +
		`{"kind":"dvd","addedAt":"2026-08-19T12:00:00Z"},{"kind":"jellyfin","addedAt":"2026-08-19T12:00:00Z"}]}],` +
		`"shows":[{"tmdbId":1396,"title":"Breaking Bad",` +
		`"seasonCopies":[{"season":1,"kind":"jellyfin","addedAt":"2026-08-19T12:00:00Z"}]}]}`
	unsynced := snapshotFor(t, svc, user)
	if body := titlesJSON(t, unsynced); body != handSet {
		t.Errorf("no Jellyfin server\n got: %s\nwant: %s", body, handSet)
	}

	withJellyfin(svc)
	// The show had nothing but that copy, so it is not a title any more.
	const synced = `{"movies":[{"tmdbId":603,"title":"The Matrix","copies":[` +
		`{"kind":"dvd","addedAt":"2026-08-19T12:00:00Z"}]}],"shows":[]}`
	scanned := snapshotFor(t, svc, user)
	if body := titlesJSON(t, scanned); body != synced {
		t.Errorf("Jellyfin server configured\n got: %s\nwant: %s", body, synced)
	}
	if scanned.Revision == unsynced.Revision {
		t.Error("the revision did not change with what is served")
	}
}

// The revision is a function of the state and nothing else: the same state
// answers the same value whenever it is asked, and offering it back answers
// "unchanged" — a nil snapshot.
func TestSnapshotRevisionIsStableAndMatches(t *testing.T) {
	svc := syncService(t)
	user := videotest.SeedUser(t, svc.DB, "a@example.com")
	videotest.SeedWatch(t, svc.DB, user, "movie", movie(t, svc, 603, "The Matrix"), "2024-01-02T20:00:00Z")

	first := snapshotFor(t, svc, user)
	svc.Now = func() time.Time { return videotest.FixedClock().Add(72 * time.Hour) }
	if again := snapshotFor(t, svc, user); again.Revision != first.Revision {
		t.Errorf("revision moved with the clock: %s then %s", first.Revision, again.Revision)
	}

	unchanged, err := svc.Snapshot(context.Background(), user, first.Revision)
	if err != nil {
		t.Fatalf("Snapshot: %v", err)
	}
	if unchanged != nil {
		t.Errorf("offering the current revision returned a snapshot (revision %s)", unchanged.Revision)
	}

	for _, stale := range []string{"", "nonsense", first.Revision[:63], first.Revision + "0"} {
		s, err := svc.Snapshot(context.Background(), user, stale)
		if err != nil {
			t.Fatalf("Snapshot(%q): %v", stale, err)
		}
		if s == nil {
			t.Errorf("revision %q matched; only the current one may", stale)
		}
	}
}

// Every kind of write to the user's state moves the revision — that is what a
// hash buys over a counter each writer would have to remember to bump. And
// because it is a hash of the state rather than a count of writes, undoing a
// write returns to the revision the state had before: a device holding that
// one is, correctly, told nothing changed.
func TestSnapshotRevisionMovesWithEveryKindOfWrite(t *testing.T) {
	svc := syncService(t)
	user := videotest.SeedUser(t, svc.DB, "a@example.com")
	m := movie(t, svc, 603, "The Matrix")
	show := videotest.SeedShow(t, svc.DB, 1396, "Breaking Bad")
	e := episode(t, svc, show, 1, 1, 62085)
	se := season(t, svc, show, 1396, 1)

	var watch int64
	steps := []struct {
		name  string
		write func()
		// backTo names the earlier step whose state this one restores; empty
		// for a step that reaches a state not seen before.
		backTo string
	}{
		{"a movie watch", func() { videotest.SeedWatch(t, svc.DB, user, "movie", m, "2024-01-02T20:00:00Z") }, ""},
		{"a rewatch at the same instant", func() { watch = videotest.SeedWatch(t, svc.DB, user, "movie", m, "2024-01-02T20:00:00Z") }, ""},
		{"the rewatch deleted", func() { exec(t, svc.DB, `DELETE FROM user_watch_history WHERE id = ? AND user_id = ?`, watch, user) }, "a movie watch"},
		{"an episode watch", func() { videotest.SeedWatch(t, svc.DB, user, "episode", e, "2024-02-01T20:00:00Z") }, ""},
		{"a rating", func() { videotest.SeedRating(t, svc.DB, user, "movie", m, 7) }, ""},
		{"a rating changed", func() {
			exec(t, svc.DB, `UPDATE user_video_ratings SET rating = 8 WHERE user_id = ? AND target_type = 'movie' AND target_id = ?`, user, m)
		}, ""},
		{"an episode rating", func() { videotest.SeedRating(t, svc.DB, user, "episode", e, 7) }, ""},
		{"a watchlist entry", func() { videotest.SeedWatchlist(t, svc.DB, user, "show", show, "2024-05-01T10:00:00Z") }, ""},
		{"a favorite", func() { videotest.SeedFavorite(t, svc.DB, user, "movie", m, "2024-05-02T10:00:00Z") }, ""},
		{"a movie copy", func() { videotest.SeedCopy(t, svc.DB, user, "movie", m, "dvd") }, ""},
		{"a season copy", func() { videotest.SeedCopy(t, svc.DB, user, "season", se, "dvd") }, ""},
		{"a drop", func() { drop(t, svc, user, show, "2024-06-01T10:00:00Z") }, ""},
		{"an un-drop", func() {
			exec(t, svc.DB, `UPDATE user_show_states SET status = 'watching' WHERE user_id = ? AND show_id = ?`, user, show)
		}, "a season copy"},
	}

	seen := map[string]string{snapshotFor(t, svc, user).Revision: "the empty library"}
	for _, step := range steps {
		step.write()
		revision := snapshotFor(t, svc, user).Revision
		earlier, dup := seen[revision]
		switch {
		case step.backTo != "" && earlier != step.backTo:
			t.Errorf("after %s the revision is %q's, want the one from %q", step.name, earlier, step.backTo)
		case step.backTo == "" && dup:
			t.Errorf("after %s the revision is the one from %q", step.name, earlier)
		case step.backTo == "":
			seen[revision] = step.name
		}
	}
}
