package com.example.image_back.domain

import com.example.image_back.data.local.RestoreItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreProgressTest {
    private fun item(
        ordinal: Int,
        state: RestoreItemState,
        size: Long = 100,
        received: Long = 0,
    ) = RestoreItemEntity(
        taskId = "task",
        ordinal = ordinal,
        mediaId = "m$ordinal",
        originalName = "f$ordinal",
        mediaKind = if (ordinal % 2 == 0) "image" else "video",
        mimeType = "application/octet-stream",
        sizeBytes = size,
        sha256 = "a".repeat(64),
        state = state.name,
        receivedBytes = received,
    )

    @Test
    fun `progress distinguishes saved already failed cancelled and pending bytes`() {
        val progress = restoreProgress(
            listOf(
                item(0, RestoreItemState.SAVED, received = 100),
                item(1, RestoreItemState.ALREADY_EXISTS, received = 100),
                item(2, RestoreItemState.FAILED, received = 40),
                item(3, RestoreItemState.CONFLICT, received = 100),
                item(4, RestoreItemState.CANCELLED),
                item(5, RestoreItemState.PENDING, received = 30),
                item(6, RestoreItemState.RUNNING, received = 200),
            ),
        )
        assertEquals(7, progress.total)
        assertEquals(1, progress.saved)
        assertEquals(1, progress.alreadyExists)
        assertEquals(2, progress.failed)
        assertEquals(1, progress.cancelled)
        assertEquals(2, progress.pending)
        assertEquals(470, progress.processedBytes)
        assertEquals(700, progress.totalBytes)
        assertEquals(67, progress.percent)
        assertEquals(5, progress.finished)
        assertEquals(2, progress.retryable)
        assertTrue(progress.active)
    }

    @Test
    fun `completed manifest is one hundred percent and empty is safe`() {
        val complete = restoreProgress(
            listOf(item(0, RestoreItemState.SAVED), item(1, RestoreItemState.ALREADY_EXISTS)),
        )
        assertEquals(100, complete.percent)
        assertEquals(200, complete.processedBytes)
        assertEquals(0, complete.pending)
        assertFalse(complete.active)
        val empty = restoreProgress(emptyList())
        assertEquals(0, empty.total)
        assertEquals(0, empty.percent)
        assertFalse(empty.active)
    }
}
