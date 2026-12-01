-- IMDb scores fetched from OMDb with the server's own key (D-042): a cache,
-- one row per title looked up. SHARED — no user_ prefix: a score is a fact
-- about a title, identical for every account, the jellyfin_library posture.
--
-- lookup is a movie's or a show's IMDb id ("tt0133093"), or a show's id with
-- an episode's position ("tt0903747/2/5") — sofalog holds no IMDb id for an
-- episode, and OMDb resolves the pair itself. A row with a NULL rating is
-- IMDb having no score, kept so the question is not asked again on every view.
--
-- Not a D-008 reference and never joined to the catalog: the key is IMDb's
-- id, so a title that is not tracked can have a row. Rows are refetched on
-- view once fetched_at is a day old, and never deleted.
CREATE TABLE imdb_ratings (
    lookup     TEXT    PRIMARY KEY,
    rating     REAL,                -- 0-10, one decimal; NULL = IMDb has none
    votes      INTEGER,
    fetched_at TEXT    NOT NULL     -- RFC3339 UTC, generated in Go
);
