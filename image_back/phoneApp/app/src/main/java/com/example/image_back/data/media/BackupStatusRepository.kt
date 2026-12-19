package com.example.image_back.data.media

import android.util.Log
import com.example.image_back.data.local.StatusCacheDao
import com.example.image_back.data.local.StatusCacheEntity
import com.example.image_back.data.remote.ApiClient
import com.example.image_back.data.remote.ApiException
import com.example.image_back.data.remote.MediaStatusDto
import com.example.image_back.data.remote.StatusQueryItem
import com.example.image_back.data.remote.StatusRequest
import com.example.image_back.data.settings.SettingsStore
import com.example.image_back.domain.BackupStatus
import com.example.image_back.domain.FingerprintedMedia
import com.example.image_back.domain.ServerBackupState
import com.example.image_back.domain.TargetBackupResult
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class BackendNotConfiguredException(
    message: String = "尚未配置服务器和访问令牌",
) : IllegalStateException(message)

data class StatusSyncOutcome(
    val statuses: Map<String, BackupStatus>,
    val fromCache: Boolean,
    val error: Throwable? = null,
)

class BackupStatusRepository(
    private val dao: StatusCacheDao,
    private val api: ApiClient,
    private val settings: SettingsStore,
    private val json: Json,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private fun identityKey(album: String, name: String, size: Long, sha: String): String =
        "$album\u0000$name\u0000$size\u0000$sha"

    private fun mediaKey(fm: FingerprintedMedia): String =
        identityKey(fm.media.albumName, fm.media.originalName, fm.byteCount, fm.sha256)

    suspend fun cachedStatuses(
        albumName: String,
        items: List<FingerprintedMedia>,
    ): Map<String, BackupStatus> = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext emptyMap()
        val base = settings.currentBaseUrl() ?: return@withContext emptyMap()
        val rows = dao.forAlbum(base, albumName)
        val byIdentity = rows.associateBy {
            identityKey(it.albumName, it.originalName, it.sizeBytes, it.sha256)
        }
        val result = HashMap<String, BackupStatus>()
        for (fm in items) {
            val row = byIdentity[mediaKey(fm)] ?: continue
            result[fm.media.key] = row.toDomain()
        }
        result
    }

    /**
     * Sends one batch status query while a server is configured. On a network
     * or API failure the last confirmed cache is returned and marked fromCache;
     * the caller must label it “上次确认” and never promote it to green.
     */
    suspend fun syncOrCached(
        albumName: String,
        items: List<FingerprintedMedia>,
    ): StatusSyncOutcome = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext StatusSyncOutcome(emptyMap(), false)
        val profile = try {
            settings.currentProfile()
        } catch (_: Exception) {
            null
        } ?: return@withContext StatusSyncOutcome(emptyMap(), false, BackendNotConfiguredException())
        try {
            val fetched = HashMap<String, BackupStatus>()
            for (batch in items.chunked(500)) {
                val request = StatusRequest(
                    batch.map {
                        StatusQueryItem(
                            albumName = it.media.albumName,
                            originalName = it.media.originalName,
                            mediaKind = it.media.mediaKind.wireName,
                            mimeType = it.media.mimeType,
                            sizeBytes = it.byteCount,
                            sha256 = it.sha256,
                        )
                    },
                )
                val response = api.queryStatus(profile, request)
                val byIdentity = response.items.associateBy {
                    identityKey(it.albumName, it.originalName, it.sizeBytes, it.sha256)
                }
                val nowMs = now()
                val cacheRows = ArrayList<StatusCacheEntity>()
                for (fm in batch) {
                    val dto = byIdentity[mediaKey(fm)] ?: continue
                    val status = dto.toDomain(cachedAt = nowMs)
                    fetched[fm.media.key] = status
                    cacheRows += StatusCacheEntity(
                        serverBaseUrl = profile.baseUrl,
                        albumName = dto.albumName,
                        originalName = dto.originalName,
                        sizeBytes = dto.sizeBytes,
                        sha256 = dto.sha256,
                        state = dto.state.lowercase(),
                        verifiedCount = dto.verifiedCount,
                        enabledCount = dto.enabledCount,
                        lastConfirmedAt = dto.lastConfirmedAt,
                        conflict = dto.conflict,
                        cachedAt = nowMs,
                        mediaId = dto.mediaId,
                        targetsJson = dto.targets.takeIf { it.isNotEmpty() }?.let { json.encodeToString(it) },
                    )
                }
                if (cacheRows.isNotEmpty()) dao.upsertAll(cacheRows)
            }
            StatusSyncOutcome(fetched, false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("BackupStatusRepository", "批量状态同步失败，回退到上次确认缓存", e)
            val cached = cachedStatuses(albumName, items)
            StatusSyncOutcome(cached, true, e)
        }
    }

    suspend fun requestVerification(mediaId: String): String {
        val profile = settings.currentProfile() ?: throw BackendNotConfiguredException()
        return api.startVerification(profile, mediaId).verificationId
    }

    suspend fun verificationResult(verificationId: String) =
        api.getVerification(settings.currentProfile() ?: throw BackendNotConfiguredException(), verificationId)

    private fun MediaStatusDto.toDomain(cachedAt: Long?) = BackupStatus(
        state = ServerBackupState.parse(state),
        verifiedCount = verifiedCount,
        enabledCount = enabledCount,
        lastConfirmedAt = lastConfirmedAt,
        conflict = conflict,
        cachedAt = cachedAt,
        mediaId = mediaId,
        targets = targets.map { TargetBackupResult(it.displayName, it.state.uppercase(), it.reason) },
    )

    private fun StatusCacheEntity.toDomain() = BackupStatus(
        state = ServerBackupState.parse(state),
        verifiedCount = verifiedCount,
        enabledCount = enabledCount,
        lastConfirmedAt = lastConfirmedAt,
        conflict = conflict,
        cachedAt = cachedAt,
        mediaId = mediaId,
        targets = targetsJson?.let { raw ->
            try {
                json.decodeFromString<List<com.example.image_back.data.remote.TargetProgressDto>>(raw)
                    .map { TargetBackupResult(it.displayName, it.state.uppercase(), it.reason) }
            } catch (_: Exception) {
                emptyList()
            }
        } ?: emptyList(),
    )
}
