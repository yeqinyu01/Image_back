package com.example.image_back.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreSpaceTest {
    private fun media(id: String, size: Long) = OnlineMedia(
        mediaId = id,
        originalName = "$id.jpg",
        mediaKind = MediaKind.IMAGE,
        mimeType = "image/jpeg",
        sizeBytes = size,
        sha256 = "a".repeat(64),
        dateAddedMs = null,
        durationMs = null,
        thumbnailUrl = "http://server/thumb/$id",
        contentUrl = "http://server/content/$id",
    )

    @Test
    fun `restore requires all final bytes plus one largest temporary copy`() {
        val request = OnlineSaveRequest("a", "Camera", OnlineSaveOrigin.ALBUM, listOf(media("a", 100), media("b", 300)))
        assertEquals(700, restoreSpaceRequirement(request))
        assertTrue(hasEnoughRestoreSpace(700, request))
        assertFalse(hasEnoughRestoreSpace(699, request))
    }

    @Test
    fun `single save conservatively counts staging and gallery copy`() {
        val request = OnlineSaveRequest("a", "Camera", OnlineSaveOrigin.SINGLE, listOf(media("a", 42)))
        assertEquals(84, restoreSpaceRequirement(request))
        assertFalse(hasEnoughRestoreSpace(83, request))
        assertEquals(0, restoreSpaceRequirement(request.copy(items = emptyList())))
    }
}
