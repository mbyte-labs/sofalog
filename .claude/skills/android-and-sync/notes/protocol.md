# The linked protocol: D-040 scope and its fifteen rules

**`androidApp/` is the Android app** — its own Gradle project (Kotlin + Jetpack Compose, module
`app`); nothing under `server/` or `frontend/` depends on it and `/verify` does not build it. Its
scope is **D-040**: video only, **local-first** — the device's own database is the only thing the
UI reads, and the device calls TMDB itself with a key built into the app, or the user's
own (D-047; **the server never hands its TMDB key to a client**). It runs **standalone** (no server;
a backup file is the safety net) or **linked**, where the server is the source of truth: writes go
to the local database plus an **outbox of commands** (client-generated id, TMDB-addressed targets),
and each time it comes on screen the app **pushes the outbox, then replaces its user state with
the server's full snapshot** — it never merges, and nothing on the wire is a local id. Pairing is
an API token the app gets **through the browser**: it opens the server's approval page, the
signed-in user taps Allow, and a one-time code comes back through `sofalog://pair` that only the
app's own PKCE verifier can redeem. **The plain APK ships without Google services** (the `foss` flavor, for phones without them and for
F-Droid) — never add a dependency that needs them. The one exception is the Play Billing Library, as
`playImplementation`, for the Google Play build's donation; no other Google service goes into
either flavor (D-049). **The linked protocol is settled
in D-040; its server half is built (phase 2, below) and of the app's half pairing and the outbox
with its push, the snapshot pull, the first link's upload or discard, and the configuration
applied (the zone and OMDb questions, the server's country), are**;
fifteen rules hold it:

- **Push on every foreground and shortly after each write while on screen; pull on foreground
  only.** Still no background work. **Push and pull never overlap**, and a command acknowledged
  after the snapshot in hand was fetched is kept until that apply has written its title, then
  re-applied on top like a queued one — or a stale snapshot would erase a mark just made.
- **A bulk mark is not a command.** The app sends one `watch` per episode it marked, each with
  that episode's own instant. A rule-shaped command ("every aired episode") would be judged by
  the server's catalog and the server's today, not the phone's, and the snapshot would then
  rewrite the phone to match; do not add a `watchBulk` type. **A show-wide copy is the same
  rule**: one `copyAdd` / `copyRemove` per season the app wrote — `show` is not a target of
  those two types, because the web's show scope fans out over the seasons the *server* holds.
- **Every command that writes a dated row carries an instant, never "now"**: marks, and also ratings, watchlist / favorite adds, copies and drops, through an
  **optional instant on the service functions that only the batch passes**. It moves the row's
  own timestamp and nothing else, and is a label, never a comparison — arrival order decides.
- **On the batch path an instant up to ten minutes ahead of the server's clock is accepted as
  sent** — never clamped. Every other route keeps the 422 on a future `watched_at`. **Further
  ahead, up to two days, the command is a retry (`clock_ahead`), never a refusal**: a phone's
  fast clock must not cost a write, so it waits in the outbox and applies as sent once the
  server's clock passes its instant (`commandClockAheadLimit`). Only past two days — a wrong
  date — is it refused.
- **A watch is deleted by title + `watched_at`**: one matching row goes, none is "already
  applied".
- **Each command answers applied / already applied / refused / retry / unsupported.** A retry
  (TMDB down while materialising) holds back later commands **on the same title**, not the
  batch. **Unsupported** is an unknown command type: it stays queued and the app says the server
  needs updating — never refused, which would drop the write. A TMDB 404 is refused, not a retry.
  **A failure nobody planned for is a retry too (`internal`), never a 500 for the batch**: the
  app sends oldest first, so a 500 would be sent again unchanged and block everything behind it.
- **No command applies while a file import runs for that user** — a Ticket Box restore, a Trakt
  restore or a backup upload. Every command not already settled is a retry (`import_running`): the import
  makes a title's state the file's when it reaches that title, and the file predates the
  command, so applied to a title the job has not reached the write would be erased — and,
  acknowledged, would then leave the phone at the next snapshot.
- **An episode the server does not hold makes it refresh that one season once** and resolve
  again, on the batch path (applied / retry on an outage / still unknown: retry
  `not_listed_yet` while the command's instant is under a day old, refused after — TMDB does not
  hand every caller the same copy at the same moment, and a refusal drops the write) and in the
  backup-file importer (skipped and reported if still unknown; a file has no retry). Every other
  caller's 404 for an unknown episode number stands. **"Does not hold" includes a position the server lists under a
  different TMDB id** than the one named: the position fallback is strict until that season is
  current in the request (refreshed, or the show just materialised) and lenient after — the
  snapshot names an episode by the row's id, so a stale one would move the watch on the phone.
- **The batch is bounded**: the app sends at most 100 commands per request; the server starts no
  new TMDB fetch after 20 seconds of a request and answers such commands retry. **A fetch already
  started outlives its request** (two-minute cap): a show is written in one transaction after its
  last season, so one cancelled with a caller that gave up would keep nothing and be started over
  at every sync, blocking the queue behind it.
- **Settled command ids live in a per-user table** (`user_sync_commands`, migration `0004`),
  written **in the same transaction as the command's effect**, pruned after 90 days by the
  hourly tick. **A refused command and one that changed nothing are recorded too**: judged again
  on a replayed batch, either could come out differently once a later command of that batch had
  run. Retry and unsupported are never recorded.
- **The snapshot is user state only, in the backup file's shape** — no settings, no catalog,
  nothing derived. **Its revision is a hash of the snapshot**, opaque to the app; an unchanged
  one answers with no body. Never a counter every writer must bump.
- **The app applies a snapshot per title, visibly** (the backup restore's run), drops the user
  state of any title the snapshot does not name, and records the revision only once the whole
  snapshot is applied exactly — forgetting it after a refusal, an inexact apply or a local wipe,
  since a refused write leaves the server's hash unchanged. A title that already matches costs no transaction and no call. Applying
  never fills an outbox and never mirrors to TMDB.
- **The web app's "Delete data" (D-044) is not a protocol event.** It empties the user's state on
  the server; the snapshot's hash changes with it and the app applies the empty snapshot like any
  other. Commands still in the app's queue are pushed and applied afterwards.
- **A configuration read** returns the server's TMDB link for the user (state, username, setup
  done, the three sync switches — `GET /video/tmdb/link`'s fields), **whether the server has
  an OMDb key** (`omdbAvailable` — never the key), the user's effective time zone on the server,
  the watch region, whether the Jellyfin scan owns the `jellyfin` copy kind, the **protocol version**, and the **server's own clock** (`serverTime`, UTC) — the app compares it with the phone's and warns on a difference of more than a few minutes. **It answers a device token only**, never a session. The region
  is read-only on a linked device. **The zone is the device's choice**, asked at the first link
  and changeable under Settings → Account: follow the server's (shown, read-only, set on the
  web) or keep the device's own (edited on the device, never sent). Only the device's
  day-measured views follow it; the log is UTC on both sides.
- **The server's OMDb key is offered, never imposed.** A linked app with no OMDb key of its own
  offers the server's (at the first link and on Settings → External services → IMDb ratings) when `omdbAvailable`;
  only on a yes does it read `GET /video/sync/omdb-key` (token only, 404 with no key,
  `no-store`) and save the answer as the device's own key in `SecretKeyStore.omdb`. A device that has
  a key is not offered it; unlinking leaves it in place.
- **A server on plain `http://` is accepted, with a one-time confirm at pairing** that names the
  risk (the never-expiring token crosses the network unencrypted). Cleartext is permitted
  app-wide (`usesCleartextTraffic`) because Android cannot scope it to a host unknown at build
  time, so the TMDB, OMDb and image hosts stay `https` constants. The paired address is the one
  the user typed — never the redemption's `base_url` — and nothing rewrites it either way.
- **The device's TMDB link is inert for as long as the app is linked**, whether or not the
  server has a TMDB link: no outbox rows, no setup, a read-only screen; linking empties the
  device's TMDB outbox and unlinking resumes mirroring with no backfill. The server mirrors, or
  nobody does. **That screen shows the server's link and its three switches, and the switches
  are editable**: a tap is a direct call to the web's `PUT /video/tmdb/link/sync` — never a
  queued command; unreachable means the switch goes back. Linking, unlinking and the setup stay
  on the web. The device's own switches return on unlinking.
- **Files go to the server while linked.** A Ticket Box file is uploaded to the existing restore
  route, and a Trakt export archive to its own (`POST /video/restore/trakt`, D-045) with the mode
  the user picked — `overwrite` has the server delete the library before it imports, which a
  token may ask for there and nowhere else. The app's own backup file is uploaded to a **server-side importer** — a job in the
  Ticket Box restore's shape, file-wins-per-title, never queueing a TMDB removal — which is also
  what linking's **"upload"** uses: never a run of commands, which would double every watch both
  sides hold. **A job that ends `done` is not a complete upload**: with any
  `movie_unavailable`, `show_unavailable`, `provider_unavailable` or `not_listed_yet` skip in
  its report the app uploads again later instead of pulling, or the snapshot drops what the
  server never received. **The file supersedes the commands it covers**: every command queued on
  a title the file names is held back from the push while the POST is in flight and dropped once
  the server takes the file — the import answers commands `import_running` until it ends, and a
  `watch` applied after it would be a second row. A command on a title the file does not name
  stays queued. **That is the first link's upload only.** A file *restored* while linked (a
  Ticket Box export, or an older backup) is not the phone's library and carries none of the
  queued writes, so **the push goes first** and the file is posted only once it was answered:
  everything written before the restore reaches the server before it, as on the phone a restore
  applies on top. No snapshot is pulled while that job runs, and its end is followed by a pull
  whatever its report says — the phone holds nothing the server did not.
  **The app does not start an upload while its clock and `serverTime` differ by more than the
  ten-minute tolerance**: a file entry stamped ahead of the server is skipped
  (`future_timestamp`) and, the file winning per title, reads as absent. Restoring a backup on the device is
  disabled while linked. **Unlinking revokes the
  app's own token** through a route outside `/auth` that deletes the presenting token only
  (`DELETE /api/v1/token`).
