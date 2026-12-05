package ro.mbyte.sofalog.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        MovieEntity::class,
        ShowEntity::class,
        SeasonEntity::class,
        EpisodeEntity::class,
        WatchEntity::class,
        ShowStateEntity::class,
        RatingEntity::class,
        WatchlistEntity::class,
        FavoriteEntity::class,
        CopyEntity::class,
        SettingEntity::class,
        TmdbAccountEntity::class,
        TmdbSyncEntity::class,
        ImdbRatingEntity::class,
        ServerOutboxEntity::class,
    ],
    // Version 1 is the baseline: the schema is created from the entities, with no migration
    // history behind it. From here on every schema change bumps the version and carries a real
    // Migration, registered in open() — never a destructive fallback.
    // Version 2 added imdb_ratings (SPEC D-041).
    // Version 3 added user_server_outbox, the linked protocol's outbox (SPEC D-040).
    version = 3,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun videoDao(): VideoDao
    abstract fun settingsDao(): SettingsDao
    abstract fun tmdbSyncDao(): TmdbSyncDao
    abstract fun imdbDao(): ImdbDao
    abstract fun serverOutboxDao(): ServerOutboxDao

    companion object {
        /** The statement must stay what Room generates for [ImdbRatingEntity]: it is validated on open. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `imdb_ratings` (`lookup` TEXT NOT NULL, `rating` REAL, " +
                        "`votes` INTEGER, `fetched_at` TEXT NOT NULL, PRIMARY KEY(`lookup`))",
                )
            }
        }

        /** The statements must stay what Room generates for [ServerOutboxEntity]: they are validated on open. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `user_server_outbox` (`seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`command_id` TEXT NOT NULL, `title_show` INTEGER NOT NULL, `tmdb_id` INTEGER NOT NULL, " +
                        "`body` TEXT NOT NULL, `queued_at` TEXT NOT NULL, `last_reason` TEXT)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_user_server_outbox_command_id` " +
                        "ON `user_server_outbox` (`command_id`)",
                )
            }
        }

        fun open(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "sofalog.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
    }
}
