package httpx

import (
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
)

// maxBodyBytes caps JSON request bodies; nothing in the API needs more.
const maxBodyBytes = 1 << 20

// errorEnvelope is the one error shape every endpoint returns:
//
//	{ "error": { "code": "invalid_body", "message": "…" } }
//
// code is a stable machine string the SPA can branch on; message is human text.
type errorEnvelope struct {
	Error errorBody `json:"error"`
}

type errorBody struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

// WriteJSON encodes v as the response body with the given status.
func WriteJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	if err := json.NewEncoder(w).Encode(v); err != nil {
		slog.Error("encoding response", "err", err)
	}
}

// WriteError writes the error envelope. Never pass a raw Go error string as
// message on a 500 path — use WriteServiceError.
func WriteError(w http.ResponseWriter, status int, code, message string) {
	WriteJSON(w, status, errorEnvelope{Error: errorBody{Code: code, Message: message}})
}

// DecodeJSON decodes a request body into dst, rejecting unknown fields,
// trailing garbage and bodies over 1 MiB.
func DecodeJSON(r *http.Request, dst any) error {
	return DecodeJSONLimit(r, dst, maxBodyBytes)
}

// DecodeJSONLimit is DecodeJSON with the body cap chosen by the caller. The
// only route that needs more than the default is the backup restore, whose
// body is a whole export file; everything else keeps the 1 MiB default so a
// bigger cap is an explicit, visible choice at the one call site that wants it.
func DecodeJSONLimit(r *http.Request, dst any, maxBytes int64) error {
	dec := json.NewDecoder(http.MaxBytesReader(nil, r.Body, maxBytes))
	dec.DisallowUnknownFields()
	if err := dec.Decode(dst); err != nil {
		return fmt.Errorf("invalid JSON body: %w", err)
	}
	if dec.More() {
		return errors.New("invalid JSON body: unexpected trailing data")
	}
	return nil
}

// LogServiceError records an error on a path that cannot answer with the
// error envelope — the OIDC callback redirects the browser instead, and
// without this the cause would be lost entirely.
func LogServiceError(r *http.Request, err error) {
	slog.Error("service error",
		"err", err,
		"request_id", RequestIDFrom(r.Context()),
		"method", r.Method,
		"path", r.URL.Path,
	)
}

// codedError narrows a sentinel-wrapped error's envelope code: the status
// still comes from the sentinel it wraps, only the code is more specific.
type codedError struct {
	code string
	err  error
}

func (e *codedError) Error() string { return e.err.Error() }
func (e *codedError) Unwrap() error { return e.err }

// WithCode gives err — which must wrap one of the sentinels — a more specific
// envelope code than its sentinel's, for the one case a client must branch on
// without reading the human message. The status is unchanged.
func WithCode(code string, err error) error {
	return &codedError{code: code, err: err}
}

// WriteServiceError is the single sentinel→status mapping. Unrecognized
// errors become a 500: logged with the request id, message never leaked.
func WriteServiceError(w http.ResponseWriter, r *http.Request, err error) {
	code := func(sentinel string) string {
		var c *codedError
		if errors.As(err, &c) {
			return c.code
		}
		return sentinel
	}
	switch {
	case errors.Is(err, ErrValidation):
		WriteError(w, http.StatusUnprocessableEntity, code("validation"), err.Error())
	case errors.Is(err, ErrNotFound):
		WriteError(w, http.StatusNotFound, code("not_found"), err.Error())
	case errors.Is(err, ErrConflict):
		WriteError(w, http.StatusConflict, code("conflict"), err.Error())
	case errors.Is(err, ErrForbidden):
		WriteError(w, http.StatusForbidden, code("forbidden"), err.Error())
	case errors.Is(err, ErrUnauthorized):
		WriteError(w, http.StatusUnauthorized, code("unauthorized"), err.Error())
	case errors.Is(err, ErrProviderUnavailable):
		WriteError(w, http.StatusServiceUnavailable, code("provider_unavailable"), err.Error())
	default:
		slog.Error("internal error",
			"err", err,
			"request_id", RequestIDFrom(r.Context()),
			"method", r.Method,
			"path", r.URL.Path,
		)
		WriteError(w, http.StatusInternalServerError, "internal", "internal server error")
	}
}
