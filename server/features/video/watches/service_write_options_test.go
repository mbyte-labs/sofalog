package watches

import (
	"context"
	"errors"
	"testing"
	"time"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/features/video/videotest"
	"mbyte.ro/sofalog/httpx"
)

// The write options exist for the device command batch (D-040). These tests
// hold the writes of this package to what the batch relies on; the batch's own
// tests live in devicesync.

func TestDeleteWatchAt(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	const at = "2026-08-01T20:00:00Z"

	t.Run("removes one of two identical rows and keeps the status", func(t *testing.T) {
		t.Parallel()
		svc := dropService(t)
		user := videotest.SeedUser(t, svc.DB, "a@example.com")
		movie := videotest.SeedHistoryMovie(t, svc.DB)
		videotest.SeedWatch(t, svc.DB, user, "movie", movie.ID, at)
		videotest.SeedWatch(t, svc.DB, user, "movie", movie.ID, at)
		if _, err := svc.MarkWatched(ctx, user, watchAt(common.TrackParams{TargetType: "movie", TargetID: &movie.ID}, "2026-08-02T20:00:00Z")); err != nil {
			t.Fatalf("MarkWatched: %v", err)
		}

		deleted, err := svc.DeleteWatchAt(ctx, user, "movie", movie.ID, at)
		if err != nil || !deleted {
			t.Fatalf("deleted = %v, err = %v; want one row gone", deleted, err)
		}
		if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_watch_history WHERE user_id = ?`, user); n != 2 {
			t.Errorf("rows = %d, want 2", n)
		}
		if got := videotest.MovieStatus(t, svc.DB, user, movie.ID); got != "watched" {
			t.Errorf("status = %q, want watched", got)
		}
	})

	t.Run("the last watch gone un-watches the movie", func(t *testing.T) {
		t.Parallel()
		svc := dropService(t)
		user := videotest.SeedUser(t, svc.DB, "a@example.com")
		movie := videotest.SeedHistoryMovie(t, svc.DB)
		if _, err := svc.MarkWatched(ctx, user, watchAt(common.TrackParams{TargetType: "movie", TargetID: &movie.ID}, at)); err != nil {
			t.Fatalf("MarkWatched: %v", err)
		}
		// Another offset, the same instant: compared as the stored string.
		deleted, err := svc.DeleteWatchAt(ctx, user, "movie", movie.ID, "2026-08-01T22:00:00+02:00")
		if err != nil || !deleted {
			t.Fatalf("deleted = %v, err = %v", deleted, err)
		}
		if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_movie_states WHERE user_id = ?`, user); n != 0 {
			t.Errorf("state rows = %d, want 0 — the recompute must collapse the row", n)
		}
	})

	t.Run("no matching row is a success that changed nothing", func(t *testing.T) {
		t.Parallel()
		svc := dropService(t)
		user := videotest.SeedUser(t, svc.DB, "a@example.com")
		other := videotest.SeedUser(t, svc.DB, "b@example.com")
		movie := videotest.SeedHistoryMovie(t, svc.DB)
		// Another user's watch of the same movie at the same instant, and an
		// EPISODE sharing the movie's id (D-013): neither is this target.
		videotest.SeedWatch(t, svc.DB, other, "movie", movie.ID, at)
		videotest.SeedWatch(t, svc.DB, user, "episode", movie.ID, at)

		deleted, err := svc.DeleteWatchAt(ctx, user, "movie", movie.ID, at)
		if err != nil || deleted {
			t.Fatalf("deleted = %v, err = %v; want nothing deleted and no error", deleted, err)
		}
		if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_watch_history`); n != 2 {
			t.Errorf("rows = %d, want both left alone", n)
		}
	})

	t.Run("refuses what cannot be a watch", func(t *testing.T) {
		t.Parallel()
		svc := dropService(t)
		user := videotest.SeedUser(t, svc.DB, "a@example.com")
		if _, err := svc.DeleteWatchAt(ctx, user, "show", 1, at); !errors.Is(err, httpx.ErrValidation) {
			t.Errorf("a show target: err = %v, want validation", err)
		}
		if _, err := svc.DeleteWatchAt(ctx, user, "movie", 1, "last tuesday"); !errors.Is(err, httpx.ErrValidation) {
			t.Errorf("an unparsable instant: err = %v, want validation", err)
		}
	})
}

func TestWriteOptions(t *testing.T) {
	t.Parallel()
	ctx := context.Background()

	t.Run("the future tolerance stores the instant as sent", func(t *testing.T) {
		t.Parallel()
		svc := dropService(t)
		user := videotest.SeedUser(t, svc.DB, "a@example.com")
		movie := videotest.SeedHistoryMovie(t, svc.DB)
		ahead := videotest.FixedClock().Add(5 * time.Minute).Format(time.RFC3339)
		p := watchAt(common.TrackParams{TargetType: "movie", TargetID: &movie.ID}, ahead)

		// Every other caller keeps the 422.
		if _, err := svc.MarkWatched(ctx, user, p); !errors.Is(err, httpx.ErrValidation) {
			t.Fatalf("without the option: err = %v, want validation", err)
		}
		if _, err := svc.MarkWatched(ctx, user, p, common.WriteFutureTolerance(10*time.Minute)); err != nil {
			t.Fatalf("with the option: %v", err)
		}
		if n := videotest.CountRows(t, svc.DB,
			`SELECT COUNT(*) FROM user_watch_history WHERE user_id = ? AND watched_at = ?`, user, ahead); n != 1 {
			t.Errorf("rows at the sent instant = %d, want 1 — never clamped to now", n)
		}
	})

	t.Run("the hook's error rolls the write back", func(t *testing.T) {
		t.Parallel()
		svc := dropService(t)
		user := videotest.SeedUser(t, svc.DB, "a@example.com")
		movie := videotest.SeedHistoryMovie(t, svc.DB)
		boom := errors.New("boom")
		ran := false
		hook := common.WriteInTx(func(context.Context, db.Tx) error { ran = true; return boom })

		_, err := svc.MarkWatched(ctx, user, watchAt(common.TrackParams{TargetType: "movie", TargetID: &movie.ID}, "2026-08-01T20:00:00Z"), hook)
		if !errors.Is(err, boom) || !ran {
			t.Fatalf("err = %v, ran = %v; want the hook's own error", err, ran)
		}
		if n := videotest.CountRows(t, svc.DB, `SELECT COUNT(*) FROM user_watch_history`); n != 0 {
			t.Errorf("rows = %d, want 0 — the hook and the watch are one transaction", n)
		}
	})

	t.Run("a drop takes the instant, an un-drop the server's clock", func(t *testing.T) {
		t.Parallel()
		svc := dropService(t)
		user := videotest.SeedUser(t, svc.DB, "a@example.com")
		show := videotest.SeedShow(t, svc.DB, 100, "Abandoned")
		e1 := videotest.SeedEpisode(t, svc.DB, show, 1, 1, videotest.Ptr("2026-01-01"))
		videotest.SeedWatch(t, svc.DB, user, "episode", e1, "2026-08-01T20:00:00Z")
		videotest.Recompute(t, svc.DB, user, show)
		updatedAt := func() string {
			var at string
			if err := svc.DB.ReadRow(ctx, `SELECT updated_at FROM user_show_states WHERE user_id = ? AND show_id = ?`,
				user, show).Scan(&at); err != nil {
				t.Fatal(err)
			}
			return at
		}

		const droppedAt = "2026-08-05T09:30:00Z"
		if _, err := svc.DropShow(ctx, user, videotest.ShowPath(show), common.WriteAt(droppedAt)); err != nil {
			t.Fatalf("DropShow: %v", err)
		}
		if got := updatedAt(); got != droppedAt {
			t.Errorf("drop instant = %s, want the device's %s", got, droppedAt)
		}
		if _, err := svc.UndropShow(ctx, user, videotest.ShowPath(show), common.WriteAt(droppedAt)); err != nil {
			t.Fatalf("UndropShow: %v", err)
		}
		if got, want := updatedAt(), videotest.FixedClock().Format(time.RFC3339); got != want {
			t.Errorf("after the un-drop updated_at = %s, want the server's now %s", got, want)
		}
	})
}
