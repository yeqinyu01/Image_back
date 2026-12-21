package com.example.image_back.domain

import com.example.image_back.data.local.RestoreItemEntity

fun restoreProgress(items: List<RestoreItemEntity>): RestoreProgress {
    val totalBytes = items.sumOf { it.sizeBytes.coerceAtLeast(0) }
    var saved = 0
    var already = 0
    var failed = 0
    var cancelled = 0
    var pending = 0
    var bytes = 0L
    for (item in items) {
        val size = item.sizeBytes.coerceAtLeast(0)
        when (item.state) {
            RestoreItemState.SAVED.name -> {
                saved++
                bytes += size
            }
            RestoreItemState.ALREADY_EXISTS.name -> {
                already++
                bytes += size
            }
            RestoreItemState.FAILED.name, RestoreItemState.CONFLICT.name -> {
                failed++
                bytes += item.receivedBytes.coerceIn(0, size)
            }
            RestoreItemState.CANCELLED.name -> cancelled++
            else -> {
                pending++
                bytes += item.receivedBytes.coerceIn(0, size)
            }
        }
    }
    val percent = if (totalBytes > 0) ((bytes.coerceAtMost(totalBytes) * 100) / totalBytes).toInt() else 0
    return RestoreProgress(
        total = items.size,
        saved = saved,
        alreadyExists = already,
        failed = failed,
        cancelled = cancelled,
        pending = pending,
        processedBytes = bytes.coerceAtMost(totalBytes),
        totalBytes = totalBytes,
        percent = percent.coerceIn(0, 100),
    )
}
