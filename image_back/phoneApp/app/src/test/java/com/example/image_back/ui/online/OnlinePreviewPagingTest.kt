package com.example.image_back.ui.online

import com.example.image_back.domain.MediaKind
import com.example.image_back.domain.OnlineMedia
import org.junit.Assert.assertEquals
import org.junit.Test

class OnlinePreviewPagingTest {
    private fun media(id: String, kind: MediaKind) = OnlineMedia(
        mediaId = id,
        originalName = "$id.${if (kind == MediaKind.IMAGE) "jpg" else "mp4"}",
        mediaKind = kind,
        mimeType = if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4",
        sizeBytes = 42,
        sha256 = "a".repeat(64),
        dateAddedMs = null,
        durationMs = if (kind == MediaKind.VIDEO) 1_000 else null,
        thumbnailUrl = "http://server/thumb/$id",
        contentUrl = "http://server/content/$id",
    )

    @Test
    fun `preview pages keep only images in album order`() {
        val media = listOf(
            media("video-a", MediaKind.VIDEO),
            media("image-b", MediaKind.IMAGE),
            media("video-c", MediaKind.VIDEO),
            media("image-d", MediaKind.IMAGE),
        )
        assertEquals(listOf("image-b", "image-d"), previewImagePages(media).map { it.mediaId })
    }

    @Test
    fun `preview opens the tapped image and falls back safely`() {
        val pages = listOf(media("image-a", MediaKind.IMAGE), media("image-b", MediaKind.IMAGE))
        assertEquals(1, previewPageFor(pages, "image-b"))
        assertEquals(0, previewPageFor(pages, "not-loaded"))
        assertEquals(0, previewPageFor(emptyList(), "image-a"))
    }
}
