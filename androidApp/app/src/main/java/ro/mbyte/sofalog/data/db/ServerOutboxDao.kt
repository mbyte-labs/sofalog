package ro.mbyte.sofalog.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import ro.mbyte.sofalog.domain.SyncCommand
import ro.mbyte.sofalog.domain.encodeSyncCommand

/*
 * The linked protocol's outbox and the link's shadow row (D-040). `server_linked` is
 * SETTING_SERVER_LINKED, spelled out because a query cannot read a constant.
 */

@Dao
interface ServerOutboxDao {
    @Query("SELECT EXISTS(SELECT 1 FROM settings WHERE name = 'server_linked')")
    suspend fun linked(): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM settings WHERE name = 'server_linked')")
    fun observeLinked(): Flow<Boolean>

    @Query("INSERT OR REPLACE INTO settings (name, value) VALUES ('server_linked', :since)")
    suspend fun markLinked(since: String)

    @Query("DELETE FROM settings WHERE name = 'server_linked'")
    suspend fun clearLinked()

    @Insert
    suspend fun insert(row: ServerOutboxEntity)

    /** The whole queue, oldest first: the push skips held titles, so it reads past the first hundred. */
    @Query("SELECT * FROM user_server_outbox ORDER BY seq")
    suspend fun queue(): List<ServerOutboxEntity>

    @Query("SELECT COUNT(*) FROM user_server_outbox")
    fun observeCount(): Flow<Int>

    /** Commands waiting on a server that does not know their type: it needs updating. */
    @Query("SELECT COUNT(*) FROM user_server_outbox WHERE last_reason = 'unsupported'")
    fun observeUnsupported(): Flow<Int>

    @Query("DELETE FROM user_server_outbox WHERE command_id IN (:ids)")
    suspend fun settle(ids: List<String>)

    @Query("UPDATE user_server_outbox SET last_reason = :reason WHERE command_id = :id")
    suspend fun note(id: String, reason: String)

    @Query("DELETE FROM user_server_outbox")
    suspend fun deleteAll()

    /**
     * One title's queued commands, oldest first — what the pull re-applies on top of its snapshot —
     * with every custom-list command that names no title (`tmdb_id` 0: a list's deletion or
     * reorder reaches each title on it, D-048).
     */
    @Query("SELECT * FROM user_server_outbox WHERE (title_show = :show AND tmdb_id = :tmdbId) OR tmdb_id = 0 ORDER BY seq")
    suspend fun queueFor(show: Boolean, tmdbId: Long): List<ServerOutboxEntity>

    // ---- the pull's two rows (SETTING_SERVER_REVISION, SETTING_SERVER_FIRST_PULL)

    @Query("SELECT value FROM settings WHERE name = 'server_snapshot_revision'")
    suspend fun revision(): String?

    @Query("INSERT OR REPLACE INTO settings (name, value) VALUES ('server_snapshot_revision', :revision)")
    suspend fun setRevision(revision: String)

    /**
     * Forgets the revision, so the next pull fetches in full rather than being answered "nothing
     * changed": after a refused command, an inexact apply, or a local wipe the server knows nothing of.
     */
    @Query("DELETE FROM settings WHERE name = 'server_snapshot_revision'")
    suspend fun clearRevision()

    @Query("SELECT EXISTS(SELECT 1 FROM settings WHERE name = 'server_first_pull')")
    suspend fun firstPullSettled(): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM settings WHERE name = 'server_first_pull')")
    fun observeFirstPullSettled(): Flow<Boolean>

    @Query("INSERT OR REPLACE INTO settings (name, value) VALUES ('server_first_pull', :at)")
    suspend fun settleFirstPull(at: String)

    /** The pull's two rows, the first link's upload and a restore sent while linked: they belong to one link. */
    @Query("DELETE FROM settings WHERE name IN ('server_snapshot_revision', 'server_first_pull', 'server_upload', 'server_restore')")
    suspend fun clearPullState()

    // ---- the first link's upload (SETTING_SERVER_UPLOAD): a PendingUpload, encoded

    @Query("SELECT value FROM settings WHERE name = 'server_upload'")
    suspend fun upload(): String?

    @Query("INSERT OR REPLACE INTO settings (name, value) VALUES ('server_upload', :value)")
    suspend fun setUpload(value: String)

    @Query("DELETE FROM settings WHERE name = 'server_upload'")
    suspend fun clearUpload()

    /** Drops the queued commands an accepted upload carries. */
    @Query("DELETE FROM user_server_outbox WHERE seq IN (:seqs)")
    suspend fun deleteSeqs(seqs: List<Long>)

    // ---- a restore sent while linked (SETTING_SERVER_RESTORE): a PendingServerRestore, encoded

    @Query("SELECT value FROM settings WHERE name = 'server_restore'")
    suspend fun restore(): String?

    @Query("INSERT OR REPLACE INTO settings (name, value) VALUES ('server_restore', :value)")
    suspend fun setRestore(value: String)

    @Query("DELETE FROM settings WHERE name = 'server_restore'")
    suspend fun clearRestore()

    // ---- what the configuration read decides (SETTING_SERVER_CONFIG, _ZONE_MODE, _OMDB_ASKED)

    @Query("SELECT value FROM settings WHERE name = 'server_config'")
    suspend fun config(): String?

    @Query("INSERT OR REPLACE INTO settings (name, value) VALUES ('server_config', :json)")
    suspend fun setConfig(json: String)

    @Query("INSERT OR REPLACE INTO settings (name, value) VALUES ('server_zone_mode', :mode)")
    suspend fun setZoneMode(mode: String)

    @Query("INSERT OR REPLACE INTO settings (name, value) VALUES ('server_omdb_asked', :at)")
    suspend fun setOmdbAsked(at: String)

    /** The configuration and the first link's two answers, which belong to one link. */
    @Query("DELETE FROM settings WHERE name IN ('server_config', 'server_zone_mode', 'server_omdb_asked')")
    suspend fun clearLinkSettings()
}

/**
 * Queues one command for the server. Call it inside the transaction of the local write it
 * describes, so the two land or fail together; while the app is not linked it queues nothing —
 * the guard is the shadow row, read in that same transaction.
 */
suspend fun ServerOutboxDao.enqueueCommand(command: SyncCommand, now: String) {
    if (!linked()) return
    insert(
        ServerOutboxEntity(
            commandId = command.id,
            titleShow = command.title.show,
            tmdbId = command.title.tmdbId,
            body = encodeSyncCommand(command),
            queuedAt = now,
            listId = command.list?.id,
        ),
    )
}
