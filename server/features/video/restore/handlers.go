package restore

import "net/http"

type Handler struct {
	svc *Service
}

func NewHandler(svc *Service) *Handler {
	return &Handler{svc: svc}
}

// RegisterRoutes registers the feature's /api/v1 routes on mux.
func (h *Handler) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("POST /api/v1/video/restore/ticket-box", h.postTicketBoxRestore)
	mux.HandleFunc("GET /api/v1/video/restore/ticket-box", h.getTicketBoxRestore)
	// The Android app's own backup file (D-040). Under the linked protocol's
	// prefix, where its only caller looks for it, and registered here because
	// it is a restore job in every other respect.
	mux.HandleFunc("POST /api/v1/video/sync/backup", h.postBackupImport)
	mux.HandleFunc("GET /api/v1/video/sync/backup", h.getBackupImport)
}
