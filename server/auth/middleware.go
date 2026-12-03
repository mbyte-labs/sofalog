package auth

import (
	"errors"
	"net/http"
	"strings"

	"mbyte.ro/sofalog/httpx"
)

// publicAPI lists the only API operations reachable without a session. Keyed
// "METHOD path" — everything else under /api/ fails closed with a 401, so a
// future route that forgets auth is inaccessible rather than exposed.
var publicAPI = map[string]bool{
	"GET /api/v1/health":       true,
	"GET /api/v1/auth/session": true,
	"POST /api/v1/auth/setup":  true,
	"POST /api/v1/auth/login":  true,
	"POST /api/v1/auth/logout": true,
	// The sign-in round trip: both legs happen before any session exists.
	"GET /api/v1/auth/oidc/start":    true,
	"GET /api/v1/auth/oidc/callback": true,
	// A device redeeming its pairing code holds no credential yet; the code
	// and its verifier are the credential (D-040).
	"POST /api/v1/token": true,
}

// accountAPIPrefix is the part of the API an API token cannot reach: minting,
// listing and revoking tokens, passwords, emails, users. A leaked token must
// not be able to mint another or take the account over (D-040). The one thing
// a token may do to a token is end itself, and that route — DELETE
// /api/v1/token — sits outside this prefix so the rule here needs no exception.
const accountAPIPrefix = "/api/v1/auth/"

// What an API token may reach under /api/: the video component, which is all a
// paired device speaks (D-040), plus the health probe and the route where a
// token ends itself. Everything else answers 403 — an allow-list, so a route
// added later (the games component, an admin surface) is closed to tokens
// until someone decides otherwise, the same fail-closed posture publicAPI
// gives a request with no credential at all.
const tokenAPIPrefix = "/api/v1/video/"

var tokenAPIPaths = map[string]bool{
	"/api/v1/health": true,
	"/api/v1/token":  true,
}

// tokenMayReach reports whether a token-authenticated request may go on. Paths
// outside /api/ are the SPA shell and its assets, public to everyone.
func tokenMayReach(path string) bool {
	if !strings.HasPrefix(path, "/api/") {
		return true
	}
	return strings.HasPrefix(path, tokenAPIPrefix) || tokenAPIPaths[path]
}

// Sessions is the auth middleware. It resolves the request's credential — an
// API token in the Authorization header, else the session cookie — into a
// user id on the context (any path), slides the session expiry when due, and
// enforces authentication on every /api/ route not in publicAPI. Non-API
// paths always pass — the SPA shell must load so the login page can render.
//
// A bearer token wins over a cookie and never falls back to it: a request
// that presents a sofalog token is judged by that token alone, and reaches
// only what tokenMayReach allows — the video API, never the account. A bearer
// credential that is not a sofalog token is not ours to judge — see
// bearerToken.
func Sessions(svc *Service, cookie CookieConfig) httpx.Middleware {
	return func(next http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if secret, ok := bearerToken(r); ok {
				user, tokenID, err := svc.AuthenticateToken(r.Context(), secret)
				switch {
				case err == nil:
				case errors.Is(err, httpx.ErrUnauthorized):
					httpx.WriteError(w, http.StatusUnauthorized, "unauthorized", "invalid or revoked API token")
					return
				default:
					httpx.WriteServiceError(w, r, err)
					return
				}
				// One prefix, no exceptions — the public routes under it
				// included, so the rule cannot be argued route by route.
				if strings.HasPrefix(r.URL.Path, accountAPIPrefix) {
					httpx.WriteError(w, http.StatusForbidden, "forbidden", "API tokens cannot reach account routes")
					return
				}
				if !tokenMayReach(r.URL.Path) {
					httpx.WriteError(w, http.StatusForbidden, "forbidden", "API tokens reach the video API only")
					return
				}
				// The token's id rides along with the user's: it is how a
				// route knows the caller is a paired device (D-040).
				ctx := httpx.WithTokenID(httpx.WithUserID(r.Context(), user.ID), tokenID)
				next.ServeHTTP(w, r.WithContext(ctx))
				return
			}

			if token := cookieToken(r); token != "" {
				user, refreshed, err := svc.Authenticate(r.Context(), token)
				switch {
				case err == nil:
					r = r.WithContext(httpx.WithUserID(r.Context(), user.ID))
					if refreshed != nil {
						// Re-issue before next writes the response header.
						setSessionCookie(w, cookie, token)
					}
				case errors.Is(err, httpx.ErrUnauthorized):
					// Invalid or expired token: drop the cookie so the
					// browser stops sending it, then continue as anonymous —
					// enforcement below decides whether that is enough.
					clearSessionCookie(w, cookie)
				default:
					httpx.WriteServiceError(w, r, err)
					return
				}
			}

			if strings.HasPrefix(r.URL.Path, "/api/") &&
				httpx.UserIDFrom(r.Context()) == 0 &&
				!publicAPI[r.Method+" "+r.URL.Path] {
				httpx.WriteError(w, http.StatusUnauthorized, "unauthorized", "authentication required")
				return
			}
			next.ServeHTTP(w, r)
		})
	}
}

// bearerToken returns the sofalog API token of an "Authorization: Bearer …"
// header. The scheme is case-insensitive (RFC 9110); any other scheme, or no
// header, is "not a token request" and leaves the cookie path to decide.
//
// So is a bearer credential without the sfl_ prefix. It cannot be one of ours,
// and a reverse proxy that signs its users in may forward its own bearer token
// upstream on every request: answering that 401 would lock the whole app out,
// the SPA shell included. It grants nothing here — the request goes on exactly
// as if the header were absent.
func bearerToken(r *http.Request) (string, bool) {
	scheme, value, found := strings.Cut(r.Header.Get("Authorization"), " ")
	if !found || !strings.EqualFold(scheme, "Bearer") {
		return "", false
	}
	value = strings.TrimSpace(value)
	if !strings.HasPrefix(value, tokenPrefix) {
		return "", false
	}
	return value, true
}
