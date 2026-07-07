package com.altraplayer.mobile.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        FavoriteEntity::class,
        PlayCountEntity::class,
        PlaylistEntity::class,
        PlaylistSongEntity::class,
        QueueItemEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AltraDatabase : RoomDatabase() {
    abstract fun favoriteDao(): FavoriteDao
    abstract fun playCountDao(): PlayCountDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun queueDao(): QueueDao

    companion object {
        @Volatile
        private var instance: AltraDatabase? = null

        fun get(context: Context): AltraDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AltraDatabase::class.java,
                    "altra.db",
                ).build().also { instance = it }
            }
    }
}
