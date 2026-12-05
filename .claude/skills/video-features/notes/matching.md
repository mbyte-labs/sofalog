# Matching watchlists

**Matching watchlists shipped too** — pulled forward on request; they belonged to no milestone and
are the one opt-in carve-out from "no sharing" (D-028). `users.match_watchlist` (`NOT NULL DEFAULT
0`) is the consent flag: written by `PUT /auth/users/{id}/match-watchlist` in **auth**, **self
only** — no admin bypass, unlike display-name and email, because consent is not given on someone's
behalf — and carried on the session probe's `User` as `match_watchlist`. The video feature only
**reads** the column. `GET /video/watchlist` takes a **repeated** `match_user` (never comma-joined,
at most 10) and returns the **intersection**: `listWatchlistTargets` appends the compile-time
`matchOne` EXISTS fragment once per id with one bound arg — the `oneType` idiom repeated, not a
spliced `IN` — and that fragment joins `users` on `match_watchlist = 1`, so the privacy rule holds
in SQL even if the service check were removed. The service still 422s a self, duplicate, unknown or
non-sharing id, so a user who opted out after being picked surfaces as an error the SPA acts on
(drop the id, re-read the peers), never as a silently empty list. Entries stay the **caller's**:
their `added_at`, `user_rating`, `watched`; the DTO is unchanged. `GET /video/watchlist/match-users`
lists the OTHER opted-in accounts as `MatchUser{id, label}` — the label is `matchLabel`'s D-019
fallback (display name, else the email's local part) applied in the store so **no email leaves the
server**; the admin user list stays admin-only. SPA: `AccountPage.svelte`'s "Matching watchlist"
switch (saves on change, unbound checkbox, session refresh), `WatchlistPage.svelte`'s picker inside
the filters panel with a count badge on the collapsed toggle and a "Nothing you and Bob both have"
empty state.
