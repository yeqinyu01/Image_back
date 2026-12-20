package com.example.image_back.transfer

import com.example.image_back.data.local.PendingItemEntity

/**
 * Next action for the strict upload-one/verify-one pipeline. Pure so JVM tests
 * can prove that a later WAITING_UPLOAD item is never selected while an earlier
 * accepted upload is still awaiting its server DONE/DOUBTFUL result.
 */
sealed interface UploadStep {
    /** Poll the server for this accepted upload before starting any later upload. */
    data class AwaitResolution(val ordinal: Int) : UploadStep

    /** Upload this item next. */
    data class Upload(val ordinal: Int) : UploadStep

    /** No item needs uploading or per-item resolution (remote polling continues). */
    data object None : UploadStep
}

internal val ENDED_SERVER_ITEM_STATES = setOf("DONE", "DOUBTFUL", "NOOP")

fun nextUploadStep(items: List<PendingItemEntity>): UploadStep {
    val interruptedCompletion = items.firstOrNull { item ->
        item.action == "upload" &&
            item.uploadState == "COMPLETED" &&
            item.serverItemState !in ENDED_SERVER_ITEM_STATES
    }
    if (interruptedCompletion != null) return UploadStep.AwaitResolution(interruptedCompletion.ordinal)
    val next = items.firstOrNull { item ->
        item.action == "upload" &&
            item.serverItemState == "WAITING_UPLOAD" &&
            item.uploadState !in setOf("COMPLETED", "FAILED")
    }
    return if (next == null) UploadStep.None else UploadStep.Upload(next.ordinal)
}
