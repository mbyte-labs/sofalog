package common

import "context"

// TMDBSyncKinds is the three ongoing-sync switches (D-036): whether a local
// write of that kind queues a push. They govern FUTURE writes only.
type TMDBSyncKinds struct {
	Ratings   bool `json:"ratings"`
	Watchlist bool `json:"watchlist"`
	Favorites bool `json:"favorites"`
}

// TMDBLinkState is the public half of a user's TMDB account link (D-029,
// D-036) — everything about it that may leave the server. It is the one
// reading both GET /video/tmdb/link and a linked device's configuration read
// (D-040) are built from, so the two cannot describe a link differently. The
// zero value is "not linked". The session id is not here and is not read to
// build it.
type TMDBLinkState struct {
	Linked bool
	// Broken is set when TMDB refused the stored session: the row is kept so
	// the account can still be named, and nothing is queued until the user
	// links again.
	Broken    bool
	Username  *string
	LinkedAt  *string
	SetupDone bool
	Sync      TMDBSyncKinds
}

// TMDBLinkState reads userID's link. A pure local read — the username was
// stored at link time — and "no link" is the zero value, not an error.
func (s *Core) TMDBLinkState(ctx context.Context, userID int64) (TMDBLinkState, error) {
	return getTMDBLinkState(ctx, s.DB, userID)
}

// KickTMDBSync wakes the worker without blocking: the channel holds one
// pending kick, and a second while one waits is redundant. Nil-safe, because
// a Core built by hand in a test has no channel. Called AFTER a transaction
// commits, never inside one — the worker must not race the row's own commit.
func (s *Core) KickTMDBSync() {
	if s.TMDBSyncKick == nil {
		return
	}
	select {
	case s.TMDBSyncKick <- struct{}{}:
	default:
	}
}
