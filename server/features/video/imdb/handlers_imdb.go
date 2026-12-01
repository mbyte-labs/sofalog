package imdb

import (
	"net/http"

	"mbyte.ro/sofalog/httpx"
)

// The score is the same for every account, so the user id is not read: the
// session middleware has already refused an anonymous request.
func (h *Handler) getIMDbRating(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	rating, err := h.svc.Rating(r.Context(), RatingParams{
		IMDBID:  q.Get("imdb_id"),
		Season:  q.Get("season"),
		Episode: q.Get("episode"),
	})
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, rating)
}
