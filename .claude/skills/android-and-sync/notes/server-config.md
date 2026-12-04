# Phase 2 server: the configuration read

**Phase 2's fifth piece is built too: the configuration read** — `GET /video/sync/config`, also
in `devicesync`. It answers
`{protocolVersion, timezone, serverTime, watchRegion, omdbApiKey, jellyfinSynced, tmdbLink}`,
camelCase, every field always present and null where there is none (settings, not log — the
backup file's "absent means not there" does not apply here). Six things hold it:

- **A session is a 403, refused before anything is read.** `auth.Sessions` stamps the presenting
  token's id on the request (`httpx.WithTokenID`, bearer branch only), the handler passes
  `httpx.TokenIDFrom(ctx) != 0` and `Service.Config` returns `ErrForbidden` without it. It is
  the one route that answers a token **only** — the mirror image of a token on `/api/v1/auth/`.
- **The link has one reading, in `common`.** `Core.TMDBLinkState` (`common/store_tmdb_sync.go`)
  is what this route **and** `tmdbaccount`'s `TMDBLinkStatus` project, so the two cannot describe
  a link differently; `TMDBSyncKinds` lives in `common` with an alias in `tmdbaccount`. Its query
  **never selects `tmdb_session_id`**. A field added to one projection belongs in the reading.
- **`timezone` is `ClockFor(...).Zone`** — the zone the server measures that user's day in
  (D-038), not a second computation of the fallback. **`serverTime` is that same reading's
  `Now`**, so a test's fixed clock is what the fixture holds.
- **`provider.OMDb.APIKey()` has this route as its only caller.** Never log it, never put it in
  an error or any other response; the answer is sent `Cache-Control: no-store`.
- **`jellyfinSynced` is `Core.JellyfinSynced()`** (D-033): while true the snapshot carries no
  `jellyfin` copy and a `copyAdd` / `copyRemove` of that kind is refused, so the app shows the
  kind as not the user's to set.
- **`ProtocolVersion` (1) is raised when a command type or a snapshot field is added.** The app
  reads the configuration on every foreground sync, not once at pairing.

`fixtures/video-rules/sync-config.json` holds the served document for each link state
(`config_fixtures_test.go`; Kotlin: `ServerLinkTest` over `parseServerConfig`). Tests that only read a link
seed it with `videotest.SeedTMDBLink`.
