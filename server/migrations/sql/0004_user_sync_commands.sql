-- Commands a linked Android app pushed and the server settled (D-040): one row
-- per command id, per user, written by POST /video/sync/commands.
--
-- The app sends its outbox again whenever a response was lost, and a dated
-- watch always inserts (D-009), so a batch replayed blind would double every
-- mark it holds. A command whose id is here is answered from this row and
-- never run a second time.
--
--   * The row is written in the SAME transaction as the command's effect.
--     Written after it, a crash between the two would apply the command again
--     on the retry.
--   * A REFUSED command is recorded too, and so is one that changed nothing.
--     Replayed, either could come out differently — a drop refused because the
--     show was not started would succeed once a later command of the same
--     batch had started it — and the device would then hold a state the server
--     never agreed to.
--   * A command answered "retry" or "unsupported" is never recorded: it stays
--     in the app's outbox and must be judged again.
--
-- command_id is the client's own (a UUID in practice), unique only per user:
-- two accounts may use the same value.
--
-- Rows older than 90 days are deleted by the hourly tick. A retry follows a
-- lost response at the app's next sync, so that is a wide margin.
CREATE TABLE user_sync_commands (
    user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    command_id  TEXT    NOT NULL,
    outcome     TEXT    NOT NULL CHECK (outcome IN ('applied', 'refused')),
    reason      TEXT,               -- refused only: validation | not_found | conflict
    message     TEXT,               -- refused only: what the app tells the user
    recorded_at TEXT    NOT NULL,   -- RFC3339 UTC, generated in Go
    PRIMARY KEY (user_id, command_id)
);

-- The 90-day prune.
CREATE INDEX idx_user_sync_commands_recorded ON user_sync_commands(recorded_at);
