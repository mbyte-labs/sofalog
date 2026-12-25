# Per-user time zones

**Per-user time zones shipped too** — on request; they belonged to no milestone (D-038). Every
instant was already stored as RFC3339 UTC; what was added is **one zone per user that decides both
display and the server's "today"**. Five rules hold it:

- **`users.timezone`** (nullable IANA name) is set by `PUT /auth/users/{id}/timezone` — **self
  only**, like the matching consent — and NULL follows **`DEFAULT_TIMEZONE`**. The session probe's
  `User` carries `timezone` and the resolved **`effective_timezone`** (`auth.Service.present`);
  the SPA never computes the fallback.
- **`Core.ClockFor(ctx, userID)` in `common/service_zone.go` is the one definition of a user's
  day**: one clock reading, `Now` UTC RFC3339 for storage, `Today` formatted in the zone. Nothing
  in the video feature formats a `DateOnly` from a bare UTC instant any more — every former
  `s.Now().UTC().Format(time.DateOnly)` (watches, drop, show details, Up Next, upcoming, discover,
  restore) goes through it. The status sweep reads each pair's zone in `showStatusTargets`' own
  query and calls `ClockIn`; the refresh job's open-season check has no user and uses
  `DefaultLocation()`. A hand-built test `Core` (nil `DefaultZone`) reads as UTC.
- **`BulkMarkShowWatched`'s air-date modes are a SELECT + per-row insert**, not
  `air_date || 'T00:00:00Z'`: `tz.Midnight` stamps midnight in the user's zone. `now`/`fixed` keep
  the one `INSERT … SELECT`. Same `EligibleEpisode` splice, same `NOT EXISTS`.
- **`server/tz`** is the one rule for a zone name (`tz.Load` refuses `""` and `Local`, caches, and
  embeds `time/tzdata`), shared by config, auth and video.
- **SPA: `src/lib/time.js`** renders every instant in `effective_timezone` (`formatInstant`,
  `zonedFormat`), derives the day (`dayOf`, `today`), and converts the watch dialog's fields
  (`wallTimeToInstant`: a wall time a spring-forward skips lands after the jump, one a fall-back
  repeats takes its first occurrence). **Never** `toLocaleString`, `getHours`, `getDate` or
  `new Date(y, m, d, …)` on an instant — they read the device's zone. Plain `YYYY-MM-DD` dates are
  formatted anchored at UTC midnight with a UTC formatter (`formatDay`), so no zone moves them. The
  Account page's "Time zone" card saves on change like the matching switch.
- **12/24-hour clock**: `users.clock_24h` (`NOT NULL DEFAULT 1`, migration 0005), self-only
  `PUT /auth/users/{id}/clock-24h`, `clock_24h` on the session probe. `zonedFormat` adds
  `hourCycle: 'h23' | 'h12'` (from `userClock24h()`) to any options that show an hour (`hour` or
  `timeStyle`) and keys its cache on it — so a caller never sets `hour12` itself (it overrides
  `hourCycle`); only a caller that reads numbers (`zonedParts`) pins `hourCycle`. The switch sits
  in the Account page's "Time zone" card. `<input type="time">` in the watch dialog follows the
  browser's locale, not this preference. The Android app does not read it.
