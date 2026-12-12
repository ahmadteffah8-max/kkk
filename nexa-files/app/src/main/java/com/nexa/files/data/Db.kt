package com.nexa.files.data

import android.content.Context
import androidx.room.*

@Entity(tableName = "favorites")
data class FavoriteEntity(
    @PrimaryKey val key: String,
    val name: String,
    val isDir: Boolean,
    val path: String?,
    val uri: String?,
    val mime: String?,
    val addedAt: Long
)

@Entity(tableName = "recents")
data class RecentEntity(
    @PrimaryKey val key: String,
    val name: String,
    val isDir: Boolean,
    val path: String?,
    val uri: String?,
    val mime: String?,
    val openedAt: Long
)

@Entity(tableName = "trash")
data class TrashEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val originalPath: String,
    val trashPath: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val deletedAt: Long
)

@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorites ORDER BY addedAt DESC")
    suspend fun all(): List<FavoriteEntity>

    @Query("SELECT COUNT(*) FROM favorites WHERE `key` = :key")
    suspend fun has(key: String): Int

    @Query("SELECT `key` FROM favorites")
    suspend fun keys(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(e: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE `key` = :key")
    suspend fun remove(key: String)
}

@Dao
interface RecentDao {
    @Query("SELECT * FROM recents ORDER BY openedAt DESC LIMIT 200")
    suspend fun all(): List<RecentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(e: RecentEntity)

    @Query("DELETE FROM recents")
    suspend fun clear()
}

@Dao
interface TrashDao {
    @Query("SELECT * FROM trash ORDER BY deletedAt DESC")
    suspend fun all(): List<TrashEntity>

    @Insert
    suspend fun put(e: TrashEntity): Long

    @Delete
    suspend fun remove(e: TrashEntity)
}

@Database(entities = [FavoriteEntity::class, RecentEntity::class, TrashEntity::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun favorites(): FavoriteDao
    abstract fun recents(): RecentDao
    abstract fun trash(): TrashDao

    companion object {
        @Volatile private var inst: AppDatabase? = null
        fun get(c: Context): AppDatabase = inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(c.applicationContext, AppDatabase::class.java, "nexa.db")
                .build().also { inst = it }
        }
    }
}
