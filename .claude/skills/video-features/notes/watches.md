# Watch marking, dated logging, bulk marks, watch deletion

**Five things were pulled forward on request.** **OIDC login**, from M5 into M1: configuring a
provider **disables local authentication entirely** (D-018); export remains M5, and API tokens moved to the Android track (D-040).
**Show tracking**, from M2 into M1.5 — because a show page whose "Mark As Watched" is permanently
disabled is a dead end. **Show watchlisting**, from M2 into M1.5 for the same reason: a
permanently disabled button is a dead end. **Removing a single watch entry**, which belonged to
no milestone at all — a history list you cannot correct makes a mis-tap permanent. And **dated
watch logging**, D-009's deferred rewatch operation, which likewise belonged to no milestone — a
watch button that goes inert after one press is the same dead end.

M1.5 shipped: the `shows` and `episodes` catalog tables, `user_show_states`, and a **NOT NULL**
`show_id` on `seasons`; `RecomputeShowStatus` beside `RecomputeMovieStatus` in `common/status.go`; episode
marking, the **"mark whole show watched"** bulk action (`POST /video/watches/bulk`), derived show
progress, the show asset tree, and the show details view's snapshot/refresh/stale-serve half. The
history feed **gained its episode arm**. Show watchlisting shipped with it: `watchlistTargets`
admits `show`, `GET /video/watchlist` lists both kinds interleaved, and `WatchlistPage.svelte`'s
"Shows only" filter and the show page's watchlist button are both live. Watch deletion shipped with
it too: `DELETE /video/watches/{id}` plus the click-to-confirm card in `HistoryTimeline.svelte`, the
timeline shared by **all four** video details pages. It has three mutually exclusive scopes —
`target_type`+`target_id`, `season_id`, `show_id` — and the last two are **scopes, not targets**: a
season and a show are never themselves watched, which is why neither is a `target_type` value.
Combining two is a 422. The show page renders the timeline **and** its derived progress line; the
old "progress, not a history list" rule there is gone.

**Dated watch logging shipped too**, which is D-009's deferred "log a rewatch" operation. It is a
**mode of `POST /video/watches`, not a route**: `watched_at` present means "this viewing happened,
then" and **always inserts** (so `created` is always true, and an already-watched target gains an
entry); absent keeps the idempotent first-mark. An optional `rating` rides in the same transaction.
Three rules hold it:

- **A future `watched_at` is a 422; there is no lower bound.** A watch legitimately predates the
  library. The service re-formats the parsed instant rather than storing the client's string, so an
  offset or `toISOString()`'s milliseconds cannot break the feed's plain string ordering.
- **Backdating moves `watched_at` and nothing else.** The state row's timestamp and
  `RecomputeShowStatus`'s `today` — D-012's aired predicate — keep taking the real clock. Feeding
  either the backdate would decide what had aired *then*.
- **The movie, episode, show and season pages ask.** `WatchLogDialog.svelte` (the app's only form
  modal; its overlay mechanics are the `MediaGallery.svelte` lightbox's) is wired to those four
  buttons, which stay enabled when watched and read "Log another watch". The season grid has **no
  per-episode mark** any more: its stills only display watched state (the history card's ✓ / user
  rating / ♥ badges), so every mark the SPA writes goes through the dialog. The undated idempotent
  mode of `POST /video/watches` stays an API mode with no SPA caller.

**The bulk marks gained the dialog too**, in a bulk shape (`bulk` prop; the rating bar hides — the
show page has its own). It asks two independent axes, which is why `BulkWatchRequest` grew two
fields rather than one enum: `rewatch` (default false keeps the insert's `NOT EXISTS`; true drops it
— every aired episode gets a NEW row, the one non-idempotent bulk path, guarded by the dialog's
awaited state) and `watched_at_mode` (`now` | `fixed` | `episode_air` | `season_air`; the air-date
modes derive per-row instants server-side as **midnight in the user's zone** stored as its UTC
instant, computed in Go per row since no portable SQL knows a date's DST offset — D-038).
`watched_at` is required with `fixed`, is the fallback for `season_air` episodes whose season has no
usable premiere (missing, or itself unaired — required exactly when such seasons exist, pre-checked
in the same tx so nothing half-lands), and is refused with the other two modes. Eligibility already
guarantees every markable EPISODE an air date, so `episode_air` never needs a fallback. Backdating
still moves `watched_at` and nothing else — the recompute's `today`/`now` keep the real clock.

**"Mark whole season watched" shipped as the same endpoint's `scope: season`** — pulled forward
from M2 on request, exactly the additive widening the `scope` field was designed for. The scope
names the target's type (scope `show` takes a show target, scope `season` a season one; a mismatch
is a 422), so `season` became an addressable target type in `ResolveTrackedTarget`. Its
`target_id` path never calls TMDB — a season row implies a tracked show, so `show_id` resolves
locally — while the `tmdb_id` + `season` form is what the season page uses before the show is
tracked, materialising the show, its seasons and its episodes on the way through. Specials are refused with a 422 (season 0 never
gates completion, and eligibleEpisode would honestly mark nothing). The `season_air` premiere
fallback check narrows to that one season, and the response's status/progress stay the OWNING
SHOW's — a season has no status of its own (D-010). The season page refetches its details after
the mark rather than flipping ticks client-side: the flags are the server's to state.
