package com.example.image_back.domain

enum class MediaKind {
    IMAGE,
    VIDEO;

    val wireName: String get() = name.lowercase()
    val label: String get() = if (this == IMAGE) "图片" else "视频"

    companion object {
        fun fromWire(value: String): MediaKind =
            if (value.equals("video", ignoreCase = true)) VIDEO else IMAGE
    }
}

/**
 * One readable row of the system media library. The raw bytes always stay in
 * MediaStore; [contentUri] is resolved on demand from the id and kind.
 */
data class MediaItem(
    val mediaStoreId: Long,
    val albumName: String,
    val originalName: String,
    val mediaKind: MediaKind,
    val mimeType: String,
    val sizeBytes: Long,
    val dateAddedMs: Long?,
    val dateModifiedMs: Long,
    val dateTakenMs: Long?,
    val durationMs: Long,
) {
    val key: String get() = "${mediaKind.wireName}:$mediaStoreId"

    /**
     * N-07 / TA-01: creation time means DATE_ADDED, falling back to
     * DATE_MODIFIED only when DATE_ADDED is absent. MediaStore returns seconds.
     */
    val createdSortAtMs: Long get() = dateAddedMs ?: dateModifiedMs

    /** FR-A02 browsing order: capture time, then date added, then id. */
    val displaySortAtMs: Long get() = dateTakenMs ?: dateAddedMs ?: dateModifiedMs
}

data class AlbumSummary(
    val name: String,
    val cover: MediaItem?,
    val mediaCount: Int,
    val imageCount: Int,
    val videoCount: Int,
    val totalBytes: Long,
)

data class MediaFingerprint(
    val sha256: String,
    val byteCount: Long,
    val metadataSizeBytes: Long,
    val dateModifiedMs: Long,
    val computedAtMs: Long,
)

data class FingerprintedMedia(
    val media: MediaItem,
    val sha256: String,
    val byteCount: Long,
)

enum class ServerBackupState {
    GREEN,
    BLUE,
    UNAVAILABLE,
    UNKNOWN;

    val isConfirmedBackup: Boolean get() = this == GREEN
    val isBlueCandidate: Boolean get() = this == BLUE

    companion object {
        fun parse(value: String): ServerBackupState = when (value.lowercase()) {
            "green" -> GREEN
            "blue" -> BLUE
            "unavailable" -> UNAVAILABLE
            else -> UNKNOWN
        }
    }
}

data class BackupStatus(
    val state: ServerBackupState,
    val verifiedCount: Int,
    val enabledCount: Int,
    val lastConfirmedAt: Long?,
    val conflict: Boolean,
    val cachedAt: Long? = null,
    val mediaId: String? = null,
    val targets: List<TargetBackupResult> = emptyList(),
) {
    val shortLabel: String
        get() = when (state) {
            ServerBackupState.GREEN -> "已备份 $verifiedCount/$enabledCount"
            ServerBackupState.BLUE ->
                if (verifiedCount > 0) "未备份 $verifiedCount/$enabledCount" else "未备份"
            ServerBackupState.UNAVAILABLE -> "不可备份"
            ServerBackupState.UNKNOWN -> "未同步"
        }
}

data class TargetBackupResult(
    val displayName: String,
    /** PENDING / COPYING / VERIFIED / FAILED */
    val state: String,
    val reason: String? = null,
)

data class QuantityPlan(
    val requestedCount: Int,
    val candidateCount: Int,
    val candidateImageCount: Int,
    val candidateVideoCount: Int,
    val chosen: List<MediaItem>,
    val allCandidates: List<MediaItem>,
) {
    val requestedMoreThanAvailable: Boolean get() = requestedCount > candidateCount
    val totalBytes: Long get() = chosen.sumOf { it.sizeBytes }
}

enum class LocalOperationState {
    PREPARING,
    UPLOADING,
    WAITING_REMOTE,
    PAUSED_USER,
    PAUSED_SYSTEM,
    TERMINAL,
    FAILED,
}

enum class AppTab(val label: String) {
    ALBUMS("图集"),
    ONLINE("在线图库"),
    TASKS("任务"),
    LOGS("日志"),
    SETTINGS("设置"),
}

data class ApiProfile(val baseUrl: String, val token: String)
