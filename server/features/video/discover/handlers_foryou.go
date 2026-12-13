package discover

import (
	"net/http"

	"mbyte.ro/sofalog/httpx"
)

// The "For you" list (D-046): a local read of the user's own titles and the
// recommendations stored with them — no provider call, no write.
func (h *Handler) getForYou(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	page, err := h.svc.ForYou(r.Context(), httpx.UserIDFrom(r.Context()), ForYouParams{
		Type: q.Get("type"),
		Page: q.Get("page"),
	})
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, page)
}
