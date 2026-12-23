package com.example.image_back.data.remote

import kotlinx.serialization.Serializable

@Serializable
data class HealthDto(
    val version: String = "",
    val apiVersion: Int? = null,
    val ready: Boolean = false,
)

@Serializable
data class ApiErrorDto(
    val code: String = "UNKNOWN",
    val message: String = "",
    val retryable: Boolean = false,
)

@Serializable
data class ErrorEnvelope(val error: ApiErrorDto)

@Serializable
data class StatusQueryItem(
    val albumName: String,
    val originalName: String,
    val mediaKind: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
)

@Serializable
data class StatusRequest(val items: List<StatusQueryItem>)

@Serializable
data class MediaStatusDto(
    val albumName: String,
    val originalName: String,
    val sizeBytes: Long,
    val sha256: String,
    val state: String = "unknown",
    val verifiedCount: Int = 0,
    val enabledCount: Int = 0,
    val lastConfirmedAt: Long? = null,
    val conflict: Boolean = false,
    val mediaId: String? = null,
    val targets: List<TargetProgressDto> = emptyList(),
)

@Serializable
data class StatusResponse(val items: List<MediaStatusDto> = emptyList())

@Serializable
data class OperationItemInput(
    val ordinal: Int,
    val albumName: String,
    val originalName: String,
    val mediaKind: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val dateAdded: Long? = null,
    val dateModified: Long? = null,
)

@Serializable
data class CreateOperationRequest(
    val albumName: String,
    /** manual, by_count or retry */
    val mode: String,
    val requestedCount: Int? = null,
    val items: List<OperationItemInput>,
)

@Serializable
data class TargetProgressDto(
    val targetId: String,
    val displayName: String = "",
    /** PENDING / COPYING / VERIFIED / FAILED */
    val state: String = "PENDING",
    val reason: String? = null,
)

@Serializable
data class OperationItemDto(
    val ordinal: Int,
    val mediaId: String? = null,
    /** upload / reuse / conflict / noop */
    val action: String = "upload",
    /** WAITING_UPLOAD / REPLICATING / DONE / DOUBTFUL / NOOP */
    val state: String = "WAITING_UPLOAD",
    val uploadSessionId: String? = null,
    val verifiedCount: Int = 0,
    val enabledCount: Int = 0,
    val hint: String? = null,
    val errorCode: String? = null,
    val targets: List<TargetProgressDto> = emptyList(),
)

@Serializable
data class OperationDto(
    val id: String,
    val kind: String = "manual",
    val mode: String? = null,
    val albumName: String,
    val state: String,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val finalizedAt: Long? = null,
    val logId: String? = null,
    val items: List<OperationItemDto> = emptyList(),
    /** Optional user-readable explanation when the operation itself is refused/failed. */
    val hint: String? = null,
)

@Serializable
data class UploadSessionDto(
    val id: String,
    val chunkSize: Int = 4 * 1024 * 1024,
    val receivedBytes: Long = 0,
    val nextChunk: Int = 0,
    /** OPEN / UPLOADING / COMPLETED / FAILED */
    val state: String = "OPEN",
)

@Serializable
data class LogDto(
    val id: String,
    val kind: String = "manual",
    val createdAt: Long,
    val finalizedAt: Long? = null,
    val successCount: Int = 0,
    val doubtful: List<DoubtfulDto> = emptyList(),
    val notes: List<String> = emptyList(),
)

@Serializable
data class DoubtfulDto(
    val name: String,
    val reason: String? = null,
)

@Serializable
data class LogPageDto(
    val logs: List<LogDto> = emptyList(),
    val nextCursor: String? = null,
)

@Serializable
data class BatchDeleteResultDto(
    val deletedIds: List<String> = emptyList(),
    val notFoundIds: List<String> = emptyList(),
)

@Serializable
data class BackfillPlanDto(
    val id: String = "",
    /** SCHEDULED / RUNNING / COMPLETED / CANCELLED */
    val state: String = "",
    val startAt: Long? = null,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    /** Present when retrying cannot finish, e.g. a source replica is missing or a target is full. */
    val attentionMessage: String? = null,
)

@Serializable
data class BackfillDto(
    val enabled: Boolean = false,
    val startAt: Long? = null,
    val invalidatedStartAt: Long? = null,
    val updatedAt: Long = 0,
    val plan: BackfillPlanDto? = null,
    val lastResult: LogDto? = null,
    /** Current unresolved items of the latest plan; history lives in lastResult only. */
    val doubtful: List<BackfillDoubtfulDto> = emptyList(),
)

@Serializable
data class BackfillDoubtfulDto(
    val mediaId: String = "",
    val albumName: String = "",
    val originalName: String = "",
    val reason: String = "",
)

@Serializable
data class BackfillUpdateRequest(
    val enabled: Boolean,
    val startAt: Long? = null,
)

@Serializable
data class VerificationDto(
    val id: String,
    val mediaId: String,
    /** QUEUED / RUNNING / COMPLETED */
    val state: String = "QUEUED",
    val findings: List<String> = emptyList(),
)

@Serializable
data class StartVerificationResponse(val verificationId: String)

@Serializable
data class OnlineAlbumDto(
    val albumId: String,
    val name: String,
    val availableCount: Int = 0,
    val imageCount: Int = 0,
    val videoCount: Int = 0,
    val totalBytes: Long = 0,
    val coverMediaId: String? = null,
)

@Serializable
data class OnlineAlbumPageDto(
    val items: List<OnlineAlbumDto> = emptyList(),
    val nextCursor: String? = null,
)

@Serializable
data class OnlineMediaDto(
    val mediaId: String,
    val originalName: String,
    val mediaKind: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val dateAdded: Long? = null,
    val durationMs: Long? = null,
)

@Serializable
data class OnlineAlbumMediaPageDto(
    val album: OnlineAlbumDto,
    val items: List<OnlineMediaDto> = emptyList(),
    val nextCursor: String? = null,
)
