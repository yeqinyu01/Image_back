package com.example.image_back.ui.components

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.content.ContentUris
import coil3.ImageLoader
import coil3.request.crossfade
import coil3.video.VideoFrameDecoder
import com.example.image_back.domain.MediaItem
import com.example.image_back.domain.MediaKind

fun buildMediaImageLoader(context: Context): ImageLoader =
    ImageLoader.Builder(context.applicationContext)
        .components { add(VideoFrameDecoder.Factory()) }
        .crossfade(true)
        .build()

fun ImageLoader.mediaUri(item: MediaItem): Uri = contentUri(item.mediaStoreId, item.mediaKind)

fun contentUri(mediaStoreId: Long, kind: MediaKind): Uri = ContentUris.withAppendedId(
    if (kind == MediaKind.IMAGE) MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    else MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
    mediaStoreId,
)
