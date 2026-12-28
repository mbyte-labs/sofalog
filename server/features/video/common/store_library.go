package common

import (
	"context"

	"mbyte.ro/sofalog/db"
)

// LibraryTables are the per-user tables that make up a video library, in the
// order they are emptied. The outbox goes first so no queued push outlives the
// row it describes.
//
// The two state tables are deleted outright rather than recomputed. Status is
// otherwise written only by status.go, but with no watch left its recompute
// would delete the row anyway, and "dropped" — the one value a recompute
// carries through — is meant to go here too.
//
// The one foreign key between these tables is user_video_list_items.list_id,
// which references user_video_lists (D-048) — which is why the items are
// emptied before their lists, and the one place where the order between two
// entries matters. No table outside the list references any of them. The
// polymorphic ones need no
// target_type: the predicate is the user, not a target.
//
// A new per-user library table must be added here: the list is what "Delete
// movies and shows" (D-044) and a Trakt restore that overwrites (D-045) remove.
var LibraryTables = []string{
	"user_tmdb_sync",
	"user_watch_history",
	"user_movie_states",
	"user_show_states",
	"user_video_ratings",
	"user_video_watchlist",
	"user_video_favorites",
	"user_video_copies",
	// Custom lists (D-048): the items before the lists they belong to.
	"user_video_list_items",
	"user_video_lists",
}

// DeleteLibrary empties every library table of one user's rows. The table
// names are the constants above, never input. It queues nothing for TMDB and
// writes no pending_deletions row: the catalog and its artwork stay.
func DeleteLibrary(ctx context.Context, tx db.Tx, userID int64) error {
	for _, table := range LibraryTables {
		if _, err := tx.Exec(ctx, `DELETE FROM `+table+` WHERE user_id = ?`, userID); err != nil {
			return err
		}
	}
	return nil
}
