---
name: android-and-sync
description: Use before changing, reviewing or planning anything in androidApp/ (Kotlin, Jetpack Compose, Room), or the server side of the linked-device protocol — API tokens, the Devices page and browser pairing, episodes.tmdb_id, the snapshot (GET /video/sync/snapshot), the command batch (POST /video/sync/commands), the configuration read (GET /video/sync/config), the token self-revoke (DELETE /api/v1/token), the backup-file importer (/video/sync/backup), and any rule mirrored between Go and Kotlin through fixtures/video-rules. Holds D-040's protocol rules and the implementation notes of both halves.
---

# Android app and the linked-device protocol — implementation notes

The product reasoning is `SPEC.md` D-040 (and D-041 for the app's IMDb scores, D-047 for its TMDB key). CLAUDE.md keeps
the handful of rules that apply everywhere; these notes are the detail.

**Read the notes for every part a change touches before editing.** A server change to a write
that the command batch replays (watches, ratings, lists, copies, drop) touches
[server-snapshot-and-batch.md](notes/server-snapshot-and-batch.md) too. When something changes,
update its notes file in the same commit — and `SPEC.md` if a rule changed.

| Part | Notes |
|---|---|
| D-040's scope and the fifteen protocol rules (push/pull, commands, instants, retries, imports, http, files) | [notes/protocol.md](notes/protocol.md) |
| The app as built: shared fixtures, foreground refresh, pull-to-refresh, Settings, IMDb (D-041), the TMDB key (D-047), Discover, person, Stats, Upcoming, Lists, on-device TMDB link and Ticket Box restore, the Trakt export restore (D-045), the backup file, the detail pages, the device half of pairing, the outbox and its push, the snapshot pull and its first-link gate, the first link's upload, the configuration applied (zone, country, OMDb offer), restores on the server while linked, the TMDB screen's server link, the Jellyfin-owned copy kind | [notes/device.md](notes/device.md) |
| Server: `episodes.tmdb_id`, API tokens, the Devices page, browser pairing, the token self-revoke | [notes/server-tokens-and-pairing.md](notes/server-tokens-and-pairing.md) |
| Server: the snapshot and the command batch (`devicesync`) | [notes/server-snapshot-and-batch.md](notes/server-snapshot-and-batch.md) |
| Server: the configuration read | [notes/server-config.md](notes/server-config.md) |
| Server: the backup-file importer (`restore`), and the web's download of the same file (D-043) | [notes/server-backup-importer.md](notes/server-backup-importer.md) |

What is and is not built on the device is also listed in `androidApp/README.md`. The web video
features the app mirrors are in the `video-features` skill.
