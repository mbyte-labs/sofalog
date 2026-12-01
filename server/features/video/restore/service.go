// Package restore implements the two file imports: restoring a Ticket Box
// backup (D-023), and importing the Android app's own backup file for a linked
// device (D-040).
package restore

import (
	"context"
	"mbyte.ro/sofalog/features/video/common"
)

// Service is the restore feature. The shared dependencies and catalog
// operations come from the embedded common.Core.
type Service struct {
	*common.Core

	// restore holds each user's jobs (D-023, D-040): in memory, the last one
	// of each kind, alive until the next start or the process ends.
	restore *restoreRunner
}

// NewService builds the restore feature on the shared core.
func NewService(c *common.Core) *Service {
	return &Service{Core: c, restore: newRestoreRunner()}
}

// ImportRunning reports whether a file import of either kind is running for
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
