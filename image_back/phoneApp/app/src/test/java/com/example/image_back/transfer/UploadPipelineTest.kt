package com.example.image_back.transfer

import com.example.image_back.data.local.PendingItemEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class UploadPipelineTest {
    private fun item(
        ordinal: Int,
        action: String? = "upload",
        state: String? = "WAITING_UPLOAD",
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
    fun `an accepted upload must resolve before the next queued item starts`() {
        val afterFirstUpload = listOf(
            item(0, uploadState = "COMPLETED"),
            item(1),
            item(2),
        )
        assertEquals(UploadStep.AwaitResolution(0), nextUploadStep(afterFirstUpload))

        // A stale server snapshot still says WAITING_UPLOAD: do not upload item 1 yet.
        assertEquals(
            UploadStep.AwaitResolution(0),
            nextUploadStep(listOf(item(0, uploadState = "COMPLETED"), item(1))),
        )
        // Only after the first item is DONE may the next queued item be chosen.
        assertEquals(
            UploadStep.Upload(1),
            nextUploadStep(listOf(item(0, state = "DONE", uploadState = "COMPLETED"), item(1))),
        )
    }

    @Test
    fun `failed upload does not block the next queued item and no more upload returns none`() {
        assertEquals(
            UploadStep.Upload(1),
            nextUploadStep(listOf(item(0, uploadState = "FAILED"), item(1))),
        )
        assertEquals(
            UploadStep.None,
            nextUploadStep(listOf(item(0, state = "DONE", uploadState = "COMPLETED"), item(1, state = "DOUBTFUL", uploadState = "COMPLETED"))),
        )
    }
}
