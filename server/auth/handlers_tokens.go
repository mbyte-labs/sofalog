package auth

import (
	"net/http"

	"mbyte.ro/sofalog/httpx"
)

// The API token routes are session-only: the middleware refuses a
// token-authenticated request on every /api/v1/auth/ path, so a token can
// neither list nor mint nor revoke tokens. The one exception is not under
// that prefix at all: deleteOwnToken, where a token ends itself.

// mintResponse is the mint's body: the service's answer plus the server's own
// address, which together are everything a device needs to pair — the SPA
// shows them once, as text. BaseURL is server config riding the DTO, like
// streaming.region.
type mintResponse struct {
	MintedToken
	BaseURL string `json:"base_url"`
}

// postToken mints a token for the signed-in user. The response is the only
// place its secret ever appears.
func (h *Handler) postToken(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name string `json:"name"`
	}
	if err := httpx.DecodeJSON(r, &req); err != nil {
		httpx.WriteError(w, http.StatusBadRequest, "invalid_body", err.Error())
		return
	}
	minted, err := h.svc.MintToken(r.Context(), httpx.UserIDFrom(r.Context()), req.Name)
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	// The secret must not sit in a proxy or browser cache.
	w.Header().Set("Cache-Control", "no-store")
	httpx.WriteJSON(w, http.StatusCreated, mintResponse{MintedToken: minted, BaseURL: h.baseURL})
}

func (h *Handler) getTokens(w http.ResponseWriter, r *http.Request) {
	tokens, err := h.svc.ListTokens(r.Context(), httpx.UserIDFrom(r.Context()))
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, map[string][]APIToken{"tokens": tokens})
}

func (h *Handler) deleteToken(w http.ResponseWriter, r *http.Request) {
	id, err := pathID(r)
	if err != nil {
		httpx.WriteError(w, http.StatusBadRequest, "invalid_id", "token id must be an integer")
		return
	}
	if err := h.svc.RevokeToken(r.Context(), httpx.UserIDFrom(r.Context()), id); err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// deleteOwnToken revokes the token the request presented (D-040's unlink). It
// takes no id: the middleware's stamp is the only way to name the token, so a
// caller cannot reach any other. A session presents none; that refusal is the
// service's.
func (h *Handler) deleteOwnToken(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	if err := h.svc.RevokePresentedToken(ctx, httpx.UserIDFrom(ctx), httpx.TokenIDFrom(ctx)); err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// postDevicePairing is the approval page's "Allow" (D-040): the signed-in user
// approves the device that opened the page, and the answer's code goes back to
// the app through its link. Session only, like every /api/v1/auth/ route.
func (h *Handler) postDevicePairing(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name          string `json:"name"`
		CodeChallenge string `json:"code_challenge"`
	}
	if err := httpx.DecodeJSON(r, &req); err != nil {
		httpx.WriteError(w, http.StatusBadRequest, "invalid_body", err.Error())
		return
	}
	code, err := h.svc.ApprovePairing(r.Context(), httpx.UserIDFrom(r.Context()), req.Name, req.CodeChallenge)
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	httpx.WriteJSON(w, http.StatusCreated, code)
}

// postRedeemPairing is the app exchanging an approved code for its token. It
// is public — the app holds no credential yet — and judges nothing but the
// code and its verifier. The answer is the mint's, base_url included.
func (h *Handler) postRedeemPairing(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Code         string `json:"code"`
		CodeVerifier string `json:"code_verifier"`
	}
	if err := httpx.DecodeJSON(r, &req); err != nil {
		httpx.WriteError(w, http.StatusBadRequest, "invalid_body", err.Error())
		return
	}
	minted, err := h.svc.RedeemPairing(r.Context(), req.Code, req.CodeVerifier)
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	httpx.WriteJSON(w, http.StatusCreated, mintResponse{MintedToken: minted, BaseURL: h.baseURL})
}
