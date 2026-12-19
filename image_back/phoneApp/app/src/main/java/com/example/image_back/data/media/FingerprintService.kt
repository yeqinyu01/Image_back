package com.example.image_back.data.media

import android.content.Context
import com.example.image_back.data.local.FingerprintDao
import com.example.image_back.data.local.FingerprintEntity
import com.example.image_back.domain.FingerprintedMedia
import com.example.image_back.domain.MediaItem
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Computes SHA-256 and the exact byte count in one streaming pass. The cache
 * key is (MediaStore id, DATE_MODIFIED, metadata size); changing any of them
 * invalidates the cached fingerprint. The original file is opened read-only.
 */
class FingerprintService(
    private val context: Context,
    private val dao: FingerprintDao,
    private val source: MediaStoreSource,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun cachedFor(items: List<MediaItem>): Map<String, FingerprintedMedia> {
        if (items.isEmpty()) return emptyMap()
        val entities = dao.getAll()
        val byKey = HashMap<Triple<Long, Long, Long>, FingerprintEntity>(entities.size)
        entities.forEach { byKey[Triple(it.mediaStoreId, it.dateModifiedMs, it.sizeBytes)] = it }
        val result = HashMap<String, FingerprintedMedia>()
        for (item in items) {
            val cached = byKey[Triple(item.mediaStoreId, item.dateModifiedMs, item.sizeBytes)] ?: continue
            if (cached.byteCount <= 0) continue
            result[item.key] = FingerprintedMedia(item, cached.sha256, cached.byteCount)
        }
        return result
    }

    suspend fun ensure(items: List<MediaItem>): List<FingerprintedMedia> {
        val cached = cachedFor(items)
        return items.map { item -> cached[item.key] ?: compute(item) }
    }

    suspend fun compute(item: MediaItem): FingerprintedMedia = withContext(Dispatchers.IO) {
        val uri = source.contentUri(item.mediaStoreId, item.mediaKind)
        val input = try {
            context.contentResolver.openInputStream(uri)
        } catch (e: Exception) {
            throw MediaUnreadableException("无法读取原文件「${item.originalName}」，可能已被移动、删除或权限已撤销", e)
        } ?: throw MediaUnreadableException("无法读取原文件「${item.originalName}」，可能已被移动、删除或权限已撤销")
        try {
            input.use { stream ->
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    digest.update(buffer, 0, read)
                    total += read
                }
                val sha = digest.digest().joinToString("") { "%02x".format(it) }
                dao.upsert(
                    FingerprintEntity(
                        mediaStoreId = item.mediaStoreId,
                        dateModifiedMs = item.dateModifiedMs,
                        sizeBytes = item.sizeBytes,
                        sha256 = sha,
                        byteCount = total,
                        computedAtMs = now(),
                    ),
                )
                FingerprintedMedia(item, sha, total)
            }
        } catch (e: MediaUnreadableException) {
            throw e
        } catch (e: Exception) {
            throw MediaUnreadableException("读取「${item.originalName}」时失败，原文件未被修改", e)
        }
    }
}
