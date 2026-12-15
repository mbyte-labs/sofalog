package imdb

// Status says whether IMDb scores are on for this server (D-042). The OMDb
// key is server-wide config, so the answer is the same for every account; it
// is what Settings → External services shows, and it never reveals the key.
type Status struct {
	Enabled bool `json:"enabled"`
}

// Status reads the configuration only — no OMDb call.
func (s *Service) Status() Status {
	return Status{Enabled: s.IMDbRatings()}
}
