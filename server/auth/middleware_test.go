package auth

import (
	"context"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/httpx"
)

// chainedMux assembles the middleware stack exactly as main.go does, with the
// auth routes registered plus a protected stub API route and a stub SPA
// handler at /.
func chainedMux(t *testing.T, database *db.DB) http.Handler {
	t.Helper()
	svc := NewService(database, nil, "UTC")
	mux := http.NewServeMux()
	NewHandler(svc, rootCookie(), testBaseURL).RegisterRoutes(mux)
	mux.HandleFunc("GET /api/v1/health", func(w http.ResponseWriter, r *http.Request) {
		httpx.WriteJSON(w, http.StatusOK, map[string]string{"status": "ok"})
	})
	protected := func(w http.ResponseWriter, r *http.Request) {
		httpx.WriteJSON(w, http.StatusOK, map[string]int64{
			"user_id":  httpx.UserIDFrom(r.Context()),
			"token_id": httpx.TokenIDFrom(r.Context()),
		})
	}
	mux.HandleFunc("GET /api/v1/protected", protected)
	// The same stub inside the video component — the part of the API a token
	// may reach (D-040); the one above stands for everything else.
	mux.HandleFunc("GET /api/v1/video/protected", protected)
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		w.Write([]byte("<!doctype html>"))
	})
	return httpx.Chain(mux,
		httpx.RequestID,
		httpx.RealIP(nil),
		httpx.Logging,
		httpx.Recover,
		Sessions(svc, rootCookie()),
	)
}

func get(h http.Handler, path, token string) *httptest.ResponseRecorder {
	req := httptest.NewRequest("GET", path, nil)
	if token != "" {
		req.AddCookie(&http.Cookie{Name: sessionCookieName, Value: token})
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func TestMiddlewareFailsClosed(t *testing.T) {
	t.Parallel()
	database := testDB(t)
	seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	h := chainedMux(t, database)

	// No cookie: every API route 401s...
	rec := get(h, "/api/v1/protected", "")
	if rec.Code != http.StatusUnauthorized {
		t.Errorf("protected without cookie: %d", rec.Code)
	}
	// ...including ones that do not exist — fail closed, don't leak routes.
	if rec := get(h, "/api/v1/does-not-exist", ""); rec.Code != http.StatusUnauthorized {
		t.Errorf("unknown API path without cookie: %d", rec.Code)
	}

	// The public allowlist stays reachable.
	for _, path := range []string{"/api/v1/health", "/api/v1/auth/session"} {
		if rec := get(h, path, ""); rec.Code != http.StatusOK {
			t.Errorf("GET %s without cookie: %d", path, rec.Code)
		}
	}

	// Non-API paths always pass — the SPA must load to show the login page,
	// including on a deep-route refresh.
	for _, path := range []string{"/", "/video/history"} {
		if rec := get(h, path, ""); rec.Code != http.StatusOK {
			t.Errorf("GET %s without cookie: %d", path, rec.Code)
		}
	}
}

func TestMiddlewareStampsUser(t *testing.T) {
	t.Parallel()
	database := testDB(t)
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	token := mintSession(t, database, userID)
	h := chainedMux(t, database)

	rec := get(h, "/api/v1/protected", token)
	if rec.Code != http.StatusOK {
		t.Fatalf("protected with session: %d, body %s", rec.Code, rec.Body)
	}
	body := decodeBody(t, rec)
	if int64(body["user_id"].(float64)) != userID {
		t.Errorf("handler saw user %v, want %d", body["user_id"], userID)
	}
}

func TestMiddlewareRejectsBadTokens(t *testing.T) {
	t.Parallel()
	database := testDB(t)
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	expired := mintSessionExpiring(t, database, userID, time.Now().UTC().Add(-time.Hour))
	h := chainedMux(t, database)

	for name, token := range map[string]string{"garbage": "nope", "expired": expired} {
		rec := get(h, "/api/v1/protected", token)
		if rec.Code != http.StatusUnauthorized {
			t.Errorf("%s token: %d", name, rec.Code)
		}
		// The dead cookie gets cleared so the browser stops sending it.
		cleared := false
		for _, c := range rec.Result().Cookies() {
			if c.Name == sessionCookieName && c.MaxAge < 0 {
				cleared = true
			}
		}
		if !cleared {
			t.Errorf("%s token: cookie not cleared", name)
		}
	}
}

func TestMiddlewareSlidesExpiry(t *testing.T) {
	t.Parallel()
	database := testDB(t)
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	// Session past the refresh threshold: >refreshAfter of its TTL burnt.
	token := mintSessionExpiring(t, database, userID, time.Now().UTC().Add(sessionTTL-refreshAfter-time.Hour))
	h := chainedMux(t, database)

	rec := get(h, "/api/v1/protected", token)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d", rec.Code)
	}
	reissued := false
	for _, c := range rec.Result().Cookies() {
		if c.Name == sessionCookieName && c.Value == token && c.MaxAge == int(sessionTTL.Seconds()) {
			reissued = true
		}
	}
	if !reissued {
		t.Error("no re-issued session cookie on a refresh-due request")
	}

	// A fresh session must NOT be re-issued on every request.
	fresh := mintSession(t, database, userID)
	rec = get(h, "/api/v1/protected", fresh)
	for _, c := range rec.Result().Cookies() {
		if c.Name == sessionCookieName {
			t.Errorf("fresh session got a Set-Cookie: %+v", c)
		}
	}
}

// A bearer token authenticates the video API and nothing else under /api/ —
// never the account routes — and is judged alone: it neither falls back to a cookie nor touches it.
func TestMiddlewareBearerToken(t *testing.T) {
	t.Parallel()
	database := testDB(t)
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", true)
	otherID := seedUserWithPassword(t, database, "ana@example.test", "hunter2hunter2", false)
	session := mintSession(t, database, otherID)
	svc := NewService(database, nil, "UTC")
	minted, err := svc.MintToken(context.Background(), userID, "phone")
	if err != nil {
		t.Fatalf("MintToken: %v", err)
	}
	h := chainedMux(t, database)

	// Valid token: the handler sees the token's user...
	rec := call(h, "GET", "/api/v1/video/protected", "", "", minted.Secret)
	if rec.Code != http.StatusOK {
		t.Fatalf("valid bearer: %d %s", rec.Code, rec.Body)
	}
	seen := decodeBody(t, rec)
	if int64(seen["user_id"].(float64)) != userID {
		t.Fatalf("valid bearer: user %v, want %d", seen["user_id"], userID)
	}
	// ...and the token's own id, which a cookie request never carries: it is
	// what the one device-only route asks for (D-040).
	if got := int64(seen["token_id"].(float64)); got != minted.Token.ID || got == 0 {
		t.Errorf("bearer token id = %d, want %d", got, minted.Token.ID)
	}
	if byCookie := decodeBody(t, call(h, "GET", "/api/v1/protected", "", session, "")); byCookie["token_id"].(float64) != 0 {
		t.Errorf("a cookie request carries token id %v", byCookie["token_id"])
	}
	// ...even beside another user's cookie: the bearer wins.
	rec = call(h, "GET", "/api/v1/video/protected", "", session, minted.Secret)
	if rec.Code != http.StatusOK || int64(decodeBody(t, rec)["user_id"].(float64)) != userID {
		t.Errorf("bearer beside a cookie: %d %s", rec.Code, rec.Body)
	}
	// The scheme is case-insensitive.
	req := httptest.NewRequest("GET", "/api/v1/video/protected", nil)
	req.Header.Set("Authorization", "bearer "+minted.Secret)
	lower := httptest.NewRecorder()
	h.ServeHTTP(lower, req)
	if lower.Code != http.StatusOK {
		t.Errorf("lower-case scheme: %d", lower.Code)
	}

	// A bad token is a 401 even with a perfectly good cookie beside it, on
	// public routes too, and the cookie is left alone.
	for _, path := range []string{"/api/v1/protected", "/api/v1/health", "/"} {
		rec := call(h, "GET", path, "", session, "sfl_not-a-real-token")
		if rec.Code != http.StatusUnauthorized {
			t.Errorf("bad bearer on %s: %d, want 401", path, rec.Code)
		}
		if len(rec.Result().Cookies()) != 0 {
			t.Errorf("bad bearer on %s set a cookie: %v", path, rec.Result().Cookies())
		}
	}
	if rec := call(h, "GET", "/api/v1/protected", "", session, ""); rec.Code != http.StatusOK {
		t.Errorf("the cookie stopped working after a bad bearer: %d", rec.Code)
	}

	// Account routes refuse a token outright — the public ones included,
	// and an admin's token is no exception.
	for _, tc := range []struct{ method, path string }{
		{"GET", "/api/v1/auth/tokens"},
		{"POST", "/api/v1/auth/tokens"},
		{"DELETE", "/api/v1/auth/tokens/1"},
		{"GET", "/api/v1/auth/users"},
		{"PUT", "/api/v1/auth/users/1/password"},
		{"GET", "/api/v1/auth/session"},
		{"POST", "/api/v1/auth/logout"},
		{"GET", "/api/v1/auth/does-not-exist"},
	} {
		rec := call(h, tc.method, tc.path, `{"name":"x"}`, "", minted.Secret)
		if rec.Code != http.StatusForbidden || errorCode(t, rec) != "forbidden" {
			t.Errorf("%s %s with a bearer: %d, want 403", tc.method, tc.path, rec.Code)
		}
	}
	// Outside the account routes a token reaches the video API, the health
	// probe and the SPA shell — and nothing else under /api/: a route of any
	// other component is closed to it, though a session reaches it.
	for path, want := range map[string]int{
		"/api/v1/video/protected": http.StatusOK,
		"/api/v1/health":          http.StatusOK,
		"/":                       http.StatusOK,
		"/api/v1/protected":       http.StatusForbidden,
		"/api/v1/games/anything":  http.StatusForbidden,
		"/api/v1/video":           http.StatusForbidden,
		"/api/v1/token/other":     http.StatusForbidden,
	} {
		if rec := call(h, "GET", path, "", "", minted.Secret); rec.Code != want {
			t.Errorf("GET %s with a bearer: %d, want %d", path, rec.Code, want)
		}
	}
	if rec := call(h, "GET", "/api/v1/protected", "", session, ""); rec.Code != http.StatusOK {
		t.Errorf("a session on a non-video route: %d, want 200", rec.Code)
	}
	// Nothing was minted through the token.
	if list, _ := svc.ListTokens(context.Background(), userID); len(list) != 1 {
		t.Errorf("tokens after the refused mint = %d, want 1", len(list))
	}

	// Nor is a bearer credential that is not a sofalog token — a reverse proxy
	// may forward its own on every request. It is ignored, not refused: the
	// cookie decides, the SPA shell still loads, and alone it grants nothing.
	const foreign = "eyJhbGciOiJSUzI1NiJ9.proxy.token"
	rec = call(h, "GET", "/api/v1/protected", "", session, foreign)
	if rec.Code != http.StatusOK {
		t.Fatalf("a foreign bearer beside a cookie: %d %s, want the cookie to decide", rec.Code, rec.Body)
	}
	seen = decodeBody(t, rec)
	if int64(seen["user_id"].(float64)) != otherID || seen["token_id"].(float64) != 0 {
		t.Errorf("a foreign bearer beside a cookie: %v, want the cookie's user and no token id", seen)
	}
	if rec := call(h, "GET", "/", "", "", foreign); rec.Code != http.StatusOK {
		t.Errorf("a foreign bearer on the SPA shell: %d, want 200", rec.Code)
	}
	if rec := call(h, "GET", "/api/v1/protected", "", "", foreign); rec.Code != http.StatusUnauthorized {
		t.Errorf("a foreign bearer alone on a protected route: %d, want 401", rec.Code)
	}

	// Another Authorization scheme is not a token request: the cookie decides.
	req = httptest.NewRequest("GET", "/api/v1/protected", nil)
	req.Header.Set("Authorization", "Basic dXNlcjpwYXNz")
	req.AddCookie(&http.Cookie{Name: sessionCookieName, Value: session})
	basic := httptest.NewRecorder()
	h.ServeHTTP(basic, req)
	if basic.Code != http.StatusOK || int64(decodeBody(t, basic)["user_id"].(float64)) != otherID {
		t.Errorf("Basic header beside a cookie: %d %s", basic.Code, basic.Body)
	}
}

// The routes a linked phone calls outside the linked protocol's own prefix
// stay reachable by its token: the TMDB account screen reads the server's link
// and flips its switches through the web's own routes (D-040), and a device
// ends its token through DELETE /api/v1/token. A narrowing of tokenAPIPrefix
// would break those screens without failing any other test.
func TestTokenMayReachTheDeviceRoutes(t *testing.T) {
	t.Parallel()
	for path, want := range map[string]bool{
		"/api/v1/video/tmdb/link":      true,
		"/api/v1/video/tmdb/link/sync": true,
		"/api/v1/video/sync/config":    true,
		"/api/v1/token":                true,
		"/api/v1/auth/tokens":          false,
		"/api/v1/games/library":        false,
	} {
		if got := tokenMayReach(path); got != want {
			t.Errorf("tokenMayReach(%q) = %v, want %v", path, got, want)
		}
	}
}
