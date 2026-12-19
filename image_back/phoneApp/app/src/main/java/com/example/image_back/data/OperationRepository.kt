package com.example.image_back.data

import androidx.room.withTransaction
import com.example.image_back.data.local.AppDatabase
import com.example.image_back.data.local.PendingItemEntity
import com.example.image_back.data.local.PendingOperationEntity
import com.example.image_back.data.local.PendingOperationWithItems
import com.example.image_back.data.media.BackendNotConfiguredException
import com.example.image_back.data.remote.OperationDto
import com.example.image_back.data.remote.TargetProgressDto
import com.example.image_back.data.settings.SettingsStore
import com.example.image_back.domain.FingerprintedMedia
import com.example.image_back.domain.LocalOperationState
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Persists the user's intent before any network call. The idempotency key is
 * stable for the lifetime of a local operation so a retried create returns
 * the same server operation instead of creating a duplicate.
 */
class OperationRepository(
    private val db: AppDatabase,
    private val settings: SettingsStore,
    private val json: Json,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val dao = db.operationDao()

    val operations: Flow<List<PendingOperationWithItems>> = dao.observeAll()

    suspend fun createManual(
        albumName: String,
        items: List<FingerprintedMedia>,
    ): String = create(
        albumName = albumName,
        mode = "manual",
        requestedCount = null,
        items = items.map { fm ->
            val media = fm.media
            PendingItemEntity(
                operationId = "",
                ordinal = 0,
                mediaStoreId = media.mediaStoreId,
                albumName = media.albumName,
                originalName = media.originalName,
                mediaKind = media.mediaKind.wireName,
                mimeType = media.mimeType,
                sizeBytes = fm.byteCount,
                dateAddedMs = media.dateAddedMs,
                dateModifiedMs = media.dateModifiedMs,
                durationMs = media.durationMs,
                sha256 = fm.sha256,
            )
        },
    )

    suspend fun createQuantity(
        albumName: String,
        requestedCount: Int,
        chosen: List<FingerprintedMedia>,
    ): String = create(
        albumName = albumName,
        mode = "by_count",
        requestedCount = requestedCount,
        items = chosen.map { fm ->
            val media = fm.media
            PendingItemEntity(
                operationId = "",
                ordinal = 0,
                mediaStoreId = media.mediaStoreId,
                albumName = media.albumName,
                originalName = media.originalName,
                mediaKind = media.mediaKind.wireName,
                mimeType = media.mimeType,
                sizeBytes = fm.byteCount,
                dateAddedMs = media.dateAddedMs,
                dateModifiedMs = media.dateModifiedMs,
                durationMs = media.durationMs,
                sha256 = fm.sha256,
            )
        },
    )

    /**
     * A manual retry is a brand new operation/log. Only doubtful items from
     * the terminal source operation are included; already verified replicas
     * are never uploaded or rewritten again by the App.
     */
    suspend fun createRetry(sourceLocalId: String, includeAllItems: Boolean = false): String? {
        val source = dao.getWithItems(sourceLocalId) ?: return null
        val retryItems = source.orderedItems.filter {
            if (includeAllItems) {
                it.action != "conflict" && it.action != "noop"
            } else {
                it.serverItemState == "DOUBTFUL" && it.action != "conflict" && it.action != "noop"
            }
        }
        if (retryItems.isEmpty()) return null
        return create(
            albumName = source.operation.albumName,
            mode = "retry",
            requestedCount = null,
            items = retryItems.mapIndexed { index, item ->
                item.copy(
                    operationId = "",
                    ordinal = index,
                    action = null,
                    serverItemState = null,
                    mediaId = null,
                    uploadSessionId = null,
                    chunkSize = PendingItemEntity.DEFAULT_CHUNK_SIZE,
                    receivedBytes = 0,
                    nextChunk = 0,
                    uploadState = null,
                    verifiedCount = 0,
                    enabledCount = 0,
                    hint = null,
                    errorCode = null,
                    targetsJson = null,
                    localError = null,
                )
            },
        )
    }

    /** Retry a local task that never reached the server, with the same idempotency key. */
    suspend fun resetFailedLocal(localId: String): Boolean {
        val op = dao.getWithItems(localId)?.operation ?: return false
        if (op.localState != LocalOperationState.FAILED.name || op.serverOperationId != null) return false
        dao.upsertOperation(op.copy(localState = LocalOperationState.PREPARING.name))
        return true
    }

    private suspend fun create(
        albumName: String,
        mode: String,
        requestedCount: Int?,
        items: List<PendingItemEntity>,
    ): String {
        val baseUrl = settings.currentBaseUrl() ?: throw BackendNotConfiguredException()
        val localId = newId()
        val timestamp = now()
        val op = PendingOperationEntity(
            localId = localId,
            idempotencyKey = newId(),
            serverBaseUrl = baseUrl,
            albumName = albumName,
            mode = mode,
            requestedCount = requestedCount,
            localState = LocalOperationState.PREPARING.name,
            createdAtMs = timestamp,
            updatedAtMs = timestamp,
        )
        val withIds = items.mapIndexed { index, item -> item.copy(operationId = localId, ordinal = index) }
        db.withTransaction {
            dao.upsertOperation(op)
            dao.upsertItems(withIds)
        }
        return localId
    }

    suspend fun get(localId: String): PendingOperationWithItems? = dao.getWithItems(localId)

    suspend fun setLocalState(
        localId: String,
        state: LocalOperationState,
        error: String? = null,
        errorCode: String? = null,
    ) {
        db.withTransaction {
            val current = dao.getWithItems(localId)?.operation ?: return@withTransaction
            dao.upsertOperation(
                current.copy(
                    localState = state.name,
                    updatedAtMs = now(),
                    lastError = error ?: current.lastError,
                    lastErrorCode = errorCode ?: current.lastErrorCode,
                ),
            )
        }
    }

    suspend fun clearError(localId: String) {
        db.withTransaction {
            val current = dao.getWithItems(localId)?.operation ?: return@withTransaction
            if (current.lastError != null || current.lastErrorCode != null) {
                dao.upsertOperation(current.copy(lastError = null, lastErrorCode = null, updatedAtMs = now()))
            }
        }
    }

    suspend fun markTransientError(localId: String, message: String, code: String?) {
        db.withTransaction {
            val current = dao.getWithItems(localId)?.operation ?: return@withTransaction
            dao.upsertOperation(
                current.copy(
                    lastError = message,
                    lastErrorCode = code,
                    updatedAtMs = now(),
                ),
            )
        }
    }

    suspend fun markAllActiveSystemPaused() {
        val timestamp = now()
        db.withTransaction {
            for (state in LocalOperationState.values()) {
                if (state == LocalOperationState.PAUSED_SYSTEM) continue
                if (state.name in RUNNABLE_LOCAL_STATES) {
                    dao.moveAll(state.name, LocalOperationState.PAUSED_SYSTEM.name, timestamp)
                }
            }
        }
    }

    suspend fun resumeSystemPaused(baseUrl: String) {
        dao.moveAllForBase(
            LocalOperationState.PAUSED_SYSTEM.name,
            LocalOperationState.UPLOADING.name,
            baseUrl,
            now(),
        )
    }

    suspend fun hasSystemPaused(baseUrl: String): Boolean =
        dao.countForBaseInStates(baseUrl, listOf(LocalOperationState.PAUSED_SYSTEM.name)) > 0

    suspend fun hasRunnable(baseUrl: String): Boolean =
        dao.countForBaseInStates(baseUrl, RUNNABLE_LOCAL_STATES) > 0

    suspend fun updateItem(
        localId: String,
        ordinal: Int,
        transform: (PendingItemEntity) -> PendingItemEntity,
    ) {
        db.withTransaction {
            val item = dao.getWithItems(localId)?.items?.firstOrNull { it.ordinal == ordinal } ?: return@withTransaction
            dao.upsertItems(listOf(transform(item)))
        }
    }

    /**
     * Applies an operation snapshot returned by create/get, preserving local
     * chunk checkpoints and any user/system pause that happened concurrently.
     */
    suspend fun applyServerOperation(
        localId: String,
        dto: OperationDto,
        preferredLocalState: LocalOperationState? = null,
    ): PendingOperationWithItems? = db.withTransaction {
        val current = dao.getWithItems(localId) ?: return@withTransaction null
        val terminal = dto.state.uppercase() in TERMINAL_SERVER_STATES
        val currentLocal = LocalOperationState.valueOf(current.operation.localState)
        val nextLocal = when {
            terminal -> LocalOperationState.TERMINAL
            currentLocal == LocalOperationState.PAUSED_USER ||
                currentLocal == LocalOperationState.PAUSED_SYSTEM ||
                currentLocal == LocalOperationState.FAILED -> currentLocal
            preferredLocalState != null -> preferredLocalState
            else -> currentLocal
        }
        val oldByOrdinal = current.items.associateBy { it.ordinal }
        val updatedItems = dto.items.mapNotNull { incoming ->
            val old = oldByOrdinal[incoming.ordinal]
            if (old == null) {
                // The operation request is immutable and the server must not
                // add items beyond the confirmed snapshot. Ignore stray rows.
                null
            } else {
                val sessionChanged = incoming.uploadSessionId != null &&
                    old.uploadSessionId != null &&
                    incoming.uploadSessionId != old.uploadSessionId
                old.copy(
                    action = incoming.action,
                    serverItemState = incoming.state.uppercase(),
                    mediaId = incoming.mediaId ?: old.mediaId,
                    uploadSessionId = incoming.uploadSessionId ?: old.uploadSessionId,
                    chunkSize = if (sessionChanged) PendingItemEntity.DEFAULT_CHUNK_SIZE else old.chunkSize,
                    receivedBytes = if (sessionChanged) 0 else old.receivedBytes,
                    nextChunk = if (sessionChanged) 0 else old.nextChunk,
                    uploadState = if (sessionChanged) null else old.uploadState,
                    verifiedCount = incoming.verifiedCount,
                    enabledCount = incoming.enabledCount,
                    hint = incoming.hint ?: if (incoming.state.uppercase() == "DOUBTFUL") old.hint else null,
                    errorCode = incoming.errorCode,
                    targetsJson = if (incoming.targets.isNotEmpty()) {
                        json.encodeToString(incoming.targets)
                    } else {
                        old.targetsJson
                    },
                )
            }
        }
        val updatedOp = current.operation.copy(
            serverOperationId = dto.id,
            serverKind = dto.kind,
            serverState = dto.state.uppercase(),
            localState = nextLocal.name,
            updatedAtMs = maxOf(now(), dto.updatedAt.takeIf { it > 0 } ?: 0),
            finalizedAtMs = dto.finalizedAt ?: current.operation.finalizedAtMs,
            logId = dto.logId,
            lastError = dto.hint,
            lastErrorCode = null,
        )
        dao.upsertOperation(updatedOp)
        if (updatedItems.isNotEmpty()) dao.upsertItems(updatedItems)
        dao.getWithItems(localId)
    }

    suspend fun deleteLocal(localId: String): Boolean {
        val op = dao.getWithItems(localId)?.operation ?: return false
        if (op.localState !in setOf(LocalOperationState.TERMINAL.name, LocalOperationState.FAILED.name)) return false
        dao.delete(localId)
        return true
    }

    suspend fun activeCount(): Int = dao.activeCount()

    suspend fun activeCountOnOtherServer(baseUrl: String): Int = dao.activeCountOnOtherServer(baseUrl)

    fun parseTargets(item: PendingItemEntity): List<TargetProgressDto> {
        val raw = item.targetsJson ?: return emptyList()
        return try {
            json.decodeFromString<List<TargetProgressDto>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        val TERMINAL_SERVER_STATES = setOf("COMPLETED", "PARTIAL", "FAILED", "CANCELLED")
        val RUNNABLE_LOCAL_STATES = listOf(
            LocalOperationState.PREPARING.name,
            LocalOperationState.UPLOADING.name,
            LocalOperationState.WAITING_REMOTE.name,
        )
    }
}
