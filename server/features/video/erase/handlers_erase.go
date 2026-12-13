package erase

import (
	"net/http"

	"mbyte.ro/sofalog/httpx"
)

// deleteLibrary removes the signed-in user's whole video library (D-044).
func (h *Handler) deleteLibrary(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	if err := h.svc.DeleteLibrary(ctx, httpx.UserIDFrom(ctx), httpx.TokenIDFrom(ctx) != 0); err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
