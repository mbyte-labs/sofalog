package auth

import (
	"net/http"
	"strings"
	"testing"
)

func TestPairingHandlers(t *testing.T) {
	t.Parallel()
	database := testDB(t)
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	session := mintSession(t, database, userID)
	h := chainedMux(t, database)
	verifier, challenge := pkcePair("a-verifier-the-app-kept-to-itself-0123456789")
	approve := `{"name":"Pixel 9","code_challenge":"` + challenge + `"}`

	// Approving needs a session.
	if rec := call(h, "POST", "/api/v1/auth/device-pairings", approve, "", ""); rec.Code != http.StatusUnauthorized {
		t.Fatalf("approve without session: %d", rec.Code)
	}
	rec := call(h, "POST", "/api/v1/auth/device-pairings", approve, session, "")
	if rec.Code != http.StatusCreated || rec.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("approve: %d %s", rec.Code, rec.Body)
	}
	code, _ := decodeBody(t, rec)["code"].(string)

	// Redeeming is public: no cookie, no bearer.
	rec = call(h, "POST", "/api/v1/token", `{"code":"`+code+`","code_verifier":"`+verifier+`"}`, "", "")
	if rec.Code != http.StatusCreated || rec.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("redeem: %d %s", rec.Code, rec.Body)
	}
	body := decodeBody(t, rec)
	secret, _ := body["secret"].(string)
	if !strings.HasPrefix(secret, tokenPrefix) || body["base_url"] != testBaseURL {
		t.Fatalf("redeem body: %v", body)
	}

	// The new token cannot approve a pairing: the account prefix refuses it.
	if rec := call(h, "POST", "/api/v1/auth/device-pairings", approve, "", secret); rec.Code != http.StatusForbidden {
		t.Errorf("approve with a token: %d, want 403", rec.Code)
	}
	// At the account's cap the approval says so with its own code, which the
	// page branches on instead of the wording.
	for i := 1; i < maxActiveTokens; i++ {
		if rec := call(h, "POST", "/api/v1/auth/tokens", `{"name":"d"}`, session, ""); rec.Code != http.StatusCreated {
			t.Fatalf("mint %d: %d %s", i, rec.Code, rec.Body)
		}
	}
	rec = call(h, "POST", "/api/v1/auth/device-pairings", approve, session, "")
	if rec.Code != http.StatusUnprocessableEntity || !strings.Contains(rec.Body.String(), `"code":"token_cap"`) {
		t.Errorf("approve at the cap: %d %s", rec.Code, rec.Body)
	}
	// The mint keeps the plain validation code it always had.
	rec = call(h, "POST", "/api/v1/auth/tokens", `{"name":"d"}`, session, "")
	if rec.Code != http.StatusUnprocessableEntity || !strings.Contains(rec.Body.String(), `"code":"validation"`) {
		t.Errorf("mint at the cap: %d %s", rec.Code, rec.Body)
	}

	// A spent code is a 401.
	rec = call(h, "POST", "/api/v1/token", `{"code":"`+code+`","code_verifier":"`+verifier+`"}`, "", "")
	if rec.Code != http.StatusUnauthorized {
		t.Errorf("spent code: %d, want 401", rec.Code)
	}
}
