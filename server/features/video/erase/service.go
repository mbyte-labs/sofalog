// Package erase deletes a user's whole video library on their say-so (D-044):
// Settings → Delete data in the web app. It imports only video/common; the two
// jobs it must not run beside belong to other features and reach it as the
// Gates below, handed in by the wiring (video.go).
package erase

import "mbyte.ro/sofalog/features/video/common"

// ImportGate is the restore feature's "a file import is running for this user".
type ImportGate interface {
	ImportRunning(userID int64) bool
}

// PullGate is the TMDB account feature's "the setup pull is running for this
// user" (D-036).
type PullGate interface {
	PullRunning(userID int64) bool
}

// Gates are the two jobs that write a user's library in the background, one
// title at a time. A delete beside either would be half undone by the titles
// the job had not reached yet, so the delete is refused while one runs.
type Gates struct {
	Imports ImportGate
	Pulls   PullGate
}

// Service is the erase feature. The shared dependencies come from the embedded
// common.Core.
type Service struct {
	*common.Core
	gates Gates
}

// NewService builds the erase feature on the shared core. Either gate may be
// nil (a test that needs none), which reads as "nothing is running".
func NewService(c *common.Core, gates Gates) *Service {
	return &Service{Core: c, gates: gates}
}
