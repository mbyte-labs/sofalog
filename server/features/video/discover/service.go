// Package discover implements search, the trending / discover lists (D-034)
// and the "For you" list (D-046).
package discover

import "mbyte.ro/sofalog/features/video/common"

// Service is the discover feature. The shared dependencies and catalog
// operations come from the embedded common.Core.
type Service struct {
	*common.Core
}

// NewService builds the discover feature on the shared core.
func NewService(c *common.Core) *Service {
	return &Service{Core: c}
}
