package imdb

import (
	"net/http"

	"mbyte.ro/sofalog/httpx"
)

// Server config, the same for every account: the user id is not read.
func (h *Handler) getIMDbStatus(w http.ResponseWriter, _ *http.Request) {
	httpx.WriteJSON(w, http.StatusOK, h.svc.Status())
}
