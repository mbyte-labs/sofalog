-- TMDB's own id for an episode (D-040). The Android app's snapshot and command
-- batch address an episode by it, with show + season + number as the fallback:
-- TMDB renumbers, and the id is what survives a renumber.
--
-- This supersedes the "No tmdb_id" paragraph of the frozen baseline's comment
-- on episodes, and keeps the property that paragraph protected:
--
--   * NULLABLE. A row whose stored season document names no id, and an episode
--     TMDB stopped listing, hold NULL. Position stays the natural key.
--   * NOT UNIQUE, on purpose. A second UNIQUE would turn a TMDB renumber into a
--     hard failure of the refresh upsert. The writer (upsertEpisodes) releases
--     an id from its old position before giving it to the new one, so one show
--     never has two rows claiming an id — but nothing fails if TMDB ever sends
--     a document that would have made it so.
--
-- Existing rows are filled by a Go step at startup out of the stored season
-- documents, not here: extracting a value from JSON is dialect-specific, and
-- this file must run unmodified on SQLite and Postgres.
ALTER TABLE episodes ADD COLUMN tmdb_id INTEGER;

-- Resolving an episode by its TMDB id; every reader also scopes by show_id.
CREATE INDEX idx_episodes_tmdb_id ON episodes(tmdb_id);
