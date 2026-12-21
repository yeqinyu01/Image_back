package com.example.image_back.domain

/** An online album contains only currently readable, verified server copies. */
data class OnlineAlbum(
    val albumId: String,
    val name: String,
    val availableCount: Int,
    val imageCount: Int,
    val videoCount: Int,
    val totalBytes: Long,
    val coverMediaId: String?,
    val coverThumbnailUrl: String?,
) {
    val identityKey: String get() = albumIdentityKey(name)
}

/**
 * Metadata for one online media item. [sha256] comes from the server's
 * verified record and is used only to verify a user-requested local restore.
 */
data class OnlineMedia(
    val mediaId: String,
    val originalName: String,
    val mediaKind: MediaKind,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val dateAddedMs: Long?,
    val durationMs: Long?,
    val thumbnailUrl: String,
    val contentUrl: String,
)

enum class OnlineSaveOrigin { SINGLE, ALBUM }

/** The immutable manifest confirmed by the user before a restore starts. */
data class OnlineSaveRequest(
    val albumId: String,
    val albumName: String,
    val origin: OnlineSaveOrigin,
    val items: List<OnlineMedia>,
) {
    val totalBytes: Long get() = items.sumOf { it.sizeBytes }
    val imageCount: Int get() = items.count { it.mediaKind == MediaKind.IMAGE }
    val videoCount: Int get() = items.count { it.mediaKind == MediaKind.VIDEO }
}

enum class OnlineFailureKind { AUTH, NETWORK, INCOMPATIBLE, UNAVAILABLE, SERVER, OTHER }

data class OnlineFailure(
    val kind: OnlineFailureKind,
    val message: String,
    val retryable: Boolean = true,
)
