package auth

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"

	"mbyte.ro/sofalog/db"
	"mbyte.ro/sofalog/httpx"
)

// tokenColumns reads one api_tokens row straight from the table, for the
// assertions about what is and is not stored.
func tokenColumns(t *testing.T, database *db.DB, id int64) (hash string, lastUsed, revoked *string) {
	t.Helper()
	err := database.ReadRow(context.Background(),
		`SELECT token_hash, last_used_at, revoked_at FROM api_tokens WHERE id = ?`, id).
		Scan(&hash, &lastUsed, &revoked)
	if err != nil {
		t.Fatalf("reading token %d: %v", id, err)
	}
	return hash, lastUsed, revoked
}

func TestMintTokenStoresOnlyTheHash(t *testing.T) {
	t.Parallel()
	svc, database := testService(t)
	ctx := context.Background()
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)

	minted, err := svc.MintToken(ctx, userID, "  Pixel 9  ")
	if err != nil {
		t.Fatalf("MintToken: %v", err)
	}
	if !strings.HasPrefix(minted.Secret, tokenPrefix) || len(minted.Secret) < len(tokenPrefix)+40 {
		t.Errorf("secret %q is not a prefixed 32-byte token", minted.Secret)
	}
	if minted.Token.Name != "Pixel 9" {
		t.Errorf("name = %q, want it trimmed", minted.Token.Name)
	}
	if minted.Token.CreatedAt != testNow.Format(time.RFC3339) || minted.Token.LastUsedAt != nil {
		t.Errorf("token = %+v", minted.Token)
	}

	hash, lastUsed, revoked := tokenColumns(t, database, minted.Token.ID)
	if hash == minted.Secret || strings.Contains(hash, minted.Secret) {
		t.Error("the secret itself was stored")
	}
	if hash != hashToken(minted.Secret) || len(hash) != 64 {
		t.Errorf("stored hash %q is not the secret's SHA-256", hash)
	}
	if lastUsed != nil || revoked != nil {
		t.Errorf("fresh token has last_used_at=%v revoked_at=%v", lastUsed, revoked)
	}

	// Two tokens never share a secret.
	again, err := svc.MintToken(ctx, userID, "Pixel 9")
	if err != nil {
		t.Fatalf("second MintToken with the same name: %v", err)
	}
	if again.Secret == minted.Secret {
		t.Error("two mints returned the same secret")
	}
}

func TestMintTokenValidation(t *testing.T) {
	t.Parallel()
	svc, database := testService(t)
	ctx := context.Background()
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)

	cases := map[string]struct {
		name string
		ok   bool
	}{
		"empty":          {"", false},
		"blank":          {"   ", false},
		"too long":       {strings.Repeat("a", maxTokenNameLen+1), false},
		"at the limit":   {strings.Repeat("a", maxTokenNameLen), true},
		"limit in runes": {strings.Repeat("ă", maxTokenNameLen), true},
	}
	for label, tc := range cases {
		_, err := svc.MintToken(ctx, userID, tc.name)
		if tc.ok && err != nil {
			t.Errorf("%s: unexpected error %v", label, err)
		}
		if !tc.ok && !errors.Is(err, httpx.ErrValidation) {
			t.Errorf("%s: err = %v, want ErrValidation", label, err)
		}
	}
}

func TestMintTokenCap(t *testing.T) {
	t.Parallel()
	svc, database := testService(t)
	ctx := context.Background()
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	otherID := seedUserWithPassword(t, database, "ana@example.test", "hunter2hunter2", false)

	var first int64
	for i := 0; i < maxActiveTokens; i++ {
		minted, err := svc.MintToken(ctx, userID, fmt.Sprintf("device %d", i))
		if err != nil {
			t.Fatalf("mint %d: %v", i, err)
		}
		if i == 0 {
			first = minted.Token.ID
		}
	}
	if _, err := svc.MintToken(ctx, userID, "one too many"); !errors.Is(err, httpx.ErrValidation) {
		t.Fatalf("mint past the cap: err = %v, want ErrValidation", err)
	}
	// The cap is per account...
	if _, err := svc.MintToken(ctx, otherID, "phone"); err != nil {
		t.Errorf("another account hit this account's cap: %v", err)
	}
	// ...and counts live tokens only: revoking one frees a slot.
	if err := svc.RevokeToken(ctx, userID, first); err != nil {
		t.Fatalf("RevokeToken: %v", err)
	}
	if _, err := svc.MintToken(ctx, userID, "replacement"); err != nil {
		t.Errorf("mint after a revoke: %v", err)
	}
}

func TestListAndRevokeTokens(t *testing.T) {
	t.Parallel()
	svc, database := testService(t)
	ctx := context.Background()
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	otherID := seedUserWithPassword(t, database, "ana@example.test", "hunter2hunter2", false)

	empty, err := svc.ListTokens(ctx, userID)
	if err != nil || empty == nil || len(empty) != 0 {
		t.Fatalf("empty list = %v, %v; want a non-nil empty slice", empty, err)
	}

	phone, _ := svc.MintToken(ctx, userID, "phone")
	svc.now = func() time.Time { return testNow.Add(time.Minute) }
	tablet, _ := svc.MintToken(ctx, userID, "tablet")
	theirs, _ := svc.MintToken(ctx, otherID, "their phone")

	list, err := svc.ListTokens(ctx, userID)
	if err != nil {
		t.Fatalf("ListTokens: %v", err)
	}
	if len(list) != 2 || list[0].ID != tablet.Token.ID || list[1].ID != phone.Token.ID {
		t.Fatalf("list = %+v, want own tokens newest first", list)
	}

	// Another user's token is not revocable, and says so as "not found".
	if err := svc.RevokeToken(ctx, userID, theirs.Token.ID); !errors.Is(err, httpx.ErrNotFound) {
		t.Errorf("revoking another user's token: err = %v, want ErrNotFound", err)
	}
	if _, _, err := svc.AuthenticateToken(ctx, theirs.Secret); err != nil {
		t.Errorf("the other user's token stopped working: %v", err)
	}

	if err := svc.RevokeToken(ctx, userID, phone.Token.ID); err != nil {
		t.Fatalf("RevokeToken: %v", err)
	}
	if _, _, revoked := tokenColumns(t, database, phone.Token.ID); revoked == nil {
		t.Error("revoke did not stamp revoked_at")
	}
	if err := svc.RevokeToken(ctx, userID, phone.Token.ID); !errors.Is(err, httpx.ErrNotFound) {
		t.Errorf("second revoke: err = %v, want ErrNotFound", err)
	}
	if err := svc.RevokeToken(ctx, userID, 9999); !errors.Is(err, httpx.ErrNotFound) {
		t.Errorf("unknown id: err = %v, want ErrNotFound", err)
	}

	list, _ = svc.ListTokens(ctx, userID)
	if len(list) != 1 || list[0].ID != tablet.Token.ID {
		t.Errorf("list after revoke = %+v, want only the tablet", list)
	}
}

// A token may end itself and nothing else: the id comes from the request's own
// credential, so no other token — the same account's or another's — is in
// reach, and a session, which presents none, is refused.
func TestRevokePresentedToken(t *testing.T) {
	t.Parallel()
	svc, database := testService(t)
	ctx := context.Background()
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	otherID := seedUserWithPassword(t, database, "ana@example.test", "hunter2hunter2", false)
	phone, _ := svc.MintToken(ctx, userID, "phone")
	tablet, _ := svc.MintToken(ctx, userID, "tablet")
	theirs, _ := svc.MintToken(ctx, otherID, "their phone")

	// A session presents no token: refused, and nothing is revoked.
	if err := svc.RevokePresentedToken(ctx, userID, 0); !errors.Is(err, httpx.ErrForbidden) {
		t.Fatalf("no token presented: err = %v, want ErrForbidden", err)
	}
	if list, _ := svc.ListTokens(ctx, userID); len(list) != 2 {
		t.Fatalf("a refused call revoked something: %+v", list)
	}

	_, phoneID, err := svc.AuthenticateToken(ctx, phone.Secret)
	if err != nil {
		t.Fatalf("AuthenticateToken: %v", err)
	}
	if err := svc.RevokePresentedToken(ctx, userID, phoneID); err != nil {
		t.Fatalf("RevokePresentedToken: %v", err)
	}
	if _, _, err := svc.AuthenticateToken(ctx, phone.Secret); !errors.Is(err, httpx.ErrUnauthorized) {
		t.Errorf("the revoked token still authenticates: err = %v", err)
	}
	// The row is kept and stamped, exactly as the web's Revoke leaves it.
	if _, _, revoked := tokenColumns(t, database, phone.Token.ID); revoked == nil {
		t.Error("self-revoke did not stamp revoked_at")
	}
	// Nothing else moved: the account's other device and another account's.
	for label, secret := range map[string]string{"the same account's tablet": tablet.Secret, "another account's phone": theirs.Secret} {
		if _, _, err := svc.AuthenticateToken(ctx, secret); err != nil {
			t.Errorf("%s stopped working: %v", label, err)
		}
	}
	if list, _ := svc.ListTokens(ctx, userID); len(list) != 1 || list[0].ID != tablet.Token.ID {
		t.Errorf("list after the self-revoke = %+v, want only the tablet", list)
	}

	// Revoked from the web between the middleware's check and this call: the
	// token is gone, which is what the caller asked for.
	if err := svc.RevokePresentedToken(ctx, userID, phoneID); err != nil {
		t.Errorf("an already revoked token: err = %v, want nil", err)
	}
	// The id is scoped to its account like every token write: a stamp that
	// somehow named another account's token ends nothing.
	if err := svc.RevokePresentedToken(ctx, userID, theirs.Token.ID); err != nil {
		t.Errorf("another account's id: err = %v, want nil", err)
	}
	if _, _, err := svc.AuthenticateToken(ctx, theirs.Secret); err != nil {
		t.Errorf("another account's token was revoked: %v", err)
	}
}

func TestAuthenticateToken(t *testing.T) {
	t.Parallel()
	svc, database := testService(t)
	ctx := context.Background()
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	minted, _ := svc.MintToken(ctx, userID, "phone")

	user, tokenID, err := svc.AuthenticateToken(ctx, minted.Secret)
	if err != nil {
		t.Fatalf("AuthenticateToken: %v", err)
	}
	if user.ID != userID || user.Email != "mihai@example.test" {
		t.Errorf("user = %+v", user)
	}
	// The token's own id comes back too: the middleware stamps it on the
	// request, which is how a route tells a paired device from a browser.
	if tokenID != minted.Token.ID || tokenID == 0 {
		t.Errorf("token id = %d, want the minted token's %d", tokenID, minted.Token.ID)
	}

	for label, secret := range map[string]string{
		"empty":              "",
		"no prefix":          strings.TrimPrefix(minted.Secret, tokenPrefix),
		"unknown":            tokenPrefix + "definitely-not-a-token",
		"the hash itself":    hashToken(minted.Secret),
		"prefixed hash":      tokenPrefix + hashToken(minted.Secret),
		"trailing character": minted.Secret + "x",
	} {
		if _, _, err := svc.AuthenticateToken(ctx, secret); !errors.Is(err, httpx.ErrUnauthorized) {
			t.Errorf("%s: err = %v, want ErrUnauthorized", label, err)
		}
	}

	if err := svc.RevokeToken(ctx, userID, minted.Token.ID); err != nil {
		t.Fatalf("RevokeToken: %v", err)
	}
	if _, _, err := svc.AuthenticateToken(ctx, minted.Secret); !errors.Is(err, httpx.ErrUnauthorized) {
		t.Errorf("revoked token: err = %v, want ErrUnauthorized", err)
	}
}

func TestAuthenticateTokenStampsLastUseHourly(t *testing.T) {
	t.Parallel()
	svc, database := testService(t)
	ctx := context.Background()
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	minted, _ := svc.MintToken(ctx, userID, "phone")

	use := func(at time.Time) *string {
		t.Helper()
		svc.now = func() time.Time { return at }
		if _, _, err := svc.AuthenticateToken(ctx, minted.Secret); err != nil {
			t.Fatalf("AuthenticateToken at %s: %v", at, err)
		}
		_, lastUsed, _ := tokenColumns(t, database, minted.Token.ID)
		return lastUsed
	}

	first := testNow.Add(time.Minute)
	if got := use(first); got == nil || *got != first.Format(time.RFC3339) {
		t.Fatalf("first use: last_used_at = %v, want %s", got, first.Format(time.RFC3339))
	}
	// Inside the hour the row is left alone...
	if got := use(first.Add(tokenTouchAfter - time.Second)); *got != first.Format(time.RFC3339) {
		t.Errorf("use within the hour rewrote last_used_at to %s", *got)
	}
	// ...and once it is an hour stale it moves.
	later := first.Add(tokenTouchAfter)
	if got := use(later); *got != later.Format(time.RFC3339) {
		t.Errorf("use after the hour: last_used_at = %s, want %s", *got, later.Format(time.RFC3339))
	}

	list, _ := svc.ListTokens(ctx, userID)
	if len(list) != 1 || list[0].LastUsedAt == nil || *list[0].LastUsedAt != later.Format(time.RFC3339) {
		t.Errorf("list = %+v, want last_used_at surfaced", list)
	}
}

// Tokens are a credential of their own: a password change signs other
// sessions out and leaves them alone; deleting the account removes them.
func TestTokensSurvivePasswordChangeAndDieWithTheAccount(t *testing.T) {
	t.Parallel()
	svc, database := testService(t)
	ctx := context.Background()
	adminID := seedUserWithPassword(t, database, "admin@example.test", "hunter2hunter2", true)
	userID := seedUserWithPassword(t, database, "mihai@example.test", "hunter2hunter2", false)
	minted, _ := svc.MintToken(ctx, userID, "phone")

	if err := svc.SetPassword(ctx, userID, userID, "hunter2hunter2", "brandnewpassword", ""); err != nil {
		t.Fatalf("SetPassword: %v", err)
	}
	if err := svc.SetPassword(ctx, adminID, userID, "", "resetbyanadmin", ""); err != nil {
		t.Fatalf("admin reset: %v", err)
	}
	if _, _, err := svc.AuthenticateToken(ctx, minted.Secret); err != nil {
		t.Errorf("token died with a password change: %v", err)
	}

	if err := svc.DeleteUser(ctx, adminID, userID); err != nil {
		t.Fatalf("DeleteUser: %v", err)
	}
	if _, _, err := svc.AuthenticateToken(ctx, minted.Secret); !errors.Is(err, httpx.ErrUnauthorized) {
		t.Errorf("token of a deleted account: err = %v, want ErrUnauthorized", err)
	}
	var n int
	if err := database.ReadRow(ctx, `SELECT COUNT(*) FROM api_tokens`).Scan(&n); err != nil || n != 0 {
		t.Errorf("api_tokens rows after account delete = %d (%v), want 0", n, err)
	}
}

// A session mints the token, so the feature works on an SSO-only instance
// where no password exists (D-018).
func TestTokensWorkUnderOIDC(t *testing.T) {
	t.Parallel()
	svc, _ := oidcService(t, newFakeIDP(t), "", "")
	ctx := context.Background()
	userID := seedUserWithPassword(t, svc.db, "mihai@example.test", "", false)

	minted, err := svc.MintToken(ctx, userID, "phone")
	if err != nil {
		t.Fatalf("MintToken under OIDC: %v", err)
	}
	if _, _, err := svc.AuthenticateToken(ctx, minted.Secret); err != nil {
		t.Errorf("AuthenticateToken under OIDC: %v", err)
	}
	if err := svc.RevokeToken(ctx, userID, minted.Token.ID); err != nil {
		t.Errorf("RevokeToken under OIDC: %v", err)
	}
}
