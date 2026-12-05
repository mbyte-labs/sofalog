package devicesync

import "net/http"

type Handler struct {
	svc *Service
}

func NewHandler(svc *Service) *Handler {
	return &Handler{svc: svc}
}

// RegisterRoutes registers the feature's /api/v1 routes on mux.
func (h *Handler) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/v1/video/sync/snapshot", h.getSnapshot)
	mux.HandleFunc("GET /api/v1/video/sync/config", h.getConfig)
	mux.HandleFunc("GET /api/v1/video/sync/omdb-key", h.getOMDbKey)
	mux.HandleFunc("POST /api/v1/video/sync/commands", h.postCommands)
}
