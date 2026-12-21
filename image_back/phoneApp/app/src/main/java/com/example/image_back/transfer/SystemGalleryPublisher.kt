package com.example.image_back.transfer

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.core.net.toUri
import com.example.image_back.data.local.RestoreItemEntity
import com.example.image_back.domain.MediaKind
import com.example.image_back.domain.albumIdentityKey
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

sealed interface RestorePublishOutcome {
    data class Saved(val uri: String, val mediaStoreId: Long?) : RestorePublishOutcome
    data class AlreadyExists(val uri: String, val mediaStoreId: Long?) : RestorePublishOutcome
    data class Conflict(val reason: String) : RestorePublishOutcome
}

/** An expected per-item failure that is shown to the user without a stack trace. */
class RestorePublishException(
    val code: String,
    override val message: String,
    val retryable: Boolean = false,
) : Exception(message)

/**
 * Publishes an already fully downloaded and verified temporary file into the
 * system gallery. Android 10+ uses a pending MediaStore row, invisible to other
 * apps until its copied bytes pass the same size/SHA-256 check. Older Android
 * versions use a hidden same-directory temporary file and a no-clobber hard
 * link (with a checked rename fallback for filesystems without hard links).
 */
class SystemGalleryPublisher(context: Context) {
    private val resolver = context.applicationContext.contentResolver
    private val appContext = context.applicationContext

    suspend fun publish(
        tempFile: File,
        item: RestoreItemEntity,
        albumName: String,
        onPendingUri: suspend (String?) -> Unit,
    ): RestorePublishOutcome {
        validateNames(albumName, item.originalName)
        val kind = MediaKind.fromWire(item.mediaKind)
        val existing = findExisting(kind, albumName, item.originalName, item.sizeBytes, item.sha256)
        if (existing != null) return existing
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishScoped(tempFile, item, kind, albumName, onPendingUri)
        } else {
            publishLegacy(tempFile, item, kind, albumName, onPendingUri)
        }
    }

    /** Delete only a pending row this app created and persisted for its restore task. */
    fun discardPending(uriText: String?) {
        if (uriText.isNullOrBlank()) return
        val uri = runCatching { uriText.toUri() }.getOrNull() ?: return
        if (uri.scheme == "file") {
            val file = runCatching { File(uri.path ?: return) }.getOrNull() ?: return
            if (file.name.startsWith(".imageback-") && file.name.endsWith(".part")) file.delete()
            return
        }
        if (uri.authority != MediaStore.AUTHORITY) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val stillPending = runCatching {
                resolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns.IS_PENDING),
                    null,
                    null,
                    null,
                )?.use { c -> c.moveToFirst() && c.getInt(0) == 1 } ?: false
            }.getOrDefault(false)
            // If the process died after clearing IS_PENDING but before persisting
            // SAVED, this is already a legitimate gallery file. Keep it; the
            // idempotent publish path will recognise it by size and digest.
            if (!stillPending) return
        }
        runCatching { resolver.delete(uri, null, null) }
    }

    private suspend fun publishScoped(
        tempFile: File,
        item: RestoreItemEntity,
        kind: MediaKind,
        albumName: String,
        onPendingUri: suspend (String?) -> Unit,
    ): RestorePublishOutcome {
        val collection = collection(kind)
        val relative = findExistingRelativeDirectory(kind, albumName)
            ?: (standardDirectory(kind) + "/" + albumName + "/")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.originalName)
            put(MediaStore.MediaColumns.MIME_TYPE, item.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(collection, values)
        } catch (e: SecurityException) {
            throw RestorePublishException("WRITE_PERMISSION", "系统图集不接受写入，请检查存储权限后重试")
        } catch (e: Exception) {
            throw RestorePublishException("GALLERY_WRITE_FAILED", "无法在手机系统图集中建立保存项")
        } ?: throw RestorePublishException("GALLERY_WRITE_FAILED", "系统图集没有返回保存位置")

        onPendingUri(uri.toString())
        try {
            val copied = tempFile.inputStream().use { input ->
                (resolver.openOutputStream(uri, "w")
                    ?: throw IOException("无法打开待发布的系统媒体")).use { output ->
                    copyAndDigest(input, output)
                }
            }
            if (copied.bytes != item.sizeBytes || copied.sha256 != item.sha256) {
                throw RestorePublishException(
                    "COPY_VERIFY_FAILED",
                    "写入系统图集时大小或摘要发生变化，未发布该文件",
                    retryable = true,
                )
            }
            val release = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            val updated = resolver.update(uri, release, null, null)
            if (updated != 1) throw IOException("无法发布系统媒体")
            val row = queryById(kind, uri)
            if (row == null || row.displayName != item.originalName || row.size != item.sizeBytes) {
                runCatching { resolver.delete(uri, null, null) }
                onPendingUri(null)
                return RestorePublishOutcome.Conflict("系统图集已有同名项目或调整了文件名，未覆盖原文件")
            }
            return RestorePublishOutcome.Saved(uri.toString(), row.id)
        } catch (e: RestorePublishException) {
            runCatching { resolver.delete(uri, null, null) }
            onPendingUri(null)
            throw e
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            onPendingUri(null)
            throw RestorePublishException(
                "GALLERY_COPY_FAILED",
                "系统图集复制或发布未完成，未留下可见残片",
                retryable = true,
            )
        }
    }

    private suspend fun publishLegacy(
        tempFile: File,
        item: RestoreItemEntity,
        kind: MediaKind,
        albumName: String,
        onPendingUri: suspend (String?) -> Unit,
    ): RestorePublishOutcome {
        val targetDir = findLegacyDirectory(kind, albumName)
            ?: File(Environment.getExternalStoragePublicDirectory(standardDirectory(kind)), albumName)
        if (!targetDir.exists() && !targetDir.mkdirs() && !targetDir.isDirectory) {
            throw RestorePublishException("GALLERY_WRITE_FAILED", "无法建立对应的系统图集文件夹")
        }
        val finalFile = File(targetDir, item.originalName)
        // Re-check immediately before placing bytes, since MediaStore may have
        // changed since the earlier query.
        existingLocalFile(finalFile, item)?.let { return it }
        val hidden = File(targetDir, ".imageback-" + UUID.randomUUID() + ".part")
        onPendingUri(Uri.fromFile(hidden).toString())
        try {
            val copied = tempFile.inputStream().use { input ->
                FileOutputStream(hidden).use { out ->
                    val copied = copyAndDigest(input, out)
                    out.flush()
                    out.fd.sync()
                    copied
                }
            }
            if (copied.bytes != item.sizeBytes || copied.sha256 != item.sha256) {
                throw RestorePublishException(
                    "COPY_VERIFY_FAILED",
                    "写入系统图集时大小或摘要发生变化，未发布该文件",
                    retryable = true,
                )
            }
        } catch (e: RestorePublishException) {
            hidden.delete()
            onPendingUri(null)
            throw e
        } catch (e: Exception) {
            hidden.delete()
            onPendingUri(null)
            throw RestorePublishException("GALLERY_COPY_FAILED", "无法复制到系统图集，未发布该文件", true)
        }
        try {
            placeNoClobber(hidden, finalFile)
        } catch (e: RestorePublishException) {
            hidden.delete()
            onPendingUri(null)
            throw e
        }
        hidden.delete()
        onPendingUri(null)
        MediaScannerConnection.scanFile(appContext, arrayOf(finalFile.absolutePath), arrayOf(item.mimeType), null)
        return RestorePublishOutcome.Saved(Uri.fromFile(finalFile).toString(), null)
    }

    private fun placeNoClobber(hidden: File, finalFile: File) {
        try {
            // link(2) fails with EEXIST instead of replacing a file.
            Os.link(hidden.absolutePath, finalFile.absolutePath)
            return
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.EEXIST) {
                throw conflict()
        }
        } catch (_: Throwable) {
            // Fall through to the checked rename path for filesystems that do
            // not permit hard links (e.g. some removable-media FUSE mounts).
        }
        if (finalFile.exists()) throw conflict()
        if (!hidden.renameTo(finalFile)) {
            if (finalFile.exists()) throw conflict()
            throw RestorePublishException("GALLERY_WRITE_FAILED", "系统图集拒绝保存该文件", true)
        }
    }

    private fun conflict(): RestorePublishException =
        RestorePublishException("LOCAL_NAME_CONFLICT", "手机该图集中已有同名项目，未覆盖原文件")

    private fun copyAndDigest(input: InputStream, output: OutputStream): Copied {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            output.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            count += read
            }
        output.flush()
        return Copied(count, digest.digest().joinToString("") { "%02x".format(it) })
    }

    private fun existingLocalFile(file: File, item: RestoreItemEntity): RestorePublishOutcome? {
        if (!file.exists()) return null
        return try {
            if (file.length() != item.sizeBytes) {
                RestorePublishOutcome.Conflict("手机该图集中已有同名但内容不同的文件，未覆盖")
            } else {
                val digest = digestOf(file.inputStream())
                if (digest == item.sha256) {
                    RestorePublishOutcome.AlreadyExists(Uri.fromFile(file).toString(), null)
                } else {
                    RestorePublishOutcome.Conflict("手机该图集中已有同名但内容不同的文件，未覆盖")
                }
            }
        } catch (_: Exception) {
            RestorePublishOutcome.Conflict("手机该图集中已有同名项目，无法确认内容，未覆盖")
        }
    }

    private fun findExisting(
        kind: MediaKind,
        albumName: String,
        originalName: String,
        sizeBytes: Long,
        sha256: String,
    ): RestorePublishOutcome? {
        val key = albumIdentityKey(albumName)
        val candidates = ArrayList<ExistingRow>()
        for (candidateKind in listOf(kind, if (kind == MediaKind.IMAGE) MediaKind.VIDEO else MediaKind.IMAGE)) {
            candidates += queryNamedRows(candidateKind, originalName)
        }
        val sameAlbum = candidates.filter { row ->
            row.bucket?.let { albumIdentityKey(it) == key } == true ||
                (!row.bucket.isNullOrBlank() && albumIdentityKey(row.bucket) == key)
        }
        for (row in sameAlbum) {
            if (row.size != sizeBytes) {
                return RestorePublishOutcome.Conflict("手机该图集中已有同名但内容不同的文件，未覆盖")
            }
            val digest = try {
                digestOf(resolver.openInputStream(row.uri) ?: return RestorePublishOutcome.Conflict(
                    "手机该图集中已有同名项目，无法确认内容，未覆盖",
                ))
            } catch (_: Exception) {
                return RestorePublishOutcome.Conflict("手机该图集中已有同名项目，无法确认内容，未覆盖")
            }
            return if (digest == sha256) {
                RestorePublishOutcome.AlreadyExists(row.uri.toString(), row.id)
            } else {
                RestorePublishOutcome.Conflict("手机该图集中已有同名但内容不同的文件，未覆盖")
            }
        }
        return null
    }

    private fun queryNamedRows(kind: MediaKind, originalName: String): List<ExistingRow> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        )
        val rows = ArrayList<ExistingRow>()
        resolver.query(
            collection(kind),
            projection,
            MediaStore.MediaColumns.DISPLAY_NAME + " = ?",
            arrayOf(originalName),
            null,
        )?.use { c ->
            val id = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val name = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val size = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val bucket = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            while (c.moveToNext()) {
                rows += ExistingRow(
                    id = c.getLong(id),
                    uri = ContentUris.withAppendedId(collection(kind), c.getLong(id)),
                    displayName = c.getString(name),
                    size = c.getLong(size),
                    bucket = c.getString(bucket),
                )
            }
        }
        return rows
    }

    private fun findExistingRelativeDirectory(kind: MediaKind, albumName: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val key = albumIdentityKey(albumName)
        val projection = arrayOf(
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
        )
        val found = ArrayList<Pair<String, String>>()
        resolver.query(collection(kind), projection, null, null, null)?.use { c ->
            val bucket = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            val relative = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            while (c.moveToNext()) {
                val name = c.getString(bucket) ?: continue
                val path = c.getString(relative)?.takeIf { it.isNotBlank() } ?: continue
                if (albumIdentityKey(name) == key) found += name to path
            }
        }
        val chosen = found.distinctBy { it.second }
            .sortedWith(compareByDescending<Pair<String, String>> { it.first == albumName }.thenBy { it.second })
            .firstOrNull()?.second
        return chosen
    }

    private fun findLegacyDirectory(kind: MediaKind, albumName: String): File? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return null
        val root = Environment.getExternalStoragePublicDirectory(standardDirectory(kind))
        val key = albumIdentityKey(albumName)
        val candidates = root.listFiles()?.filter {
            it.isDirectory && albumIdentityKey(it.name) == key
        }?.sortedWith(compareByDescending<File> { it.name == albumName }.thenBy { it.name }) ?: emptyList()
        return candidates.firstOrNull()
    }

    private fun queryById(kind: MediaKind, uri: Uri): ExistingRow? {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        )
        resolver.query(uri, projection, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val id = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val name = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val size = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val bucket = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                return ExistingRow(
                    id = c.getLong(id),
                    uri = uri,
                    displayName = c.getString(name),
                    size = c.getLong(size),
                    bucket = c.getString(bucket),
                )
            }
        }
        return null
    }

    private fun digestOf(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        input.use { stream ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun collection(kind: MediaKind): Uri =
        if (kind == MediaKind.IMAGE) MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Video.Media.EXTERNAL_CONTENT_URI

    private fun standardDirectory(kind: MediaKind): String =
        if (kind == MediaKind.IMAGE) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES

    private fun validateNames(albumName: String, originalName: String) {
        fun invalid(value: String) = value.isBlank() || value == "." || value == ".." ||
            value.any { it == '/' || it == '\\' || it == '\u0000' }
        if (invalid(albumName)) {
            throw RestorePublishException("INVALID_ALBUM_NAME", "服务端图集名不能用作手机图集文件夹，未保存")
        }
        if (invalid(originalName)) {
            throw RestorePublishException("INVALID_FILE_NAME", "服务端原文件名不能用于手机系统图集，未保存")
        }
    }

    private data class ExistingRow(
        val id: Long,
        val uri: Uri,
        val displayName: String?,
        val size: Long,
        val bucket: String?,
    )

    private data class Copied(val bytes: Long, val sha256: String)
}
