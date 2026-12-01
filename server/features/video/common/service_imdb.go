package common

// IMDbRatings reports whether an OMDb key is configured (D-042). It rides the
// movie, show and episode details DTOs as `imdb_ratings` — server config on
// the DTO, like jellyfin_synced — and is what makes a page ask for the score.
func (s *Core) IMDbRatings() bool {
	return s.OMDb.Configured()
}
