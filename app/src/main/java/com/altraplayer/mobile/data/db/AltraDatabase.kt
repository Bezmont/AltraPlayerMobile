package com.altraplayer.mobile.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        FavoriteEntity::class,
        PlayCountEntity::class,
        PlaylistEntity::class,
        PlaylistSongEntity::class,
        QueueItemEntity::class,
        SongPathEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class AltraDatabase : RoomDatabase() {
    abstract fun favoriteDao(): FavoriteDao
    abstract fun playCountDao(): PlayCountDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun queueDao(): QueueDao
    abstract fun songIdentityDao(): SongIdentityDao

    companion object {
        /** v2 adds `song_paths` (see [SongPathEntity]). Must match Room's generated schema exactly. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `song_paths` " +
                        "(`songId` INTEGER NOT NULL, `path` TEXT NOT NULL, PRIMARY KEY(`songId`))",
                )
            }
        }

        @Volatile
        private var instance: AltraDatabase? = null

        fun get(context: Context): AltraDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AltraDatabase::class.java,
                    "altra.db",
                ).addMigrations(MIGRATION_1_2).build().also { instance = it }
            }
    }
}
