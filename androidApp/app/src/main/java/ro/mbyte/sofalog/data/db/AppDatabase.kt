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
    ],
    // Version 1 is the baseline: the schema is created from the entities, with no migration
    // history behind it. From here on every schema change bumps the version and carries a real
    // Migration, registered in open() — never a destructive fallback.
    // Version 2 added imdb_ratings (SPEC D-041).
    version = 2,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun videoDao(): VideoDao
    abstract fun settingsDao(): SettingsDao
    abstract fun tmdbSyncDao(): TmdbSyncDao
    abstract fun imdbDao(): ImdbDao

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

        fun open(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "sofalog.db")
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
