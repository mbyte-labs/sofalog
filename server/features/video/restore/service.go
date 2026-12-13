// Package restore implements the three file imports: restoring a Ticket Box
// backup (D-023), importing sofalog's own backup file (D-040, D-043), and
// restoring a Trakt account from its export archive (D-045).
package restore

import (
	"context"
	"mbyte.ro/sofalog/features/video/common"
)

// Service is the restore feature. The shared dependencies and catalog
// operations come from the embedded common.Core.
type Service struct {
	*common.Core

	// restore holds each user's jobs (D-023, D-040, D-045): in memory, the
	// last one of each kind, alive until the next start or the process ends.
	restore *restoreRunner

	// pulls is the TMDB account feature's setup pull, which a Trakt restore
	// that overwrites must not run beside (D-045). Nil reads as "not running".
	pulls PullGate
}

// PullGate is the TMDB account feature's "the setup pull is running for this
// user" (D-036). restore may not import that feature (D-037), so the wiring
// hands it in.
type PullGate interface {
	PullRunning(userID int64) bool
}

// GatePulls sets the gate an overwriting Trakt restore asks before it deletes
// the library. Called once, by the wiring, before any request is served.
func (s *Service) GatePulls(p PullGate) {
	s.pulls = p
}

// NewService builds the restore feature on the shared core.
func NewService(c *common.Core) *Service {
	return &Service{Core: c, restore: newRestoreRunner()}
}

// ImportRunning reports whether a file import of any kind is running for
// the user. It is what the device command batch asks before it applies
// anything (D-040): an import replaces a title's state with the file's when it
// reaches that title, so a command applied to a title it has not reached yet
// would be erased by it. video.go hands this service to devicesync, which may
// not import this package (D-037).
func (s *Service) ImportRunning(userID int64) bool {
	return s.restore.running(userID)
}

// Run blocks until ctx ends, then cancels every running restore and waits
// for them to stop. A cancelled restore fails with code "cancelled": the
// groups it had committed stay, the one in flight rolls back with its
// transaction, and the user runs the file again.
func (s *Service) Run(ctx context.Context) {
	<-ctx.Done()
	s.restore.cancelAll()
	s.restore.wg.Wait()
}
