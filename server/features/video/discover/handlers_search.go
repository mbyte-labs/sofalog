package discover

import (
	"net/http"

	"mbyte.ro/sofalog/httpx"
)

// Live TMDB data, marked against THIS user's library by a local join.
func (h *Handler) searchVideo(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	results, err := h.svc.Search(r.Context(), httpx.UserIDFrom(r.Context()), SearchParams{
		Q:    q.Get("q"),
		Type: q.Get("type"),
	})
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, results)
}
