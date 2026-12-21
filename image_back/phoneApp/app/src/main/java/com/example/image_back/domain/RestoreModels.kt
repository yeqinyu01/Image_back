package com.example.image_back.domain

enum class RestoreTaskState {
    RUNNING,
    PAUSED_SYSTEM,
    COMPLETED,
    PARTIAL,
    FAILED,
    CANCELLED;

    val isActive: Boolean get() = this == RUNNING || this == PAUSED_SYSTEM
    val isRetryable: Boolean get() = this == PARTIAL || this == FAILED
}

enum class RestoreItemState {
    PENDING,
    RUNNING,
    SAVED,
    ALREADY_EXISTS,
    CONFLICT,
    FAILED,
    CANCELLED;

    val isSuccessful: Boolean get() = this == SAVED || this == ALREADY_EXISTS
    val isRetryable: Boolean get() = this == FAILED || this == CONFLICT
}

data class RestoreProgress(
    val total: Int,
    val saved: Int,
    val alreadyExists: Int,
    val failed: Int,
    val cancelled: Int,
    val pending: Int,
    val processedBytes: Long,
    val totalBytes: Long,
    val percent: Int,
) {
    val finished: Int get() = saved + alreadyExists + failed + cancelled
    val retryable: Int get() = failed
    val active: Boolean get() = pending > 0
}
