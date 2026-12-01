package auth

import (
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
)

// call sends one request through the full middleware chain. session is the
// cookie's value and bearer the Authorization token; either may be "".
func call(h http.Handler, method, path, body, session, bearer string) *httptest.ResponseRecorder {
	var reader io.Reader
	if body != "" {
		reader = strings.NewReader(body)
	}
	req := httptest.NewRequest(method, path, reader)
	if session != "" {
		req.AddCookie(&http.Cookie{Name: sessionCookieName, Value: session})
	}
	if bearer != "" {
		req.Header.Set("Authorization", "Bearer "+bearer)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func TestTokenHandlers(t *testing.T) {
	t.Parallel()
	database := testDB(t)
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	otherID := seedUserWithPassword(t, database, "ana@example.test", "hunter2hunter2", false)
	session := mintSession(t, database, userID)
	otherSession := mintSession(t, database, otherID)
	h := chainedMux(t, database)

	// An empty list is an array, never null.
	rec := call(h, "GET", "/api/v1/auth/tokens", "", session, "")
	if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), `"tokens":[]`) {
		t.Fatalf("empty list: %d %s", rec.Code, rec.Body)
	}

	rec = call(h, "POST", "/api/v1/auth/tokens", `{"name":"Pixel 9"}`, session, "")
	if rec.Code != http.StatusCreated {
		t.Fatalf("mint: %d %s", rec.Code, rec.Body)
	}
	if cc := rec.Header().Get("Cache-Control"); cc != "no-store" {
		t.Errorf("mint Cache-Control = %q, want no-store", cc)
	}
	body := decodeBody(t, rec)
	secret, _ := body["secret"].(string)
	token, _ := body["token"].(map[string]any)
	if !strings.HasPrefix(secret, tokenPrefix) {
		t.Fatalf("mint body has no secret: %v", body)
	}
	// The server's own address rides along, from config and not the request.
	if body["base_url"] != testBaseURL {
		t.Errorf("base_url = %v, want %s", body["base_url"], testBaseURL)
	}
	if token["name"] != "Pixel 9" || token["created_at"] == nil {
		t.Errorf("mint token = %v", token)
	}
	if v, present := token["last_used_at"]; !present || v != nil {
		t.Errorf("last_used_at = %v (present %v), want an explicit null", v, present)
	}
	id := strconv.FormatInt(int64(token["id"].(float64)), 10)

	// The list never repeats the secret, nor its hash.
	rec = call(h, "GET", "/api/v1/auth/tokens", "", session, "")
	listed := rec.Body.String()
	if rec.Code != http.StatusOK || !strings.Contains(listed, `"name":"Pixel 9"`) {
		t.Fatalf("list: %d %s", rec.Code, listed)
	}
	if strings.Contains(listed, secret) || strings.Contains(listed, hashToken(secret)) ||
		strings.Contains(listed, "secret") || strings.Contains(listed, "hash") {
		t.Errorf("list leaks the credential: %s", listed)
	}

	// Another account neither sees nor revokes it.
	rec = call(h, "GET", "/api/v1/auth/tokens", "", otherSession, "")
	if !strings.Contains(rec.Body.String(), `"tokens":[]`) {
		t.Errorf("another account's list: %s", rec.Body)
	}
	if rec := call(h, "DELETE", "/api/v1/auth/tokens/"+id, "", otherSession, ""); rec.Code != http.StatusNotFound {
		t.Errorf("revoke by another account: %d", rec.Code)
	}

	// The token authenticates an ordinary API route as its owner.
	rec = call(h, "GET", "/api/v1/protected", "", "", secret)
	if rec.Code != http.StatusOK || int64(decodeBody(t, rec)["user_id"].(float64)) != userID {
		t.Fatalf("bearer on a protected route: %d %s", rec.Code, rec.Body)
	}

	if rec := call(h, "DELETE", "/api/v1/auth/tokens/"+id, "", session, ""); rec.Code != http.StatusNoContent {
		t.Fatalf("revoke: %d %s", rec.Code, rec.Body)
	}
	if rec := call(h, "DELETE", "/api/v1/auth/tokens/"+id, "", session, ""); rec.Code != http.StatusNotFound {
		t.Errorf("second revoke: %d, want 404", rec.Code)
	}
	if rec := call(h, "GET", "/api/v1/protected", "", "", secret); rec.Code != http.StatusUnauthorized {
		t.Errorf("revoked bearer: %d, want 401", rec.Code)
	}
}

func TestTokenHandlerErrors(t *testing.T) {
	t.Parallel()
	database := testDB(t)
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	session := mintSession(t, database, userID)
	h := chainedMux(t, database)

	cases := []struct {
		label, method, path, body, session string
		want                               int
	}{
		{"mint without a session", "POST", "/api/v1/auth/tokens", `{"name":"x"}`, "", http.StatusUnauthorized},
		{"list without a session", "GET", "/api/v1/auth/tokens", "", "", http.StatusUnauthorized},
		{"revoke without a session", "DELETE", "/api/v1/auth/tokens/1", "", "", http.StatusUnauthorized},
		{"mint with a malformed body", "POST", "/api/v1/auth/tokens", `{`, session, http.StatusBadRequest},
		{"mint with no name", "POST", "/api/v1/auth/tokens", `{}`, session, http.StatusUnprocessableEntity},
		{"mint with a blank name", "POST", "/api/v1/auth/tokens", `{"name":"  "}`, session, http.StatusUnprocessableEntity},
		{"revoke a non-integer id", "DELETE", "/api/v1/auth/tokens/abc", "", session, http.StatusBadRequest},
		{"revoke an unknown id", "DELETE", "/api/v1/auth/tokens/999", "", session, http.StatusNotFound},
	}
	for _, tc := range cases {
		if rec := call(h, tc.method, tc.path, tc.body, tc.session, ""); rec.Code != tc.want {
			t.Errorf("%s: %d, want %d (%s)", tc.label, rec.Code, tc.want, rec.Body)
		}
	}
}
