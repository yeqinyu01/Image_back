package com.example.image_back.ui.online

import com.example.image_back.domain.MediaKind
import com.example.image_back.domain.OnlineMedia

/**
 * The online preview pages only through images, preserving the album's server
 * order. Video previews keep their own single-item layout.
 */
internal fun previewImagePages(media: List<OnlineMedia>): List<OnlineMedia> =
    media.filter { it.mediaKind == MediaKind.IMAGE }

/** Returns the page of [mediaId], or the first page if it is not in [pages]. */
internal fun previewPageFor(pages: List<OnlineMedia>, mediaId: String): Int =
    pages.indexOfFirst { it.mediaId == mediaId }.takeIf { it >= 0 } ?: 0
