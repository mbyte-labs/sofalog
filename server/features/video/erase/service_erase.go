package erase

import (
	"context"
	"fmt"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/features/video/common"
	"mbyte.ro/sofalog/httpx"
)

// DeleteLibrary removes everything the user has recorded about movies and
// shows — watch history, both kinds of state row, ratings, watchlist,
// favorites, owned copies — and the TMDB pushes still queued for them, in one
// transaction (D-044).
//
// What it leaves alone, each on purpose:
//   - the catalog rows and their artwork: they are shared, and D-008's sweep
//     is not built, so like the account delete this queues no pending_deletions;
//   - the TMDB account link, and everything ON TMDB: no "delete" is enqueued,
//     the outbox is only emptied — exactly what the Android app's delete does;
//   - user_sync_commands, the device batch's ledger of applied command ids: a
//     phone re-sending a command it already had acknowledged must still be
//     told so rather than have it applied a second time;
//   - the account, its settings, sessions and device tokens.
//
// A linked phone needs nothing said to it: the snapshot's revision is a hash
// of its content, so the now-empty library is a new revision and the phone
// takes it at its next pull.
//
// viaToken refuses a device token: this is the web app's action, and a phone
// has no command for it.
func (s *Service) DeleteLibrary(ctx context.Context, userID int64, viaToken bool) error {
	if viaToken {
		return fmt.Errorf("%w: a device token cannot delete the library", httpx.ErrForbidden)
	}
	if s.gates.Imports != nil && s.gates.Imports.ImportRunning(userID) {
		return fmt.Errorf("%w: an import is running for this account", httpx.ErrConflict)
	}
	if s.gates.Pulls != nil && s.gates.Pulls.PullRunning(userID) {
		return fmt.Errorf("%w: a TMDB import is running for this account", httpx.ErrConflict)
	}
	return s.DB.InTx(ctx, func(tx db.Tx) error {
		return common.DeleteLibrary(ctx, tx, userID)
	})
}
