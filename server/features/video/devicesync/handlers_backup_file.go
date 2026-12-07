package devicesync

import (
	"net/http"

	"mbyte.ro/sofalog/httpx"
)

// getBackupFile serves the user's backup file as a download (D-043).
func (h *Handler) getBackupFile(w http.ResponseWriter, r *http.Request) {
	file, name, err := h.svc.BackupFile(r.Context(), httpx.UserIDFrom(r.Context()))
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	// The name is built from a date and constants only, so it needs no quoting
	// beyond the plain form.
	w.Header().Set("Content-Disposition", `attachment; filename="`+name+`"`)
	w.Header().Set("Cache-Control", "no-store")
	httpx.WriteJSON(w, http.StatusOK, file)
}
