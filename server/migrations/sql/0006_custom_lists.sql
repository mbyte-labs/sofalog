-- Custom lists (D-048): lists a user makes and names, beside the built-in
-- watchlist, favorites and dropped lists. Two per-user tables — the lists and
-- their items.
--
-- A list stores its own order: order_by says what its items are sorted on
-- (title, the user's own rating, the date added, or a hand-made order) and
-- order_dir which way. The order belongs to the list, not to a page visit, so
-- the web and a linked device show the same list the same way.
--
-- uid is how a linked Android app names the list (D-040: nothing on the wire
-- is a local id). The side that creates the list makes it up — the app for a
-- list made on the phone, the server for one made on the web — and it is
-- unique per user only.
CREATE TABLE user_video_lists (
    id          INTEGER PRIMARY KEY,
    user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    uid         TEXT    NOT NULL,
    name        TEXT    NOT NULL,
    description TEXT    NOT NULL DEFAULT '',
    order_by    TEXT    NOT NULL CHECK (order_by IN ('title','rating','added','custom')),
    order_dir   TEXT    NOT NULL CHECK (order_dir IN ('asc','desc')),
    created_at  TEXT    NOT NULL,   -- RFC3339 UTC, generated in Go
    updated_at  TEXT    NOT NULL,
    UNIQUE (user_id, uid)
);
CREATE INDEX idx_user_video_lists_user ON user_video_lists(user_id, created_at);

-- One row per title on a list. The watchlist's shape plus the list it belongs
-- to and a position: movies and shows only, never seasons or episodes, and a
-- row alone is a D-008 reference. target_id has no foreign key (polymorphic),
-- so every delete path removes these rows explicitly; the pair
-- (target_type, target_id) identifies the title, never the id alone (D-013).
--
-- user_id repeats the list's owner so every query on personal state filters on
-- the user directly, like every other user_ table.
--
-- position is the item's place in a 'custom' order and is kept whatever the
-- list's order is, so switching a list to custom and back loses nothing. Two
-- items may share a position; added_at breaks the tie.
CREATE TABLE user_video_list_items (
    list_id     INTEGER NOT NULL REFERENCES user_video_lists(id) ON DELETE CASCADE,
    user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    target_type TEXT    NOT NULL CHECK (target_type IN ('movie','show')),
    target_id   INTEGER NOT NULL,            -- no FK: polymorphic
    added_at    TEXT    NOT NULL,
    position    INTEGER NOT NULL,
    PRIMARY KEY (list_id, target_type, target_id)
);
CREATE INDEX idx_user_video_list_items_user ON user_video_list_items(user_id, target_type, target_id);
CREATE INDEX idx_user_video_list_items_ref  ON user_video_list_items(target_type, target_id);
