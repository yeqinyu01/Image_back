package com.example.image_back.domain

import com.example.image_back.data.local.PendingItemEntity

/**
 * User-visible task counters derived solely from the persisted server snapshot
 * plus confirmed local upload checkpoints. Keeping the definitions here makes
 * the live UI, notification, and tests agree on what each count means.
 */
data class OperationProgressCounts(
    val total: Int,
    /** Items whose bytes were uploaded in this operation and accepted by the server. */
    val uploaded: Int,
    /** Items with a terminal server item state: DONE, DOUBTFUL, or NOOP. */
    val ended: Int,
    /** Items whose new replica(s) are all verified (NOOP is not new work). */
    val verified: Int,
    /** Uploaded items still waiting for the server to finish target verification. */
    val validating: Int,
    /** Non-conflict DOUBTFUL items eligible for "retry unfinished items". */
    val retryable: Int,
)

private val ENDED_ITEM_STATES = setOf("DONE", "DOUBTFUL", "NOOP")
private val SERVER_HAS_UPLOAD_STATES = setOf("REPLICATING", "DONE", "DOUBTFUL")

fun operationProgress(items: List<PendingItemEntity>): OperationProgressCounts {
    var uploaded = 0
    var ended = 0
    var verified = 0
    var validating = 0
    var retryable = 0
    for (item in items) {
        val serverState = item.serverItemState
        val wasUploaded = item.action == "upload" &&
            (item.uploadState == "COMPLETED" || serverState in SERVER_HAS_UPLOAD_STATES)
        if (wasUploaded) uploaded++
        if (serverState in ENDED_ITEM_STATES) ended++
        if (serverState == "DONE" && item.action != "noop") verified++
        if (wasUploaded && serverState !in ENDED_ITEM_STATES) validating++
        if (serverState == "DOUBTFUL" && item.action != "conflict" && item.action != "noop") retryable++
    }
    return OperationProgressCounts(
        total = items.size,
        uploaded = uploaded,
        ended = ended,
        verified = verified,
        validating = validating,
        retryable = retryable,
    )
}
