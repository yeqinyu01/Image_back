package com.example.image_back.domain

/**
 * Conservative preflight for the implemented restore pipeline: the largest
 * original is temporarily needed once in app-private staging and once more
 * while it is copied into the system gallery. Already-present items may make
 * this estimate pessimistic; that is preferable to publishing a partial batch
 * because the volume ran out during the final copy.
 */
fun restoreSpaceRequirement(request: OnlineSaveRequest): Long {
    if (request.items.isEmpty()) return 0L
    val total = request.items.sumOf { it.sizeBytes.coerceAtLeast(0) }
    val largest = request.items.maxOfOrNull { it.sizeBytes.coerceAtLeast(0) } ?: 0L
    if (total > Long.MAX_VALUE - largest) return Long.MAX_VALUE
    return total + largest
}

fun hasEnoughRestoreSpace(availableBytes: Long, request: OnlineSaveRequest): Boolean =
    availableBytes >= restoreSpaceRequirement(request)
