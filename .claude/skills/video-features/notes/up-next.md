# Up Next and its read-only cards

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

**The SPA's Up Next page is read-only.** The SPA is desktop-first, so **the poster and caption
are one real link** (`use:route`) to the episode details page, and that page is where an episode is
marked; with `season_id` null the card renders unlinked. A mark-watched action was pulled forward
onto the card once (first behind a `ChoiceDialog` chooser on the whole card, then as a ✓ button
over the poster) and **removed on request** — do not re-add a mark control, a watch dialog or an
in-place refetch to this page. **This is the SPA only**: the Android app's Up Next card keeps
its long press to mark the episode watched, which is a requirement there (see the
`android-and-sync` skill's `device.md`). Coming back from the episode page remounts it, so the list is read
fresh and still never patched. No one-tap undated mark remains in the SPA: the season grid's stills
are read-only badges, and its only mark action is the season-level bulk button.

**An empty Up Next in the SPA is a page of ways on, not a line of text** (`UpNextEmpty.svelte`,
the Android `UpNextEmpty` in the SPA's own cards): the mark over a breathing glow, a heading, and
three route links — Search, Discover, Settings. **One text, the same words in both apps**, written
to fit a never-used library and a caught-up one alike ("Your sofa is ready" / "Nothing up next
right now. …") — two wordings chosen by whether the log held a watch were built and replaced on
request, so no history read backs this page; change the text in both apps together. **A
list emptied by a filter** (`only_released` / `only_with_release_date`) keeps a plain line
instead — those shows exist, so the onboarding page would be wrong. The cards are links only:
Up Next stays a pure local page, with no provider rail and no provider credit.
