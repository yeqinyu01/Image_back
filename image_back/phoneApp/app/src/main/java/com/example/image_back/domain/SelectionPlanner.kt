package com.example.image_back.domain

/**
 * Pure N-07 selection logic.
 *
 * Candidates are only server-confirmed BLUE items in the current album. A
 * partial replica (0 < k < n) is still BLUE and is therefore included. Images
 * and videos each count as one. Ordering is the media creation key
 * (DATE_ADDED, fallback DATE_MODIFIED) ascending, then MediaStore id.
 */
object SelectionPlanner {
    fun plan(
        requestedCount: Int,
        items: Sequence<MediaItem>,
        statuses: Map<String, BackupStatus>,
        /** When supplied, candidates from any other album are ignored defensively. */
        albumName: String? = null,
    ): QuantityPlan {
        require(requestedCount > 0) { "requestedCount must be positive" }
        val candidates = items
            .filter { (albumName == null || it.albumName == albumName) && statuses[it.key]?.state == ServerBackupState.BLUE }
            .sortedWith(compareBy<MediaItem> { it.createdSortAtMs }.thenBy { it.mediaStoreId })
            .toList()
        return QuantityPlan(
            requestedCount = requestedCount,
            candidateCount = candidates.size,
            candidateImageCount = candidates.count { it.mediaKind == MediaKind.IMAGE },
            candidateVideoCount = candidates.count { it.mediaKind == MediaKind.VIDEO },
            chosen = candidates.take(requestedCount),
            allCandidates = candidates,
        )
    }

    /** Browsing order for the mixed media grid (FR-A02). */
    fun browseOrder(items: List<MediaItem>): List<MediaItem> =
        items.sortedWith(
            compareByDescending<MediaItem> { it.displaySortAtMs }.thenBy { it.mediaStoreId },
        )

    fun albums(items: List<MediaItem>): List<AlbumSummary> =
        items.groupBy { it.albumName }
            .map { (name, members) ->
                val sorted = browseOrder(members)
                AlbumSummary(
                    name = name,
                    cover = sorted.firstOrNull(),
                    mediaCount = members.size,
                    imageCount = members.count { it.mediaKind == MediaKind.IMAGE },
                    videoCount = members.count { it.mediaKind == MediaKind.VIDEO },
                    totalBytes = members.sumOf { it.sizeBytes },
                )
            }
            .sortedWith(compareBy<AlbumSummary> { it.name.lowercase() }.thenBy { it.name })
}
