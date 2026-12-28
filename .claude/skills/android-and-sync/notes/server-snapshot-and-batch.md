# Phase 2 server: the snapshot and the command batch

**Phase 2's third piece is built too:
the snapshot** — `GET /video/sync/snapshot` in `features/video/devicesync` (not `sync`, which
would shadow the stdlib; the linked protocol's routes share the `/video/sync/` prefix). It
answers `{revision, movies, shows}`: the two lists are the backup file's title groups
(`common/backup.go`, **camelCase** like the file and unlike the rest of `/api/v1`; inside a
title absent means not there, never null or `[]`), read in **one read transaction**
(`db.ReadTx`) and folded by the pure `foldSnapshot`, the Kotlin `buildBackup`'s twin — change
one, change the other and `fixtures/video-rules/backup-document.json`. The revision is a
SHA-256 of the two lists as served, so nothing has to bump it and undoing a write returns to
the earlier value; the app sends it back as **`?revision=` and a match is a 204** with no body
(any other value, malformed included, is answered in full — never a 422). It carries no status
but the drop, no season rating, no `show` / `episode` copy, nothing whose target is gone, and
**no `jellyfin` copy while the scan owns that kind** (D-033). A pure local read: never a
provider call, never a 503; it answers a session as well as a token. **Phase 2's fourth piece
is built too: the command batch** — `POST /video/sync/commands`, also in `devicesync`, the
fifteen rules above made code. Seven things hold it:

- **A command is replayed through the web's own write function**, never a copy of its rules:
  `MarkWatched`, `DropShow` / `UndropShow`, `Rate` / `RatingRemove`,
  `WatchlistAdd` / `Remove`, `FavoriteAdd` / `Remove`, `CopyAdd` / `Remove`, plus
  `watches.DeleteWatchAt` (delete one watch by target + instant — the batch's only caller, no
  route). **Not `BulkMarkWatched`**, which takes no options: a bulk mark arrives as per-episode
  `watch` commands. devicesync may not import those packages (D-037), so `devicesync/service.go` declares
  four small interfaces over `common` types (`WatchWriter`, `RatingWriter`, `ListWriter`,
  `CopyWriter`) and **`video.go` hands the four feature services in**. The request and result
  structs both sides name (`WatchParams`, `RateParams`, `CopyParams`, and their results) live
  in `common/service_writes.go` — the bulk mark's sit there with them — and each owning package
  keeps an alias.
- **Every one of those writes takes `opts ...common.WriteOption`**, empty for every caller but
  the batch: `WriteAt` (the device's instant, on the row's own timestamp and nothing else — the
  recompute and the TMDB outbox row keep the real clock), `WriteFutureTolerance` (ten minutes,
  stored as sent), `WriteInTx` (a hook run as the FIRST statement of the write's own
  transaction — where the command id is recorded) and `WriteDeferAssets` (the write skips its
  `SyncTargetAssets`; the batch reconciles each title it tracked something on **once**, when the
  request ends — `syncTouched` — because a bulk mark is a command per episode of one show). A new
  write a command replays must call `o.Begin(ctx, tx)` first in its transaction, or its id is
  recorded apart from its effect, and must guard its asset sync with `o.DeferAssets`.
- **The batch resolves TMDB ids to local ids itself, then calls the writer by `target_id`**, so
  the writer never fetches and every TMDB decision is in `devicesync/service_commands.go`:
  `ResolveRestoreMovie` / `materialiseShow` with one `ProviderBreaker` per request, the
  20-second budget (`mayFetch`), a 404 refused, an outage a retry, and one `RefreshSeason` per
  (show, season) per request for an episode **or a season** the server does not hold — a season
  TMDB answers 404 for counts as asked. A season or an episode still unknown after that is a
  retry (`not_listed_yet`) while the command's `at` is within `common.NotListedGrace` (a day),
  refused after. `findPart`'s `strict` is the stale-position rule above;
  `locateLocal` never passes it. **Those three fetches run under `fetchContext`** — the
  request's values without its cancellation, capped by `commandFetchTimeout` — so a caller that
  stops waiting still leaves the title in the catalog; every local read and the write itself
  stay on the request's own context. **A show the server does not hold is fetched whole BEFORE
  it is written** (`Core.FetchWholeShow`, then `WriteFetchedShow` — `MaterialiseShow`'s two
  halves, split for this one caller): a command about a season or an episode TMDB does not list,
  past its grace, is refused with nothing written, because a refused command must not leave a
  title nothing references. `FetchedShow.ListsSeason` / `ListsEpisode` are "what `findPart` would
  resolve once written"; a command still within its grace keeps its show, so the retry costs one
  season — which is the one case left open: refused only after waiting out its grace, it leaves
  that show unreferenced. The unwritten fetch is kept for the request (`batchRun.unwritten`).
  **The movie's lookup runs on the request's context and returns any error but "not here"**:
  `ResolveRestoreMovie` repeats it on the detached one, where a request already gone would go on
  to fetch, past the budget check. A type
  that only removes (`commandKinds`' `adds` false) never calls TMDB: what the server does not
  hold has nothing to remove and is answered already applied — except `drop`, refused.
- **The check order is the protocol**: a settled id is answered from its record; then nothing
  new applies while an import runs for the user (`ImportGate` — `restore.Service`, handed in by
  `video.go` like the writers; asked per command, and the retry holds its title like any other);
  then a held title waits; then an unknown type is `unsupported`. Only then is anything validated — and
  **all of it before the target is located**: `checkPayload` refuses a `rate`'s rating and a
  `copyAdd`'s kind by the writers' own rules (`common.AssertRatingInRange`,
  `Core.AssertAllowedCopyKind`), because locating an untracked title fetches it and writes its
  catalog rows, and a command refused only by the writer would leave a title nothing references.
- **An error no rule names is that command's `retry` (`internal`)**, logged with its cause in
  `ApplyCommands`, never recorded, its title held back; the rest of the batch applies. Only a
  cancelled request is returned as an error.
- **Commands are decoded one by one and leniently** (`[]json.RawMessage`), so a newer app's
  extra field never fails the batch; the request as a whole is refused (422) only for more than
  100 commands, a command with no usable `id` or no `type` (answered unsupported it would stay
  queued for good), or an `id` used twice. **The envelope is lenient too**: the handler takes the
  body raw and decodes it without `httpx.DecodeJSON`'s unknown-field rule, or one field a newer
  app added beside `commands` would be a 400 at every push. **A command that cannot be read (a
  field of the wrong JSON type) keeps the fields that did decode**, so it still names its title:
  it waits behind a held title, and holds its own back when it is answered unsupported. **A
  target that cannot be read counts as both the movie and the show of that `tmdbId`**
  (`Command.titles`, the hold's key; `title` is for a validated command only).
- **The wire is camelCase like the snapshot's** — `id`, `type`, `target` (movie | show | season
  | episode), `tmdbId` (the movie's, else the SHOW's), `season`, `episode`, `episodeTmdbId`,
  `at`, and the type's own `rating` / `kind`. A `watch` carries no rating: the app queues a
  `rate` beside it. The answer is `{results:[{id, status, reason?, message?}]}`, always a 200 for a
  well-formed batch. `fixtures/video-rules/sync-commands.json` holds one command of every type;
  the Kotlin outbox runs it too (`SyncCommandsTest`, which builds each valid case through
  `SyncCommands`).
- **It answers a session as well as a token**, like the snapshot, and is never a 503.

**Wire values and edges not spelled out above:**

- **The snapshot has no `format` / `schemaVersion` / `exportedAt` envelope** — it is not a file,
  and an export instant would change the revision on every call. `movies` and `shows` are always
  present. `title` travels (for the device's skip report), so a TMDB retitle moves the revision
  once and costs one pull that applies nothing. The revision rides in the 200's body — not
  `ETag` / `If-None-Match`, which a reverse proxy may weaken or strip.
- **The batch's body is `{"commands":[…]}`**, one result per command in the order sent. The
  twelve `type`s: `watch`, `watchDelete`, `rate`, `unrate`, `watchlistAdd`, `watchlistRemove`,
  `favoriteAdd`, `favoriteRemove`, `copyAdd`, `copyRemove`, `drop`, `undrop`. `status`:
  `applied` | `alreadyApplied` | `refused` | `retry` | `unsupported`. `reason` on a refusal:
  `validation` | `not_found` | `conflict`; on a retry: `provider_unavailable` | `time_budget` |
  `held_back` | `clock_ahead` | `not_listed_yet` | `import_running` | `internal`.
- **A `copyAdd` / `copyRemove` whose target is `show` is refused** (the app sends one per
  season). After the 20-second budget a command that needs no fetch is still applied; one that
  needs one is `time_budget` and holds its title.
- **The per-request season refresh is skipped when that very command materialised the show
  whole.**
- **`user_sync_commands` is keyed `(user_id, command_id)`** — an id is the client's own, unique
  per user only. A replayed id is answered from its record: `alreadyApplied`, or `refused` with
  the first refusal's reason and message. **The same batch arriving twice at once is settled by
  that key**: the second writer's transaction finds the id taken, rolls back, and answers
  `alreadyApplied`.
- **An instant becomes** the rating's `updated_at`, the listing's or the copy's added date, the
  drop's instant; the recompute's `today` and `now` keep the real clock. A `clock_ahead` command
  is never recorded and, like any retry, holds back later commands on its title.

## Custom lists on the wire (D-048)

A custom list is addressed by **`id`: a string of 1 to 64 characters the creating side made up**
(a UUID in practice; the server makes one for a list created on the web, stored as
`user_video_lists.uid`). Never the local row id.

**The document** (the snapshot, and the backup file from `schemaVersion` 2):

- top level, `lists`: `[{id, name, description?, orderBy, order, createdAt}]`, ordered by
  `createdAt` then `id`. `orderBy` is `title | rating | added | custom`, `order` is `asc | desc`;
  `description` is absent when empty. The snapshot always names `lists` and its revision hashes
  it with the two title lists; the backup file names it always from version 2, and a reader takes
  a version 1 file (no `lists` anywhere) as having none. An empty list travels: it is a row here
  with no title naming it.
- in a movie or a show group, `lists`: `[{id, addedAt, position}]`, ordered by `id`, absent when
  the title is on none. A title whose only state is a custom list still appears. `position` is
  the item's place in a `custom` order and is carried whatever the list's order is.

**The order of a list's items** is the same rule on both sides: `title` by case-folded title;
`rating` by the user's own rating of the title with unrated titles last **in both directions**,
ties by title ascending; `added` by `addedAt`; `custom` by `position`, ties by `addedAt`. `order`
reverses the key, never the "unrated last".

**Positions.** A new item gets the highest position on its list plus one (1 on an empty list);
the device computes that from its own rows and sends it as `listAdd`'s `position`, which the
server stores as sent (two items may tie; `addedAt` breaks it). A reorder names items in their new
order: the named ones get 1..n, and **every item of the list it does not name gets `n + its old
position`**, so the unnamed keep their relative order after the named and both sides compute the
same numbers without knowing each other's rows.

**Six command types** (the batch knows eighteen), all carrying `listId`:

| type | other fields | notes |
|---|---|---|
| `listCreate` | `name`, `description?`, `orderBy`, `order`, `at` | no target. An id that exists is already applied. `at` is the list's `createdAt`. |
| `listUpdate` | `name`, `description?`, `orderBy`, `order` | no target; states all four (an absent description clears it). An unknown list is refused (`not_found`). |
| `listDelete` | — | no target. Takes the list's items with it. An unknown list is already applied. |
| `listAdd` | `target` (movie \| show), `tmdbId`, `at`, `position?` | a tracking action. An unknown list is refused **before** the title is located. |
| `listRemove` | `target`, `tmdbId` | an unknown list or title is already applied. |
| `listReorder` | `items: [{target, tmdbId}]` | no target of its own. Items the server does not hold, or that are not on the list, are passed over. An unknown list is refused. |

A name is 1 to 100 characters after trimming, a description at most 1000. **A retry or an
unsupported answer holds back later commands on the same list** as it does on the same title: the
hold's key is the title, the list, or both for `listAdd` / `listRemove`.

On the server: `ListWriter` gained `CustomListCreate / Update / Delete / Add / Remove / Reorder`
(`lists/service_custom.go`), the batch resolves `listId` to the local id itself
(`common.GetCustomListByUID`), and `ProtocolVersion` is 2.
