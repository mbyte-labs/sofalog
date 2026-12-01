package devicesync

import (
	"encoding/json"
	"net/http"

	"mbyte.ro/sofalog/httpx"
)

// commandBatch is the body of POST /video/sync/commands. Each command stays
// raw here: the service reads them one by one, so a field a newer app added to
// one command cannot fail the whole body.
type commandBatch struct {
	Commands []json.RawMessage `json:"commands"`
}

// postCommands replays a linked device's queued writes and answers each by id.
// A well-formed batch is always a 200, whatever became of its commands — a
// refusal or a retry is that command's result, not the request's status.
//
// The envelope is read as leniently as its commands are. httpx.DecodeJSON
// refuses an unknown field, and the app is usually the newer side: a field it
// added beside `commands` would then be a 400 on every push, and nothing it
// queued would ever reach the server. So the body is taken raw — the size cap
// and the trailing-data check still apply — and decoded here without that rule.
func (h *Handler) postCommands(w http.ResponseWriter, r *http.Request) {
	var raw json.RawMessage
	if err := httpx.DecodeJSON(r, &raw); err != nil {
		httpx.WriteError(w, http.StatusBadRequest, "invalid_body", err.Error())
		return
	}
	var body commandBatch
	if err := json.Unmarshal(raw, &body); err != nil {
		httpx.WriteError(w, http.StatusBadRequest, "invalid_body", "invalid JSON body: "+err.Error())
		return
	}
	results, err := h.svc.ApplyCommands(r.Context(), httpx.UserIDFrom(r.Context()), body.Commands)
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, results)
}
