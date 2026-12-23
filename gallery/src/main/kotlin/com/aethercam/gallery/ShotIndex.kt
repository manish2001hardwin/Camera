package com.aethercam.gallery

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "shots")
data class ShotRow(
    @PrimaryKey val id: String,
    val createdAtMillis: Long,
    val state: String,
    val lookId: String,
    val outputUri: String?,
    val updatedAtMillis: Long,
)

private fun Recipe.row() =
    ShotRow(id, createdAtMillis, state.name, lookId, outputUri, System.currentTimeMillis())

@Dao
abstract class ShotDao {
    @Query("SELECT * FROM shots ORDER BY createdAtMillis DESC")
    abstract fun observe(): Flow<List<ShotRow>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun put(row: ShotRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putAll(rows: List<ShotRow>)

    @Query("DELETE FROM shots")
    abstract suspend fun clear()

    @Transaction
    open suspend fun replaceAll(rows: List<ShotRow>) {
        clear()
        putAll(rows)
    }
}

@Database(entities = [ShotRow::class], version = 1, exportSchema = false)
abstract class ShotDatabase : RoomDatabase() {
    abstract fun shots(): ShotDao
}

/**
 * A fast list for the gallery. The `recipe.json` files stay the source of truth,
 * so the index can always be thrown away and rebuilt from them.
 */
class ShotIndex(context: Context) {
    private val dao = Room.databaseBuilder(context, ShotDatabase::class.java, "shots.db")
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()
        .shots()

    fun observe(): Flow<List<ShotRow>> = dao.observe()

    suspend fun put(recipe: Recipe) = dao.put(recipe.row())

    suspend fun rebuild(recipes: List<Recipe>) = dao.replaceAll(recipes.map { it.row() })
}
