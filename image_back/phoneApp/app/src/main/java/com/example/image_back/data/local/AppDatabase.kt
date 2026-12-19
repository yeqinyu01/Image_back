package com.example.image_back.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        FingerprintEntity::class,
        StatusCacheEntity::class,
        PendingOperationEntity::class,
        PendingItemEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun fingerprintDao(): FingerprintDao
    abstract fun statusCacheDao(): StatusCacheDao
    abstract fun operationDao(): OperationDao

    companion object {
        fun open(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "image_back.db")
                // Never silently discard backup state on a schema mismatch. Future
                // versions must ship explicit forward migrations.
                .build()
    }
}
