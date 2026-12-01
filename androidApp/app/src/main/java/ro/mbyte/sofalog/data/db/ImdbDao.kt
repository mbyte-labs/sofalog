package ro.mbyte.sofalog.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ImdbDao {
    @Query("SELECT * FROM imdb_ratings WHERE lookup = :lookup")
    fun observe(lookup: String): Flow<ImdbRatingEntity?>

    @Query("SELECT * FROM imdb_ratings WHERE lookup = :lookup")
    suspend fun get(lookup: String): ImdbRatingEntity?

    @Upsert
    suspend fun put(row: ImdbRatingEntity)

    /** Removing the key forgets what it fetched. */
    @Query("DELETE FROM imdb_ratings")
    suspend fun clear()
}
