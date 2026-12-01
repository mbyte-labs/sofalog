// Package imdb serves a title's IMDb score, fetched from OMDb with the
// server's key and cached (D-042).
package imdb

import "mbyte.ro/sofalog/features/video/common"

// Service is the imdb feature. The shared dependencies come from the embedded
// common.Core.
type Service struct {
	*common.Core
}

// NewService builds the imdb feature on the shared core.
func NewService(c *common.Core) *Service {
	return &Service{Core: c}
}
