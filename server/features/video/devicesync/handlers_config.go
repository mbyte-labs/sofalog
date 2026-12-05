package devicesync

import (
	"net/http"

	"mbyte.ro/sofalog/httpx"
)

// getConfig serves the configuration a linked device follows. Whether the
// caller is a device is the middleware's fact (a token id on the request);
// what that means for this route is the service's rule.
func (h *Handler) getConfig(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	config, err := h.svc.Config(ctx, httpx.UserIDFrom(ctx), httpx.TokenIDFrom(ctx) != 0)
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	httpx.WriteJSON(w, http.StatusOK, config)
}

// getOMDbKey hands a paired device the server's OMDb key, asked for only once
// its user chose to use it. The answer carries a key, so nothing between here
// and the device may keep a copy.
func (h *Handler) getOMDbKey(w http.ResponseWriter, r *http.Request) {
	key, err := h.svc.OMDbKey(httpx.TokenIDFrom(r.Context()) != 0)
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	httpx.WriteJSON(w, http.StatusOK, key)
}
