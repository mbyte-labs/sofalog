package httpx

import (
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestDecodeJSONLimit(t *testing.T) {
	t.Parallel()
	body := `{"name": "abc"}`
	var dst struct {
		Name string `json:"name"`
	}

	t.Run("a body at the limit decodes", func(t *testing.T) {
		t.Parallel()
		r := httptest.NewRequest("POST", "/", strings.NewReader(body))
		if err := DecodeJSONLimit(r, &dst, int64(len(body))); err != nil {
			t.Fatalf("DecodeJSONLimit: %v", err)
		}
	})

	t.Run("a body one byte over the limit is refused", func(t *testing.T) {
		t.Parallel()
		r := httptest.NewRequest("POST", "/", strings.NewReader(body))
		if err := DecodeJSONLimit(r, &dst, int64(len(body))-1); err == nil {
			t.Fatal("DecodeJSONLimit accepted an oversize body")
		}
	})

	t.Run("DecodeJSON keeps the default cap", func(t *testing.T) {
		t.Parallel()
		big := `{"name": "` + strings.Repeat("x", maxBodyBytes) + `"}`
		r := httptest.NewRequest("POST", "/", strings.NewReader(big))
		if err := DecodeJSON(r, &dst); err == nil {
			t.Fatal("DecodeJSON accepted a body over 1 MiB")
		}
	})
}

func TestWithCode(t *testing.T) {
	t.Parallel()
	err := WithCode("token_cap", fmt.Errorf("%w: too many", ErrValidation))
	if !errors.Is(err, ErrValidation) {
		t.Fatal("WithCode hid the sentinel")
	}
	rec := httptest.NewRecorder()
	WriteServiceError(rec, httptest.NewRequest("POST", "/", nil), err)
	if rec.Code != http.StatusUnprocessableEntity {
		t.Errorf("status = %d, want the sentinel's 422", rec.Code)
	}
	if body := rec.Body.String(); !strings.Contains(body, `"code":"token_cap"`) ||
		!strings.Contains(body, "too many") {
		t.Errorf("body = %s", body)
	}

	// Without it, the sentinel's own code.
	rec = httptest.NewRecorder()
	WriteServiceError(rec, httptest.NewRequest("POST", "/", nil), fmt.Errorf("%w: x", ErrValidation))
	if !strings.Contains(rec.Body.String(), `"code":"validation"`) {
		t.Errorf("plain body = %s", rec.Body.String())
	}
}
