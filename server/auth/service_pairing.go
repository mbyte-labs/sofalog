package auth

import (
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"errors"
	"fmt"
	"sync"
	"time"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/httpx"
)

// The Android app pairs through the browser (D-040): it opens this server's
// approval page, the signed-in user allows the device there, and the page
// hands the app a one-time pairing code through the app's own link scheme.
// The app then exchanges the code for an API token. The token itself never
// travels in a link — only the code does, and the code is useless without the
// verifier the app kept to itself (RFC 7636's S256, the PKCE technique), so an
// app that intercepts the link gains nothing.

const (
	// pairingTTL is how long an approved code waits for the app to redeem it:
	// long enough to tap "Open Sofalog" and switch apps, short enough that a
	// code left in a browser's history is dead.
	pairingTTL = 5 * time.Minute
	// maxPendingPairings bounds the codes one account may hold unredeemed; the
	// oldest goes first. Nothing legitimate needs more than one at a time.
	maxPendingPairings = 5
	// challengeLen is the length of an unpadded base64url SHA-256 digest.
	challengeLen = 43
)

// PairingCode is the approval's answer: the code the page hands to the app.
type PairingCode struct {
	Code      string `json:"code"`
	ExpiresAt string `json:"expires_at"`
}

// pendingPairing is one approved, unredeemed code.
type pendingPairing struct {
	userID    int64
	name      string
	challenge string
	expires   time.Time
	created   time.Time
}

// pairings holds the pending codes in memory: they live minutes, a restart
// costs the user one more tap, and a table would need a sweeper for nothing.
type pairings struct {
	mu      sync.Mutex
	pending map[string]pendingPairing
}

func newPairings() *pairings {
	return &pairings{pending: map[string]pendingPairing{}}
}

// ApprovePairing is the signed-in user allowing a device on the approval page.
// challenge is the app's S256 code challenge; name is the device name the
// token will carry, validated now so a bad one fails on the page, not in the
// app.
func (s *Service) ApprovePairing(ctx context.Context, userID int64, name, challenge string) (PairingCode, error) {
	name, err := validateTokenName(name)
	if err != nil {
		return PairingCode{}, err
	}
	if !validChallenge(challenge) {
		return PairingCode{}, fmt.Errorf("%w: code_challenge must be an unpadded base64url SHA-256 digest", httpx.ErrValidation)
	}
	// The token cap is the mint's rule, asked here too: a full account must
	// hear of it on the approval page, where the message can be read and acted
	// on, not in the app after the code is spent. The mint still decides — a
	// token minted between this check and the redemption is refused there.
	err = s.db.ReadTx(ctx, func(tx db.Tx) error {
		n, err := countActiveAPITokens(ctx, tx, userID)
		if err != nil {
			return err
		}
		if n >= maxActiveTokens {
			// Its own envelope code, so the page can tell "revoke a device
			// first" from a link that is wrong, without reading the wording.
			return httpx.WithCode("token_cap", errTokenCap())
		}
		return nil
	})
	if err != nil {
		return PairingCode{}, err
	}
	code, err := newSessionToken()
	if err != nil {
		return PairingCode{}, err
	}
	now := s.now().UTC()
	p := pendingPairing{userID: userID, name: name, challenge: challenge, expires: now.Add(pairingTTL), created: now}

	s.pairings.mu.Lock()
	defer s.pairings.mu.Unlock()
	s.pairings.prune(now)
	s.pairings.capUser(userID)
	s.pairings.pending[code] = p
	return PairingCode{Code: code, ExpiresAt: p.expires.Format(time.RFC3339)}, nil
}

// RedeemPairing exchanges an approved code and the app's verifier for an API
// token. The code is spent by the first attempt, right or wrong, so a verifier
// cannot be guessed at. Every refusal is the same 401: an unknown, spent,
// expired or mismatched code tells the caller nothing about which.
func (s *Service) RedeemPairing(ctx context.Context, code, verifier string) (MintedToken, error) {
	s.pairings.mu.Lock()
	p, ok := s.pairings.pending[code]
	delete(s.pairings.pending, code)
	s.pairings.mu.Unlock()

	refused := fmt.Errorf("%w: pairing code is invalid or expired; pair again from the app", httpx.ErrUnauthorized)
	if !ok || !s.now().UTC().Before(p.expires) {
		return MintedToken{}, refused
	}
	sum := sha256.Sum256([]byte(verifier))
	got := base64.RawURLEncoding.EncodeToString(sum[:])
	if subtle.ConstantTimeCompare([]byte(got), []byte(p.challenge)) != 1 {
		return MintedToken{}, refused
	}
	// DeleteUser drops the account's codes; this covers a delete that landed
	// between that and the lookup above, which the token's foreign key would
	// otherwise turn into a 500 rather than the one refusal.
	if _, err := getUserByID(ctx, s.db, p.userID); errors.Is(err, httpx.ErrNotFound) {
		return MintedToken{}, refused
	} else if err != nil {
		return MintedToken{}, err
	}
	return s.MintToken(ctx, p.userID, p.name)
}

// prune drops expired codes. Called under mu.
func (ps *pairings) prune(now time.Time) {
	for code, p := range ps.pending {
		if !now.Before(p.expires) {
			delete(ps.pending, code)
		}
	}
}

// dropUser forgets every pending code of userID.
func (ps *pairings) dropUser(userID int64) {
	ps.mu.Lock()
	defer ps.mu.Unlock()
	for code, p := range ps.pending {
		if p.userID == userID {
			delete(ps.pending, code)
		}
	}
}

// capUser makes room for one more of userID's codes, dropping the oldest.
// Called under mu.
func (ps *pairings) capUser(userID int64) {
	for {
		n := 0
		oldest := ""
		var oldestAt time.Time
		for code, p := range ps.pending {
			if p.userID != userID {
				continue
			}
			n++
			if oldest == "" || p.created.Before(oldestAt) {
				oldest, oldestAt = code, p.created
			}
		}
		if n < maxPendingPairings {
			return
		}
		delete(ps.pending, oldest)
	}
}

func validChallenge(c string) bool {
	if len(c) != challengeLen {
		return false
	}
	_, err := base64.RawURLEncoding.DecodeString(c)
	return err == nil
}
