package auth

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"strings"
	"time"
	"unicode/utf8"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/httpx"
)

const (
	// tokenPrefix marks a string as a sofalog API token, so one found in a
	// log or a paste is recognisable for what it is.
	tokenPrefix = "sfl_"
	// maxActiveTokens bounds how many live tokens one account may hold.
	maxActiveTokens = 20
	// maxTokenNameLen is the longest device name, in characters.
	maxTokenNameLen = 64
	// tokenTouchAfter is how stale last_used_at must be before an
	// authenticated request rewrites it — at most one UPDATE per token per
	// hour instead of one per request.
	tokenTouchAfter = time.Hour
)

// APIToken is the public shape of a token: what the device list shows. It
// never carries the secret or its hash.
type APIToken struct {
	ID        int64  `json:"id"`
	Name      string `json:"name"`
	CreatedAt string `json:"created_at"`
	// LastUsedAt is null until the token authenticates a request. It is
	// written at most once an hour, so it reads as "around then".
	LastUsedAt *string `json:"last_used_at"`
}

// MintedToken is the answer to a mint: the token's row plus its secret, the
// one and only time the secret leaves the server.
type MintedToken struct {
	Token  APIToken `json:"token"`
	Secret string   `json:"secret"`
}

// MintToken issues a new API token for userID (D-040's device pairing). Only
// the SHA-256 of the secret is stored: the secret is 32 random bytes, so a
// fast hash is enough and lets the middleware find the row by equality. It
// works the same under OIDC — a session mints it, no password is involved
// (D-018).
func (s *Service) MintToken(ctx context.Context, userID int64, name string) (MintedToken, error) {
	name, err := validateTokenName(name)
	if err != nil {
		return MintedToken{}, err
	}
	random, err := newSessionToken()
	if err != nil {
		return MintedToken{}, err
	}
	secret := tokenPrefix + random
	now := s.now().UTC().Format(time.RFC3339)

	var id int64
	err = s.db.InTx(ctx, func(tx db.Tx) error {
		n, err := countActiveAPITokens(ctx, tx, userID)
		if err != nil {
			return err
		}
		if n >= maxActiveTokens {
			return errTokenCap()
		}
		id, err = insertAPIToken(ctx, tx, userID, name, hashToken(secret), now)
		return err
	})
	if err != nil {
		return MintedToken{}, err
	}
	return MintedToken{
		Token:  APIToken{ID: id, Name: name, CreatedAt: now},
		Secret: secret,
	}, nil
}

// errTokenCap is the refusal of one token too many. The mint and the pairing
// approval both give it, so the two cannot word the limit differently.
func errTokenCap() error {
	return fmt.Errorf("%w: at most %d tokens per account; revoke one first",
		httpx.ErrValidation, maxActiveTokens)
}

// ListTokens returns userID's live tokens, newest first.
func (s *Service) ListTokens(ctx context.Context, userID int64) ([]APIToken, error) {
	rows, err := listAPITokens(ctx, s.db, userID)
	if err != nil {
		return nil, err
	}
	out := make([]APIToken, 0, len(rows))
	for _, r := range rows {
		out = append(out, APIToken{
			ID:         r.ID,
			Name:       r.Name,
			CreatedAt:  r.CreatedAt,
			LastUsedAt: nullableString(r.LastUsedAt),
		})
	}
	return out, nil
}

// RevokeToken ends one of userID's tokens. Not idempotent: it names one live
// row, so a repeat — like another user's id — is ErrNotFound.
func (s *Service) RevokeToken(ctx context.Context, userID, tokenID int64) error {
	now := s.now().UTC().Format(time.RFC3339)
	return s.db.InTx(ctx, func(tx db.Tx) error {
		return revokeAPIToken(ctx, tx, userID, tokenID, now)
	})
}

// RevokePresentedToken ends the token a request itself presented — the one
// thing a token may do to a token (D-040), and what the Android app calls
// when it unlinks. tokenID is the id the middleware stamped on the request:
// zero means the request came with a session, which presents no token and is
// refused. It can reach no other token, since it names none.
//
// Unlike RevokeToken it never answers "not found": the middleware has just
// authenticated this token, so a row that is no longer live was revoked from
// the web in between, and the caller's intent is met either way.
func (s *Service) RevokePresentedToken(ctx context.Context, userID, tokenID int64) error {
	if tokenID == 0 {
		return fmt.Errorf("%w: this route answers an API token only", httpx.ErrForbidden)
	}
	err := s.RevokeToken(ctx, userID, tokenID)
	if errors.Is(err, httpx.ErrNotFound) {
		return nil
	}
	return err
}

// AuthenticateToken resolves a bearer token for the middleware, to its user
// and to the token's own id — which the middleware stamps on the request so a
// route can tell a paired device from a browser. Tokens never expire; a
// revoked or unknown one is ErrUnauthorized. last_used_at is rewritten only
// once it is tokenTouchAfter old.
func (s *Service) AuthenticateToken(ctx context.Context, secret string) (User, int64, error) {
	if !strings.HasPrefix(secret, tokenPrefix) {
		// Not one of ours: answer without a database read.
		return User{}, 0, fmt.Errorf("%w: no valid token", httpx.ErrUnauthorized)
	}
	user, tokenID, lastUsedAt, err := getAPITokenUser(ctx, s.db, hashToken(secret))
	if err != nil {
		return User{}, 0, err
	}
	now := s.now().UTC()
	if lastUsedAt.Valid {
		last, err := time.Parse(time.RFC3339, lastUsedAt.String)
		if err != nil {
			return User{}, 0, fmt.Errorf("parsing token last use %q: %w", lastUsedAt.String, err)
		}
		if now.Sub(last) < tokenTouchAfter {
			return user, tokenID, nil
		}
	}
	err = s.db.InTx(ctx, func(tx db.Tx) error {
		return touchAPIToken(ctx, tx, tokenID, now.Format(time.RFC3339))
	})
	if err != nil {
		return User{}, 0, err
	}
	return user, tokenID, nil
}

// hashToken is the one definition of how a secret becomes api_tokens.token_hash.
func hashToken(secret string) string {
	sum := sha256.Sum256([]byte(secret))
	return hex.EncodeToString(sum[:])
}

func validateTokenName(name string) (string, error) {
	name = strings.TrimSpace(name)
	if name == "" || utf8.RuneCountInString(name) > maxTokenNameLen {
		return "", fmt.Errorf("%w: token name must be 1-%d characters", httpx.ErrValidation, maxTokenNameLen)
	}
	return name, nil
}
