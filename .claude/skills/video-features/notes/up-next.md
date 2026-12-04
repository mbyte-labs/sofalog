# Up Next and its card action

**The currently-watching home view ("Up Next") shipped too** — pulled forward from M2 on request,
replacing the M0 dummy (`dummy.go` is gone; `listUpNext` in `upnext/store_upnext.go` is the real query).
**Started shows only**: ≥1 episode watch and not dropped — a watchlisted-but-never-started show does
not appear, and dropped is a `NOT EXISTS` on the state row because the log alone defines the show
set. The next episode is the first non-special episode **strictly after the highest watched
position** — after S1E2 the answer is S1E3, never S1E1, and a finished show is absent rather than
wrapping around (specials neither anchor the pick nor become it). **The pick deliberately ignores
airedness**: an unaired or undated next episode is served with the additive `episode.aired` flag
false (computed server-side against the user's today in their zone, D-038 — the client never
derives it) and the card stacks an
"Airs 19.11.2026" badge — plain "Upcoming" when the episode is undated; the client formats
`air_date`, never compares it — under the marker badge. **An episode dated today is already
`aired`** (the predicate is on-or-before), so it carries its own additive flag,
`episode.airs_today`, from the same clock reading, and the card badges it "Airs today" in the same
slot; the Android card applies the same rule on the device (`EpisodeRef.airsToday`). `only_released` is where `EligibleEpisode` is spliced, and
it lands after the pick, so an unaired pick filters to nothing rather than falling back to a later
aired episode. Ordering, nulls-last and the name/id tie-break follow `listWatchlistTargets`'s
compile-time-constant pattern. A card leads to the episode details page, which is why the entry
carries a nullable **`episode.season_id`**: an episode has no id-addressed endpoint, so that page is
reached by `season_id` + `number` — the same pair `HistoryEpisode` carries, resolved by the same
scalar subquery beside the season poster's.

**The card's mark-watched action was then pulled forward too**, on request — an Up Next card that
could only take you elsewhere made the one thing the view is for a three-tap trip through another
page. It is a **chooser, not the milestone's one tap**: the whole card is a `<button>` that opens
`ChoiceDialog.svelte` with two actions — "Mark as watched", and "Episode details" carrying the
`href` (omitted when `season_id` is null, where marking still works because it needs nothing but
the episode's own id). Choosing to mark swaps the chooser for `WatchLogDialog.svelte` in its
**single** mode, so the instant and an optional rating ride one transaction exactly as the episode
page's does; the two dialogs are rendered mutually exclusively, because two mounted focus traps
fight. It addresses the episode by its **local id**, so the write never touches TMDB, and
`initialRating` is deliberately not passed — the entry's `rating` is TMDB's community score, not
this user's. **The list is refetched afterwards, never patched**: `TrackResult` states the show's
status and progress but not its next episode, so which episode a card shows — and whether the show
is listed at all — stays the server's to state. That refetch shares `load`'s `seq` guard, skips the
skeleton, and on failure keeps the list and says so, because the stale card still offers the episode
just watched and a dated watch always inserts. No one-tap undated mark remains in the SPA: the
season grid's stills are read-only badges, and its only mark action is the season-level bulk button.
