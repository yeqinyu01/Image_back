package com.example.image_back.data.remote

import com.example.image_back.domain.ApiProfile
import com.example.image_back.domain.MediaKind
import com.example.image_back.domain.OnlineAlbum
import com.example.image_back.domain.OnlineMedia

private val digestPattern = Regex("^[0-9a-f]{64}$")

private fun invalidLibraryResponse(detail: String): Nothing =
    throw ApiException("INVALID_RESPONSE", 200, "在线图库响应无法识别：$detail", false)

fun OnlineAlbumDto.toDomain(api: ApiClient, profile: ApiProfile): OnlineAlbum {
    if (albumId.isBlank() || name.isBlank()) invalidLibraryResponse("图集标识或名称为空")
    if (availableCount <= 0) invalidLibraryResponse("图集可查看数量必须大于 0")
    if (imageCount < 0 || videoCount < 0 || imageCount + videoCount != availableCount) {
        invalidLibraryResponse("图集图片／视频数量不一致")
    }
    if (totalBytes <= 0) invalidLibraryResponse("图集大小必须大于 0")
    return OnlineAlbum(
        albumId = albumId,
        name = name,
        availableCount = availableCount,
        imageCount = imageCount,
        videoCount = videoCount,
        totalBytes = totalBytes,
        coverMediaId = coverMediaId,
        coverThumbnailUrl = coverMediaId?.let { api.onlineThumbnailUrl(profile, it) },
    )
}

fun OnlineMediaDto.toDomain(api: ApiClient, profile: ApiProfile): OnlineMedia {
    if (mediaId.isBlank() || originalName.isBlank() || mimeType.isBlank()) {
        invalidLibraryResponse("媒体标识、名称或格式为空")
    }
    if (sizeBytes <= 0) invalidLibraryResponse("媒体大小必须大于 0")
    if (!digestPattern.matches(sha256)) invalidLibraryResponse("媒体摘要格式不正确")
    val kind = when (mediaKind.lowercase()) {
        "image" -> MediaKind.IMAGE
        "video" -> MediaKind.VIDEO
        else -> invalidLibraryResponse("未知媒体类型")
    }
    return OnlineMedia(
        mediaId = mediaId,
        originalName = originalName,
        mediaKind = kind,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        sha256 = sha256,
        dateAddedMs = dateAdded?.takeIf { it > 0 },
        durationMs = durationMs?.takeIf { it > 0 },
        thumbnailUrl = api.onlineThumbnailUrl(profile, mediaId),
        contentUrl = api.onlineContentUrl(profile, mediaId),
    )
}
