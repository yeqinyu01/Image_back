package com.example.image_back.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionPlannerTest {
    private fun media(
        id: Long,
        album: String = "Camera",
        added: Long? = 1_000L,
        modified: Long = 9_000L,
        taken: Long? = null,
        kind: MediaKind = MediaKind.IMAGE,
        size: Long = 1_000L,
    ) = MediaItem(
        mediaStoreId = id,
        albumName = album,
        originalName = "IMG_$id." + if (kind == MediaKind.VIDEO) "mp4" else "jpg",
        mediaKind = kind,
        mimeType = if (kind == MediaKind.VIDEO) "video/mp4" else "image/jpeg",
        sizeBytes = size,
        dateAddedMs = added,
        dateModifiedMs = modified,
        dateTakenMs = taken,
        durationMs = if (kind == MediaKind.VIDEO) 5_000L else 0L,
    )

    private fun status(
        state: ServerBackupState,
        verified: Int = 0,
        enabled: Int = 3,
    ) = BackupStatus(
        state = state,
        verifiedCount = verified,
        enabledCount = enabled,
        lastConfirmedAt = 500L,
        conflict = false,
    )

    @Test
    fun `only server confirmed blue items in this album are candidates`() {
        val items = listOf(
            media(1, added = 1_000L),
            media(2, added = 500L, kind = MediaKind.VIDEO),
            media(3, added = 1_000L),
            media(4, added = 2_000L, kind = MediaKind.VIDEO),
            media(5, added = 3_000L, kind = MediaKind.VIDEO),
            media(6, added = 500L),
            media(7, added = 2_000L),
            media(8, added = null, modified = 4_000L),
            media(99, album = "Screenshots", added = 1L),
        )
        val statuses = mapOf(
            items[0].key to status(ServerBackupState.BLUE),
            items[1].key to status(ServerBackupState.BLUE),
            items[2].key to status(ServerBackupState.BLUE, verified = 1),
            items[3].key to status(ServerBackupState.GREEN, verified = 3),
            items[4].key to status(ServerBackupState.BLUE, verified = 2),
            items[5].key to status(ServerBackupState.UNAVAILABLE, enabled = 0),
            items[6].key to status(ServerBackupState.UNKNOWN),
            items[7].key to status(ServerBackupState.BLUE),
            items[8].key to status(ServerBackupState.BLUE),
        )

        val plan = SelectionPlanner.plan(3, items.asSequence(), statuses, "Camera")

        // earliest DATE_ADDED first; equal time ties by _ID; fallback uses modified.
        assertEquals(listOf(2L, 1L, 3L), plan.chosen.map { it.mediaStoreId })
        assertEquals(5, plan.candidateCount)
        assertEquals(3, plan.candidateImageCount)
        assertEquals(2, plan.candidateVideoCount)
        assertEquals(listOf(2L, 1L, 3L, 5L, 8L), plan.allCandidates.map { it.mediaStoreId })
        assertFalse(plan.requestedMoreThanAvailable)
    }

    @Test
    fun `partial success remains blue and is chosen without dropping videos`() {
        val partial = media(10, added = 10L, kind = MediaKind.VIDEO, size = 50_000L)
        val statuses = mapOf(partial.key to status(ServerBackupState.BLUE, verified = 2, enabled = 3))
        val plan = SelectionPlanner.plan(1, sequenceOf(partial), statuses, "Camera")
        assertEquals(listOf(10L), plan.chosen.map { it.mediaStoreId })
        assertEquals(1, plan.candidateCount)
        assertEquals(1, plan.candidateVideoCount)
        assertEquals(50_000L, plan.totalBytes)
    }

    @Test
    fun `n greater than available chooses every blue candidate and no others`() {
        val items = listOf(
            media(1, added = 100L),
            media(2, added = 200L, kind = MediaKind.VIDEO),
            media(3, added = 300L),
        )
        val statuses = mapOf(
            items[0].key to status(ServerBackupState.BLUE),
            items[1].key to status(ServerBackupState.BLUE),
            items[2].key to status(ServerBackupState.GREEN, verified = 3),
        )
        val plan = SelectionPlanner.plan(99, items.asSequence(), statuses, "Camera")
        assertTrue(plan.requestedMoreThanAvailable)
        assertEquals(2, plan.candidateCount)
        assertEquals(listOf(1L, 2L), plan.chosen.map { it.mediaStoreId })
        assertEquals(2, plan.chosen.size)
    }

    @Test
    fun `zero blue candidates yields an empty plan and no task`() {
        val green = media(1)
        val statuses = mapOf(green.key to status(ServerBackupState.GREEN, verified = 3))
        val plan = SelectionPlanner.plan(5, sequenceOf(green), statuses, "Camera")
        assertEquals(0, plan.candidateCount)
        assertTrue(plan.chosen.isEmpty())
        assertTrue(plan.allCandidates.isEmpty())
    }

    @Test
    fun `non positive counts are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            SelectionPlanner.plan(0, emptySequence(), emptyMap(), "Camera")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SelectionPlanner.plan(-2, emptySequence(), emptyMap(), "Camera")
        }
    }

    @Test
    fun `same album and display name are independent by media kind and fingerprint`() {
        // Selection uses MediaStore id in its key, so an image and a video with
        // coincident ids from separate MediaStore providers cannot collide.
        val image = media(7, kind = MediaKind.IMAGE)
        val video = media(7, kind = MediaKind.VIDEO)
        assertTrue(image.key != video.key)
    }

    @Test
    fun `browse order uses capture time then added then modified descending`() {
        val a = media(1, added = 1_000L, modified = 100L, taken = 5_000L)
        val b = media(2, added = 4_000L, modified = 100L, taken = null)
        val c = media(3, added = null, modified = 3_000L, taken = null)
        val d = media(4, added = 9_000L, modified = 100L, taken = 1_000L)
        val ordered = SelectionPlanner.browseOrder(listOf(a, b, c, d))
        assertEquals(listOf(1L, 2L, 3L, 4L), ordered.map { it.mediaStoreId })
    }

    @Test
    fun `albums group mixed types with correct counts and cover`() {
        val a = media(1, added = 10L, kind = MediaKind.IMAGE, size = 100L)
        val b = media(2, added = 20L, kind = MediaKind.VIDEO, size = 200L)
        val c = media(3, album = "Screenshots", added = 30L, kind = MediaKind.IMAGE, size = 300L)
        val albums = SelectionPlanner.albums(listOf(a, b, c))
        assertEquals(2, albums.size)
        assertEquals("Camera", albums[0].name)
        assertEquals("Screenshots", albums[1].name)
        assertEquals(2, albums[0].mediaCount)
        assertEquals(1, albums[0].imageCount)
        assertEquals(1, albums[0].videoCount)
        assertEquals(300L, albums[0].totalBytes)
        assertEquals(2L, albums[0].cover?.mediaStoreId)
    }
}
