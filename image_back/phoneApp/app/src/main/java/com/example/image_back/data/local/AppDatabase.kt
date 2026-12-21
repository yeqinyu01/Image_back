package com.example.image_back.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        FingerprintEntity::class,
        StatusCacheEntity::class,
        PendingOperationEntity::class,
        PendingItemEntity::class,
        RestoreTaskEntity::class,
        RestoreItemEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun fingerprintDao(): FingerprintDao
    abstract fun statusCacheDao(): StatusCacheDao
    abstract fun operationDao(): OperationDao
    abstract fun restoreDao(): RestoreDao

    companion object {
        fun open(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "image_back.db")
                // Never silently discard backup state on a schema mismatch. Future
                // versions must ship explicit forward migrations.
                .addMigrations(MIGRATION_1_2)
                .build()

        /**
         * v2 only adds local restore tasks. Existing upload/status tables,
         * their rows and all server-side data remain untouched.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `restore_tasks` (" +
                        "`localId` TEXT NOT NULL, `serverBaseUrl` TEXT NOT NULL, `albumId` TEXT NOT NULL, " +
                        "`albumName` TEXT NOT NULL, `createdAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, " +
                        "`state` TEXT NOT NULL, `lastError` TEXT, PRIMARY KEY(`localId`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_restore_tasks_serverBaseUrl_state` " +
                        "ON `restore_tasks` (`serverBaseUrl`, `state`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_restore_tasks_createdAtMs` " +
                        "ON `restore_tasks` (`createdAtMs`)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `restore_items` (" +
                        "`taskId` TEXT NOT NULL, `ordinal` INTEGER NOT NULL, `mediaId` TEXT NOT NULL, " +
                        "`originalName` TEXT NOT NULL, `mediaKind` TEXT NOT NULL, `mimeType` TEXT NOT NULL, " +
                        "`sizeBytes` INTEGER NOT NULL, `sha256` TEXT NOT NULL, `state` TEXT NOT NULL, " +
                        "`receivedBytes` INTEGER NOT NULL, `etag` TEXT, `pendingUri` TEXT, `savedUri` TEXT, " +
                        "`localMediaStoreId` INTEGER, `errorCode` TEXT, `errorMessage` TEXT, " +
                        "PRIMARY KEY(`taskId`, `ordinal`), " +
                        "FOREIGN KEY(`taskId`) REFERENCES `restore_tasks`(`localId`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_restore_items_taskId` ON `restore_items` (`taskId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_restore_items_state` ON `restore_items` (`state`)",
                )
            }
        }
    }
}
