package restore

import (
	"io"
	"net/http"

	"mbyte.ro/sofalog/httpx"
)

// readTraktArchive reads the upload of the two Trakt routes: the export's zip,
// as the body itself — not JSON and not a form. It takes the restore's body
// limit; the archive is a megabyte or so, compressed. False means the response
// has been written.
func readTraktArchive(w http.ResponseWriter, r *http.Request) ([]byte, bool) {
	archive, err := io.ReadAll(http.MaxBytesReader(w, r.Body, restoreMaxBodyBytes))
	if err != nil {
		httpx.WriteError(w, http.StatusBadRequest, "invalid_body", "the upload could not be read, or is larger than 32 MB")
		return nil, false
	}
	return archive, true
}

// postTraktPreview reads a Trakt export and reports what restoring it would
// bring (D-045). It writes nothing.
func (h *Handler) postTraktPreview(w http.ResponseWriter, r *http.Request) {
	archive, ok := readTraktArchive(w, r)
	if !ok {
		return
	}
	preview, err := h.svc.PreviewTraktExport(archive)
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, preview)
}

// postTraktRestore starts restoring a Trakt export for the caller. `mode` says
// what happens to the library the export does not describe: `merge` leaves it,
// `overwrite` deletes it first.
func (h *Handler) postTraktRestore(w http.ResponseWriter, r *http.Request) {
	archive, ok := readTraktArchive(w, r)
	if !ok {
		return
	}
	job, err := h.svc.StartTraktRestore(r.Context(), httpx.UserIDFrom(r.Context()), archive, r.URL.Query().Get("mode"))
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusAccepted, job)
}

// getTraktRestore reports the caller's current or most recent Trakt restore —
// the poll target while one runs, and the report afterwards.
func (h *Handler) getTraktRestore(w http.ResponseWriter, r *http.Request) {
	job, err := h.svc.TraktRestoreStatus(httpx.UserIDFrom(r.Context()))
	if err != nil {
		httpx.WriteServiceError(w, r, err)
		return
	}
	httpx.WriteJSON(w, http.StatusOK, job)
}
