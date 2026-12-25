# Phase 2 server: episodes.tmdb_id, API tokens, Devices page, browser pairing, self-revoke

Delivery is three
phases — standalone app, then the server side (tokens, `episodes.tmdb_id`, snapshot, command
batch, backup-file importer, token self-revoke), then linking. **Phase 2's first piece is built: `episodes.tmdb_id`** (migration `0003`),
nullable and deliberately **not unique** — a second UNIQUE would fail the refresh upsert on a TMDB
renumber, so `upsertEpisodes` releases an id from its old position instead, and every reader
scopes by `show_id` (`GetEpisodeByShowTMDBID`). **There is no backfill**: `upsertEpisodes` writes
the id with every season it stores, and a row written before the column existed holds NULL until
its season is next refreshed (the startup pass that filled such rows was removed — nothing was
released without the column; `0003`'s own comment still names it, because an applied migration
is never edited). The snapshot emits it and the command batch
resolves by it; the file imports still resolve through the stored season documents
(`episodeResolver`). **Phase 2's second
piece is built too: API tokens** (`server/auth/*_tokens.go`, the baseline's `api_tokens` table —
no migration). `POST` / `GET /auth/tokens` and `DELETE /auth/tokens/{id}` mint, list and revoke
the signed-in user's own; the secret (`sfl_` + 32 random bytes) is returned once and only its
SHA-256 is stored. `auth.Sessions` resolves `Authorization: Bearer sfl_…` before the cookie and
**never falls back to it** — while a bearer credential WITHOUT the `sfl_` prefix is not a token
request at all (`bearerToken`): a reverse proxy may forward its own, so it is ignored as if the
header were absent, never answered 401 — and **a token-authenticated request is a 403 on every
`/api/v1/auth/` path** — one prefix, no exceptions, so a token cannot mint, list or revoke tokens
or touch the account. **Beyond that a token reaches the video API only**: `tokenMayReach` in
`auth/middleware.go` is an allow-list — `/api/v1/video/`, `/api/v1/health`, `/api/v1/token` —
and every other `/api/` path is a 403, so a route added outside video (the games component) is
closed to tokens until it is put on the list. Tokens never expire, survive a password change, and die with the account
(cascade). **The Devices page is built too** (`features/auth/DevicesPage.svelte`, route
`settings/devices`, a section on `SettingsPage.svelte`): the user's devices with their last use, a
two-step Revoke, and a mint **by hand** whose answer — the address and the secret — is shown
**once** as text; the `url` is the mint's additive **`base_url`**, which the handler takes from
`BASE_URL`, never from the request or `document.baseURI`. The secret lives only in that
component's state. (A QR code was built there first and removed: the app scans nothing.)
**Browser pairing is built too** (`auth/service_pairing.go`): the SPA's approval page
`DevicePairPage.svelte` (route `settings/devices/pair?name=&challenge=&state=`) calls
`POST /auth/device-pairings` (session only) for a one-time code bound to the app's S256
challenge, and shows an "Open sofalog" anchor to `sofalog://pair?code=&state=` built by
`appPairingLink` from fixed parts (Cancel sends `error=denied`). The app redeems at
**`POST /api/v1/token`** — in `publicAPI`, outside `/api/v1/auth/` beside the self-revoke — with
the code and its verifier, and gets the mint's answer. Codes are in memory on the auth
`Service` (`pairings`), single-use (the first attempt spends one, right or wrong), five minutes,
at most five per account, dropped when the account is deleted; every refusal is the same 401. **`ApprovePairing` asks the token cap
too** (`errTokenCap`, the mint's own refusal, under the envelope code `token_cap` through
`httpx.WithCode` — the mint keeps `validation`), so a full account hears of it on the page and not
in the app after the code is spent; the mint still decides. The token never travels in a link. The
SSO login passes `pathname + search` (minus `sso_error`) as `next`, so the approval page survives a sign-in.

**Phase 2's sixth piece is built too: the token's self-revoke** — `DELETE /api/v1/token`,
registered by `auth` as **one of its two routes outside `/api/v1/auth/`** (the other is the public
`POST /api/v1/token` redemption; the prefix still answers a
token 403 without exception; `accountAPIPrefix` has no carve-out and must not gain one). Three
things hold it:

- **It takes no id.** `Service.RevokePresentedToken` ends the token whose id the middleware
  stamped (`httpx.TokenIDFrom`), so no other token — the same account's or another's — is in
  reach. Zero means a session, which presents none: `ErrForbidden`, a 403.
- **It revokes as the web's Revoke does** — it calls `RevokeToken`, so `revoked_at` is stamped
  and the row kept. Never a second revoke rule, never a hard delete.
- **It never answers 404.** A token revoked from the web between the middleware's check and the
  handler is still a 204; a plain repeat is the middleware's 401.

**Limits and edges of the three pieces above:**

- **Tokens**: the mint takes a device name; the list answers **live** tokens only
  (`revoked_at IS NULL`). Self only — no user id in the path, no admin bypass — and **at most 20
  live tokens per account** (`maxActiveTokens`). An unknown or revoked `sfl_` token is a **401
  even beside a valid session cookie**. The table has no expiry column; `last_used_at` is
  rewritten **at most once an hour** (`tokenTouchAfter`) and is what the Devices page shows to
  spot a stale device. The middleware stamps the presenting token's id beside the user's
  (`httpx.TokenIDFrom`); a cookie request carries none.
- **Pairing codes** (`pairingTTL` five minutes, `maxPendingPairings` five): in memory, so a
  restart forgets them. The mint by hand on the Devices page is the fallback when the browser
  hand-off cannot reach the app.
- **`episodes.tmdb_id`**: `upsertEpisodes` is its one writer; a body naming no id **keeps the id
  the row has**. A phantom episode TMDB no longer lists stays NULL; position is the fallback for
  it and for a row not yet refreshed.
