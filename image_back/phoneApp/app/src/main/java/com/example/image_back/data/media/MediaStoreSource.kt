package com.example.image_back.data.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.example.image_back.domain.MediaItem
import com.example.image_back.domain.MediaKind
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads only MediaStore images/videos that the current grant makes visible.
 * It never walks arbitrary directories and never writes to MediaStore.
 */
class MediaStoreSource(private val context: Context) {
    private val resolver: ContentResolver get() = context.contentResolver

    suspend fun loadReadableMedia(): List<MediaItem> = withContext(Dispatchers.IO) {
        val result = ArrayList<MediaItem>()
        try {
            result += queryImages()
        } catch (_: SecurityException) {
            // The image permission may not be granted (or was revoked).
        }
        try {
            result += queryVideos()
        } catch (_: SecurityException) {
            // The video permission may not be granted (or was revoked).
        }
        result
    }

    suspend fun findById(id: Long, kind: MediaKind): MediaItem? = withContext(Dispatchers.IO) {
        try {
            when (kind) {
                MediaKind.IMAGE -> queryImages(selection = "${MediaStore.MediaColumns._ID} = ?", args = arrayOf(id.toString()))
                MediaKind.VIDEO -> queryVideos(selection = "${MediaStore.MediaColumns._ID} = ?", args = arrayOf(id.toString()))
            }.firstOrNull()
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    fun contentUri(mediaStoreId: Long, kind: MediaKind): Uri {
        val collection = when (kind) {
            MediaKind.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            MediaKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        return ContentUris.withAppendedId(collection, mediaStoreId)
    }

    private fun queryImages(
        selection: String? = null,
        args: Array<String>? = null,
    ): List<MediaItem> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.Images.ImageColumns.DATE_TAKEN,
            MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME,
        )
        val out = ArrayList<MediaItem>()
        resolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            "${MediaStore.MediaColumns.DATE_ADDED} DESC",
        )?.use { cursor ->
            val colId = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val colName = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val colMime = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val colSize = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val colAdded = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val colModified = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val colTaken = cursor.getColumnIndexOrThrow(MediaStore.Images.ImageColumns.DATE_TAKEN)
            val colBucket = cursor.getColumnIndexOrThrow(MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(colId)
                val name = cursor.getString(colName)?.takeIf { it.isNotBlank() } ?: continue
                val bucket = cursor.getString(colBucket)?.takeIf { it.isNotBlank() } ?: continue
                val modified = cursor.getLong(colModified).positiveSecondsToMs()
                out += MediaItem(
                    mediaStoreId = id,
                    albumName = bucket,
                    originalName = name,
                    mediaKind = MediaKind.IMAGE,
                    mimeType = cursor.getString(colMime)?.takeIf { it.isNotBlank() } ?: "image/*",
                    sizeBytes = cursor.getLong(colSize).coerceAtLeast(0),
                    dateAddedMs = cursor.getLong(colAdded).positiveSecondsToMsOrNull(),
                    dateModifiedMs = modified,
                    dateTakenMs = cursor.getLong(colTaken).positiveMillisOrNull()?.let(::normalizeMillis),
                    durationMs = 0,
                )
            }
        }
        return out
    }

    private fun queryVideos(
        selection: String? = null,
        args: Array<String>? = null,
    ): List<MediaItem> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.Video.VideoColumns.DATE_TAKEN,
            MediaStore.Video.VideoColumns.BUCKET_DISPLAY_NAME,
            MediaStore.Video.VideoColumns.DURATION,
        )
        val out = ArrayList<MediaItem>()
        resolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            "${MediaStore.MediaColumns.DATE_ADDED} DESC",
        )?.use { cursor ->
            val colId = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val colName = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val colMime = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val colSize = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val colAdded = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val colModified = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val colTaken = cursor.getColumnIndexOrThrow(MediaStore.Video.VideoColumns.DATE_TAKEN)
            val colBucket = cursor.getColumnIndexOrThrow(MediaStore.Video.VideoColumns.BUCKET_DISPLAY_NAME)
            val colDuration = cursor.getColumnIndexOrThrow(MediaStore.Video.VideoColumns.DURATION)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(colId)
                val name = cursor.getString(colName)?.takeIf { it.isNotBlank() } ?: continue
                val bucket = cursor.getString(colBucket)?.takeIf { it.isNotBlank() } ?: continue
                val modified = cursor.getLong(colModified).positiveSecondsToMs()
                out += MediaItem(
                    mediaStoreId = id,
                    albumName = bucket,
                    originalName = name,
                    mediaKind = MediaKind.VIDEO,
                    mimeType = cursor.getString(colMime)?.takeIf { it.isNotBlank() } ?: "video/*",
                    sizeBytes = cursor.getLong(colSize).coerceAtLeast(0),
                    dateAddedMs = cursor.getLong(colAdded).positiveSecondsToMsOrNull(),
                    dateModifiedMs = modified,
                    dateTakenMs = cursor.getLong(colTaken).positiveMillisOrNull()?.let(::normalizeMillis),
                    durationMs = cursor.getLong(colDuration).coerceAtLeast(0),
                )
            }
        }
        return out
    }

    /** DATE_ADDED / DATE_MODIFIED are seconds; DATE_TAKEN is milliseconds. */
    private fun Long.positiveSecondsToMsOrNull(): Long? =
        if (this > 0) this * 1000L else null

    private fun Long.positiveSecondsToMs(): Long =
        if (this > 0) this * 1000L else 0L

    private fun Long.positiveMillisOrNull(): Long? = if (this > 0) this else null

    /** Some vendor MediaStore rows use seconds for DATE_TAKEN. Normalise very small values. */
    private fun normalizeMillis(value: Long): Long =
        if (value in 1..99_999_999_999L) value * 1000L else value
}

class MediaUnreadableException(message: String, cause: Throwable? = null) : IOException(message, cause)
