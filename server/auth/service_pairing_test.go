package auth

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"strings"
	"testing"
	"time"

	"mbyte.ro/sofalog/httpx"
)

// pkcePair is a verifier and its S256 challenge, as the app makes them.
func pkcePair(verifier string) (string, string) {
	sum := sha256.Sum256([]byte(verifier))
	return verifier, base64.RawURLEncoding.EncodeToString(sum[:])
}

func TestPairingRedeem(t *testing.T) {
	t.Parallel()
	svc, database := testService(t)
	ctx := context.Background()
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	verifier, challenge := pkcePair("a-verifier-the-app-kept-to-itself-0123456789")

	code, err := svc.ApprovePairing(ctx, userID, "  Pixel 9  ", challenge)
	if err != nil {
		t.Fatalf("approve: %v", err)
	}
	if code.ExpiresAt != testNow.Add(pairingTTL).Format(time.RFC3339) {
		t.Errorf("expires_at = %s", code.ExpiresAt)
	}
	minted, err := svc.RedeemPairing(ctx, code.Code, verifier)
	if err != nil {
		t.Fatalf("redeem: %v", err)
	}
	if !strings.HasPrefix(minted.Secret, tokenPrefix) || minted.Token.Name != "Pixel 9" {
		t.Fatalf("minted = %+v", minted)
	}
	user, _, err := svc.AuthenticateToken(ctx, minted.Secret)
	if err != nil || user.ID != userID {
		t.Fatalf("token authenticates as %d, %v", user.ID, err)
	}

	// Single use: the same code again is refused.
	if _, err := svc.RedeemPairing(ctx, code.Code, verifier); !errors.Is(err, httpx.ErrUnauthorized) {
		t.Errorf("second redeem: %v, want unauthorized", err)
	}
}

func TestPairingRefusals(t *testing.T) {
	t.Parallel()
	ctx := context.Background()
	verifier, challenge := pkcePair("a-verifier-the-app-kept-to-itself-0123456789")

	t.Run("wrong verifier spends the code", func(t *testing.T) {
		t.Parallel()
		svc, database := testService(t)
		userID := seedUserWithPassword(t, database, "a@example.test", "hunter2hunter2", false)
		code, err := svc.ApprovePairing(ctx, userID, "Phone", challenge)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := svc.RedeemPairing(ctx, code.Code, "not-the-verifier"); !errors.Is(err, httpx.ErrUnauthorized) {
			t.Fatalf("wrong verifier: %v", err)
		}
		// The right verifier after a wrong one finds the code gone.
		if _, err := svc.RedeemPairing(ctx, code.Code, verifier); !errors.Is(err, httpx.ErrUnauthorized) {
			t.Errorf("after a wrong attempt: %v, want unauthorized", err)
		}
	})

	t.Run("expired", func(t *testing.T) {
		t.Parallel()
		svc, database := testService(t)
		userID := seedUserWithPassword(t, database, "a@example.test", "hunter2hunter2", false)
		code, err := svc.ApprovePairing(ctx, userID, "Phone", challenge)
		if err != nil {
			t.Fatal(err)
		}
		svc.now = func() time.Time { return testNow.Add(pairingTTL) }
		if _, err := svc.RedeemPairing(ctx, code.Code, verifier); !errors.Is(err, httpx.ErrUnauthorized) {
			t.Errorf("expired: %v, want unauthorized", err)
		}
	})

	t.Run("unknown code", func(t *testing.T) {
		t.Parallel()
		svc, _ := testService(t)
		if _, err := svc.RedeemPairing(ctx, "nope", verifier); !errors.Is(err, httpx.ErrUnauthorized) {
			t.Errorf("unknown: %v, want unauthorized", err)
		}
	})

	t.Run("bad challenge and name", func(t *testing.T) {
		t.Parallel()
		svc, database := testService(t)
		userID := seedUserWithPassword(t, database, "a@example.test", "hunter2hunter2", false)
		for _, c := range []string{"", "short", strings.Repeat("a", 42) + "=", strings.Repeat("+", 43)} {
			if _, err := svc.ApprovePairing(ctx, userID, "Phone", c); !errors.Is(err, httpx.ErrValidation) {
				t.Errorf("challenge %q: %v, want validation", c, err)
			}
		}
		if _, err := svc.ApprovePairing(ctx, userID, "  ", challenge); !errors.Is(err, httpx.ErrValidation) {
			t.Errorf("blank name: %v, want validation", err)
		}
	})

	t.Run("a full account is refused at the approval", func(t *testing.T) {
		t.Parallel()
		svc, database := testService(t)
		userID := seedUserWithPassword(t, database, "a@example.test", "hunter2hunter2", false)
		var first int64
		for i := 0; i < maxActiveTokens; i++ {
			minted, err := svc.MintToken(ctx, userID, "device")
			if err != nil {
				t.Fatal(err)
			}
			if i == 0 {
				first = minted.Token.ID
			}
		}
		// Refused on the page, before any code exists to be spent.
		if _, err := svc.ApprovePairing(ctx, userID, "Phone", challenge); !errors.Is(err, httpx.ErrValidation) {
			t.Fatalf("approve at the cap: %v, want validation", err)
		}
		// Revoking one makes the same approval good.
		if err := svc.RevokeToken(ctx, userID, first); err != nil {
			t.Fatal(err)
		}
		code, err := svc.ApprovePairing(ctx, userID, "Phone", challenge)
		if err != nil {
			t.Fatalf("approve after a revoke: %v", err)
		}
		if _, err := svc.RedeemPairing(ctx, code.Code, verifier); err != nil {
			t.Errorf("redeem after a revoke: %v", err)
		}
	})

	t.Run("a deleted account's code is refused", func(t *testing.T) {
		t.Parallel()
		svc, database := testService(t)
		admin := seedUserWithPassword(t, database, "admin@example.test", "hunter2hunter2", true)
		userID := seedUserWithPassword(t, database, "a@example.test", "hunter2hunter2", false)
		code, err := svc.ApprovePairing(ctx, userID, "Phone", challenge)
		if err != nil {
			t.Fatal(err)
		}
		if err := svc.DeleteUser(ctx, admin, userID); err != nil {
			t.Fatal(err)
		}
		if _, err := svc.RedeemPairing(ctx, code.Code, verifier); !errors.Is(err, httpx.ErrUnauthorized) {
			t.Errorf("redeem after delete: %v, want unauthorized", err)
		}
	})

	t.Run("a code whose account vanished before the lookup is refused", func(t *testing.T) {
		t.Parallel()
		svc, _ := testService(t)
		// Pending as DeleteUser would leave it if the delete landed mid-redeem.
		svc.pairings.pending["orphan"] = pendingPairing{
			userID: 999, name: "Phone", challenge: challenge,
			expires: testNow.Add(pairingTTL), created: testNow,
		}
		if _, err := svc.RedeemPairing(ctx, "orphan", verifier); !errors.Is(err, httpx.ErrUnauthorized) {
			t.Errorf("redeem for a missing user: %v, want unauthorized", err)
		}
	})

	t.Run("oldest pending code makes room", func(t *testing.T) {
		t.Parallel()
		svc, database := testService(t)
		userID := seedUserWithPassword(t, database, "a@example.test", "hunter2hunter2", false)
		var codes []string
		for i := 0; i <= maxPendingPairings; i++ {
			at := testNow.Add(time.Duration(i) * time.Second)
			svc.now = func() time.Time { return at }
			code, err := svc.ApprovePairing(ctx, userID, "Phone", challenge)
			if err != nil {
				t.Fatal(err)
			}
			codes = append(codes, code.Code)
		}
		if _, err := svc.RedeemPairing(ctx, codes[0], verifier); !errors.Is(err, httpx.ErrUnauthorized) {
			t.Errorf("oldest code survived the cap: %v", err)
		}
		if _, err := svc.RedeemPairing(ctx, codes[len(codes)-1], verifier); err != nil {
			t.Errorf("newest code: %v", err)
		}
	})
}
