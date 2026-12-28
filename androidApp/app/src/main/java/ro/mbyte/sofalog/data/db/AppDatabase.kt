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
        CustomListEntity::class,
        CustomListItemEntity::class,
    ],
    // Version 1 is the baseline: the schema is created from the entities, with no migration
    // history behind it. From here on every schema change bumps the version and carries a real
    // Migration, registered in open() — never a destructive fallback.
    // Version 2 added imdb_ratings (SPEC D-041).
    // Version 3 added user_server_outbox, the linked protocol's outbox (SPEC D-040).
    // Version 4 added the custom lists — user_video_lists and user_video_list_items — and the
    // outbox's list_id (SPEC D-048).
    version = 4,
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

        /**
         * The statements must stay what Room generates for [CustomListEntity], [CustomListItemEntity]
         * and [ServerOutboxEntity]'s new column: they are validated on open.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `user_video_lists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`uid` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, " +
                        "`order_by` TEXT NOT NULL, `order_dir` TEXT NOT NULL, `created_at` TEXT NOT NULL)",
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_user_video_lists_uid` ON `user_video_lists` (`uid`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `user_video_list_items` (`list_id` INTEGER NOT NULL, " +
                        "`target_type` TEXT NOT NULL, `target_id` INTEGER NOT NULL, `added_at` TEXT NOT NULL, " +
                        "`position` INTEGER NOT NULL, PRIMARY KEY(`list_id`, `target_type`, `target_id`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_user_video_list_items_target_type_target_id` " +
                        "ON `user_video_list_items` (`target_type`, `target_id`)",
                )
                db.execSQL("ALTER TABLE `user_server_outbox` ADD COLUMN `list_id` TEXT")
            }
        }

        fun open(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "sofalog.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
    }
}
