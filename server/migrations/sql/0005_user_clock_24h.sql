-- Whether this user reads times of day on a 24-hour clock ("21:05") or a
-- 12-hour one ("9:05 PM"). A display preference only: every instant stays
-- stored in UTC, and the zone it is shown in is users.timezone (D-038).
-- Default on, so every existing account keeps the 24-hour clock it had.
-- Self-set only, like match_watchlist; read by the SPA off the session probe.
ALTER TABLE users ADD COLUMN clock_24h INTEGER NOT NULL DEFAULT 1;
