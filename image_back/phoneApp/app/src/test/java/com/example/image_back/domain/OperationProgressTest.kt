package com.example.image_back.domain

import com.example.image_back.data.local.PendingItemEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class OperationProgressTest {
    private fun item(
        ordinal: Int,
        action: String? = "upload",
        state: String? = null,
        uploadState: String? = null,
    ) = PendingItemEntity(
        operationId = "local-op",
        ordinal = ordinal,
        mediaStoreId = ordinal.toLong(),
        albumName = "Camera",
        originalName = "IMG_$ordinal.jpg",
        mediaKind = "image",
        mimeType = "image/jpeg",
        sizeBytes = 100,
        dateAddedMs = 1,
        dateModifiedMs = 1,
        durationMs = 0,
        sha256 = "digest-$ordinal",
        action = action,
        serverItemState = state,
        uploadState = uploadState,
    )

    @Test
    fun `counts grow as each uploaded item is verified while later items wait`() {
        val firstVerified = listOf(
            item(0, state = "DONE", uploadState = "COMPLETED"),
            item(1, state = "REPLICATING", uploadState = "COMPLETED"),
            item(2),
            item(3),
        )
        assertEquals(
            OperationProgressCounts(
                total = 4,
                uploaded = 2,
                ended = 1,
                verified = 1,
                validating = 1,
                retryable = 0,
            ),
            operationProgress(firstVerified),
        )

        val beforeNextUpload = listOf(
            item(0, state = "DONE", uploadState = "COMPLETED"),
            item(1),
            item(2),
            item(3),
        )
        assertEquals(
            OperationProgressCounts(
                total = 4,
                uploaded = 1,
                ended = 1,
                verified = 1,
                validating = 0,
                retryable = 0,
            ),
            operationProgress(beforeNextUpload),
        )
    }

    @Test
    fun `terminal failures count as ended but only DONE counts as verified`() {
        val items = listOf(
            item(0, state = "DOUBTFUL", uploadState = "COMPLETED"),
            item(1, action = "conflict", state = "DOUBTFUL"),
            item(2, action = "noop", state = "NOOP"),
            item(3, action = "reuse", state = "DONE"),
        )
        assertEquals(
            OperationProgressCounts(
                total = 4,
                uploaded = 1,
                ended = 4,
                verified = 1,
                validating = 0,
                retryable = 1,
            ),
            operationProgress(items),
        )
    }
}
