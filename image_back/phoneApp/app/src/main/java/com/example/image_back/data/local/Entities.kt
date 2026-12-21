package com.example.image_back.data.local

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Relation

@Entity(
    tableName = "fingerprint_cache",
    primaryKeys = ["mediaStoreId", "dateModifiedMs", "sizeBytes"],
)
data class FingerprintEntity(
    val mediaStoreId: Long,
    val dateModifiedMs: Long,
    /** The MediaStore size that participated in the cache key. */
    val sizeBytes: Long,
    val sha256: String,
    /** Exact number of bytes read while hashing. */
    val byteCount: Long,
    val computedAtMs: Long,
)

@Entity(
    tableName = "media_status_cache",
    primaryKeys = ["serverBaseUrl", "albumName", "originalName", "sizeBytes", "sha256"],
)
data class StatusCacheEntity(
    val serverBaseUrl: String,
    val albumName: String,
    val originalName: String,
    val sizeBytes: Long,
    val sha256: String,
    val state: String,
    val verifiedCount: Int,
    val enabledCount: Int,
    val lastConfirmedAt: Long?,
    val conflict: Boolean,
    val cachedAt: Long,
    val mediaId: String? = null,
    val targetsJson: String? = null,
)

@Entity(
    tableName = "pending_operations",
    indices = [
        Index(value = ["serverOperationId"]),
        Index(value = ["serverBaseUrl", "localState"]),
        Index(value = ["createdAtMs"]),
    ],
)
data class PendingOperationEntity(
    @androidx.room.PrimaryKey
    val localId: String,
    val idempotencyKey: String,
    val serverBaseUrl: String,
    val serverOperationId: String? = null,
    val albumName: String,
    /** manual, by_count or retry */
    val mode: String,
    val requestedCount: Int? = null,
    val serverKind: String? = null,
    /** OPEN / RUNNING / COMPLETED / PARTIAL / FAILED / CANCELLED from the server. */
    val serverState: String? = null,
    val localState: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val finalizedAtMs: Long? = null,
    val logId: String? = null,
    val lastError: String? = null,
    val lastErrorCode: String? = null,
)

@Entity(
    tableName = "pending_items",
    primaryKeys = ["operationId", "ordinal"],
    foreignKeys = [
        ForeignKey(
            entity = PendingOperationEntity::class,
            parentColumns = ["localId"],
            childColumns = ["operationId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["operationId"])],
)
data class PendingItemEntity(
    val operationId: String,
    val ordinal: Int,
    val mediaStoreId: Long,
    val albumName: String,
    val originalName: String,
    val mediaKind: String,
    val mimeType: String,
    /** Exact bytes declared to the server (the raw source byte count). */
    val sizeBytes: Long,
    val dateAddedMs: Long?,
    val dateModifiedMs: Long,
    val durationMs: Long,
    val sha256: String,
    /** upload / reuse / conflict / noop, decided by the server. */
    val action: String? = null,
    val serverItemState: String? = null,
    val mediaId: String? = null,
    val uploadSessionId: String? = null,
    val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    val receivedBytes: Long = 0,
    val nextChunk: Int = 0,
    val uploadState: String? = null,
    val verifiedCount: Int = 0,
    val enabledCount: Int = 0,
    val hint: String? = null,
    val errorCode: String? = null,
    val targetsJson: String? = null,
    val localError: String? = null,
) {
    companion object {
        const val DEFAULT_CHUNK_SIZE = 4 * 1024 * 1024
    }
}

data class PendingOperationWithItems(
    @Embedded val operation: PendingOperationEntity,
    @Relation(parentColumn = "localId", entityColumn = "operationId")
    val items: List<PendingItemEntity>,
) {
    val orderedItems: List<PendingItemEntity> get() = items.sortedBy { it.ordinal }
}

/**
 * A local-only, user-confirmed restore from the online library. It never
 * creates a server operation or a backup log. The token is deliberately not
 * part of this table.
 */
@Entity(
    tableName = "restore_tasks",
    indices = [
        Index(value = ["serverBaseUrl", "state"]),
        Index(value = ["createdAtMs"]),
    ],
)
data class RestoreTaskEntity(
    @androidx.room.PrimaryKey
    val localId: String,
    val serverBaseUrl: String,
    val albumId: String,
    val albumName: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    /** RUNNING / PAUSED_SYSTEM / COMPLETED / PARTIAL / FAILED / CANCELLED */
    val state: String,
    val lastError: String? = null,
)

@Entity(
    tableName = "restore_items",
    primaryKeys = ["taskId", "ordinal"],
    foreignKeys = [
        ForeignKey(
            entity = RestoreTaskEntity::class,
            parentColumns = ["localId"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["taskId"]), Index(value = ["state"])],
)
data class RestoreItemEntity(
    val taskId: String,
    val ordinal: Int,
    val mediaId: String,
    val originalName: String,
    val mediaKind: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    /** PENDING / RUNNING / SAVED / ALREADY_EXISTS / CONFLICT / FAILED / CANCELLED */
    val state: String = "PENDING",
    val receivedBytes: Long = 0,
    val etag: String? = null,
    val pendingUri: String? = null,
    val savedUri: String? = null,
    val localMediaStoreId: Long? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
)

data class RestoreTaskWithItems(
    @Embedded val task: RestoreTaskEntity,
    @Relation(parentColumn = "localId", entityColumn = "taskId")
    val items: List<RestoreItemEntity>,
) {
    val orderedItems: List<RestoreItemEntity> get() = items.sortedBy { it.ordinal }
}
