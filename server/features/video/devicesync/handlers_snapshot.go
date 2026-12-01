package devicesync

import (
	"net/http"

	"mbyte.ro/sofalog/httpx"
)

// getSnapshot serves the user's snapshot, or no body at all when the caller
// already holds it. The revision passes through as received — it is opaque
// here too, and one that matches nothing is simply answered in full.
func (h *Handler) getSnapshot(w http.ResponseWriter, r *http.Request) {
	snapshot, err := h.svc.Snapshot(r.Context(), httpx.UserIDFrom(r.Context()), r.URL.Query().Get("revision"))
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	if snapshot == nil {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, snapshot)
}
