package restore

import (
	"encoding/json"
	"net/http"

	"mbyte.ro/sofalog/httpx"
)

// postBackupImport starts an import of the Android app's own backup file for
// the caller — a linked device, by its token, though a session is answered
// too (D-040). A whole library, so it takes the restore's body limit. As with
// the Ticket Box upload the body is decoded only as far as raw JSON here: the
// service owns the format probe and the strict decode, because "this is not a
// sofalog backup" is a 422 with a reason.
func (h *Handler) postBackupImport(w http.ResponseWriter, r *http.Request) {
	var raw json.RawMessage
	if err := httpx.DecodeJSONLimit(r, &raw, restoreMaxBodyBytes); err != nil {
		httpx.WriteError(w, http.StatusBadRequest, "invalid_body", err.Error())
		return
	}
	job, err := h.svc.StartBackupImport(r.Context(), httpx.UserIDFrom(r.Context()), raw)
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusAccepted, job)
}

// getBackupImport reports the caller's current or most recent backup import —
// the poll target while one runs, and the report afterwards.
func (h *Handler) getBackupImport(w http.ResponseWriter, r *http.Request) {
	job, err := h.svc.BackupImportStatus(httpx.UserIDFrom(r.Context()))
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, job)
}
