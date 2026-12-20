package com.example.image_back.transfer

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.image_back.BuildConfig
import com.example.image_back.data.OperationRepository
import com.example.image_back.data.local.AppDatabase
import com.example.image_back.data.local.PendingItemEntity
import com.example.image_back.data.local.PendingOperationEntity
import com.example.image_back.data.local.PendingOperationWithItems
import com.example.image_back.data.media.MediaStoreSource
import com.example.image_back.data.remote.ApiClient
import com.example.image_back.data.remote.ApiException
import com.example.image_back.data.remote.CreateOperationRequest
import com.example.image_back.data.remote.OperationItemInput
import com.example.image_back.data.remote.UploadSessionDto
import com.example.image_back.data.remote.userMessage
import com.example.image_back.data.settings.SettingsStore
import com.example.image_back.domain.ApiProfile
import com.example.image_back.domain.LocalOperationState
import com.example.image_back.domain.MediaKind
import com.example.image_back.domain.operationProgress
import com.example.image_back.util.sha256Hex
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.min
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TransferNotificationState(
    val active: Boolean = false,
    val title: String = "照片备份",
    val text: String = "",
    val progress: Int? = null,
)

private class OperationPaused : Exception()

/**
 * Single upload engine owned by the application process.
 *
 * The foreground service only keeps the process alive and mirrors this
 * engine's state into a notification. All progress lives in Room and is
 * reconciled with the server's upload session before every resume.
 */
class UploadEngine(
    context: Context,
    private val db: AppDatabase,
    private val api: ApiClient,
    private val settings: SettingsStore,
    private val operations: OperationRepository,
    private val source: MediaStoreSource,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _notification = MutableStateFlow(TransferNotificationState())
    val notification: StateFlow<TransferNotificationState> = _notification.asStateFlow()

    private val _stoppingIds = MutableStateFlow<Set<String>>(emptySet())
    val stoppingIds: StateFlow<Set<String>> = _stoppingIds.asStateFlow()

    private var runJob: Job? = null
    private var restartRequested = false

    @Volatile
    var serviceAvailable: Boolean = false
        private set

    @Volatile
    private var currentLocalId: String? = null

    private val pauseRequest = PauseRequest()

    fun onServiceAvailable() {
        serviceAvailable = true
    }

    /**
     * Idempotent start. If the loop is just about to finish, restartRequested
     * makes it perform another scan so a concurrently enqueued operation is
     * never left behind.
     */
    fun start() {
        log("start requested running=${_running.value} restart=$restartRequested")
        var toStart: Job? = null
        synchronized(lock) {
            restartRequested = true
            if (!_running.value) {
                _running.value = true
                val job = scope.launch(start = CoroutineStart.LAZY) { engineLoop() }
                runJob = job
                toStart = job
            }
        }
        toStart?.start()
    }

    /**
     * Called by the service when Android destroys it while work is active.
     * Cancelling the current network call is safe: the next resume always asks
     * the server for the committed nextChunk before sending anything.
     */
    fun onServiceDestroyed() {
        serviceAvailable = false
        val active = _running.value
        if (!active) return
        val job: Job?
        val interruptedId: String?
        synchronized(lock) {
            _running.value = false
            restartRequested = false
            job = runJob
            runJob = null
            interruptedId = currentLocalId
            currentLocalId = null
        }
        job?.cancel()
        pauseRequest.reset()
        _stoppingIds.value = emptySet()
        _notification.value = TransferNotificationState()
        if (interruptedId != null) {
            scope.launch {
                operations.clearError(interruptedId)
                operations.setLocalState(interruptedId, LocalOperationState.PAUSED_SYSTEM)
            }
        }
    }

    private suspend fun engineLoop() {
        val self = currentCoroutineContext()[Job]
        var keepGoing = true
        try {
            while (keepGoing) {
                synchronized(lock) { restartRequested = false }
                drain()
                keepGoing = synchronized(lock) {
                    if (restartRequested) {
                        true
                    } else {
                        if (runJob === self) {
                            runJob = null
                            _running.value = false
                            _notification.value = TransferNotificationState()
                        }
                        false
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            synchronized(lock) {
                if (runJob === self) {
                    runJob = null
                    _running.value = false
                    _notification.value = TransferNotificationState()
                }
            }
        }
    }

    private suspend fun drain() {
        while (true) {
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            } ?: break
            val localId = db.operationDao().nextLocalId(
                OperationRepository.RUNNABLE_LOCAL_STATES,
                profile.baseUrl,
            ) ?: break
            log("drain picked $localId flag=${pauseRequest.snapshot()} stopping=${_stoppingIds.value}")
            currentLocalId = localId
            val initial = operations.get(localId) ?: continue
            publishNotification(initial, "正在准备备份")
            try {
                processOperation(localId)
            } catch (_: OperationPaused) {
                log("pause caught for $localId flag=${pauseRequest.snapshot()}")
                operations.clearError(localId)
                operations.setLocalState(localId, LocalOperationState.PAUSED_USER)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                operations.setLocalState(
                    localId,
                    LocalOperationState.FAILED,
                    e.userMessage(),
                    (e as? ApiException)?.code,
                )
            } finally {
                pauseRequest.clear(localId)
                val remaining = _stoppingIds.value - localId
                _stoppingIds.value = remaining
                if (currentLocalId == localId) currentLocalId = null
                log("drain finally id=$localId flag=${pauseRequest.snapshot()} stopping=${_stoppingIds.value}")
            }
        }
    }

    private suspend fun processOperation(localId: String) {
        while (true) {
            checkpoint(localId)
            var op = operations.get(localId) ?: return
            val local = LocalOperationState.valueOf(op.operation.localState)
            if (local == LocalOperationState.TERMINAL ||
                local == LocalOperationState.FAILED ||
                local == LocalOperationState.PAUSED_USER ||
                local == LocalOperationState.PAUSED_SYSTEM
            ) return

            // The token or base address may have changed while we were waiting
            // for a user fix. Re-read the protected settings on every pass.
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            }
            if (profile == null || profile.baseUrl != op.operation.serverBaseUrl) {
                operations.setLocalState(localId, LocalOperationState.PAUSED_SYSTEM)
                publishNotification(op, "已暂停：需要恢复服务器设置")
                return
            }

            if (op.operation.serverOperationId == null) {
                val request = buildCreateRequest(op)
                val dto = retrying(localId) { p ->
                    api.createOperation(p, op.operation.idempotencyKey, request)
                }
                val updated = operations.applyServerOperation(
                    localId,
                    dto,
                    preferredLocalState = LocalOperationState.UPLOADING,
                ) ?: return
                publishNotification(updated, "任务已创建")
                continue
            }

            op = operations.get(localId) ?: return
            // Strict per-item pipeline: an item whose bytes the server accepted
            // must reach DONE or DOUBTFUL before the next upload starts. This
            // also covers resume after a restart, because the local upload
            // checkpoint may already be COMPLETED while verification is pending.
            val step = nextUploadStep(op.orderedItems)
            if (step is UploadStep.AwaitResolution) {
                if (LocalOperationState.valueOf(op.operation.localState) != LocalOperationState.UPLOADING) {
                    operations.setLocalState(localId, LocalOperationState.UPLOADING)
                }
                publishNotification(op, "等待服务器校验")
                checkpoint(localId)
                awaitUploadResolution(localId, step.ordinal)
                continue
            }

            if (step is UploadStep.Upload) {
                if (LocalOperationState.valueOf(op.operation.localState) != LocalOperationState.UPLOADING) {
                    operations.setLocalState(localId, LocalOperationState.UPLOADING)
                }
                publishNotification(op, "正在上传原文件")
                checkpoint(localId)
                try {
                    uploadItem(localId, step.ordinal)
                } catch (e: OperationPaused) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiException) {
                    if (e.code == "NOT_FOUND" && e.message.contains("操作")) throw e
                    // A session-level rejection is recorded for this item.
                    // The server snapshot (or its terminal log) is authoritative.
                    operations.updateItem(localId, step.ordinal) {
                        it.copy(uploadState = "FAILED", localError = e.userMessage())
                    }
                } catch (e: Exception) {
                    operations.updateItem(localId, step.ordinal) {
                        it.copy(uploadState = "FAILED", localError = e.userMessage())
                    }
                }
                continue
            }

            if (LocalOperationState.valueOf(op.operation.localState) != LocalOperationState.WAITING_REMOTE) {
                operations.setLocalState(localId, LocalOperationState.WAITING_REMOTE)
            }
            publishNotification(op, "等待服务器复制与校验")
            checkpoint(localId)
            val dto = retrying(localId) { p ->
                api.getOperation(p, op.operation.serverOperationId!!)
            }
            val updated = operations.applyServerOperation(
                localId,
                dto,
                preferredLocalState = LocalOperationState.WAITING_REMOTE,
            ) ?: return
            publishNotification(updated, "等待服务器复制与校验")
            if (updated.operation.localState == LocalOperationState.TERMINAL.name) return
            // If the snapshot brings back an uploadable item (for example the
            // server discarded a previously failed session), go upload again.
            val hasAgain = updated.orderedItems.any {
                it.action == "upload" && it.serverItemState == "WAITING_UPLOAD" &&
                    it.uploadState !in setOf("COMPLETED", "FAILED")
            }
            if (hasAgain) continue
            waitPauseAware(localId, REMOTE_POLL_INTERVAL_MS)
        }
    }

    private suspend fun buildCreateRequest(op: PendingOperationWithItems): CreateOperationRequest =
        CreateOperationRequest(
            albumName = op.operation.albumName,
            mode = op.operation.mode,
            requestedCount = op.operation.requestedCount,
            items = op.orderedItems.map { item ->
                OperationItemInput(
                    ordinal = item.ordinal,
                    albumName = item.albumName,
                    originalName = item.originalName,
                    mediaKind = item.mediaKind,
                    mimeType = item.mimeType,
                    sizeBytes = item.sizeBytes,
                    sha256 = item.sha256,
                    dateAdded = item.dateAddedMs,
                    dateModified = item.dateModifiedMs,
                )
            },
        )

    private suspend fun uploadItem(localId: String, ordinal: Int) {
        var recoveryAttempts = 0
        uploadLoop@ while (true) {
            checkpoint(localId)
            val op = operations.get(localId) ?: return
            val item = op.orderedItems.firstOrNull { it.ordinal == ordinal } ?: return
            val serverItem = item.serverItemState ?: "WAITING_UPLOAD"
            if (serverItem !in setOf("WAITING_UPLOAD", "REPLICATING")) return
            if (item.uploadState == "COMPLETED" || item.uploadState == "FAILED") return
            val uploadId = item.uploadSessionId
                ?: throw ApiException("INVALID_RESPONSE", 200, "服务器没有返回上传会话", false)

            val session = try {
                retrying(localId) { p -> api.getUpload(p, uploadId) }
            } catch (e: ApiException) {
                if (e.code == "NOT_FOUND") {
                    operations.updateItem(localId, ordinal) {
                        it.copy(uploadState = "FAILED", localError = "服务器找不到这个上传会话，请重试任务")
                    }
                    return
                }
                throw e
            }
            if (session.receivedBytes < 0 || session.receivedBytes > item.sizeBytes) {
                throw ApiException("INVALID_RESPONSE", 200, "服务器返回的上传进度超出文件大小", false)
            }
            operations.updateItem(localId, ordinal) {
                it.copy(
                    chunkSize = session.chunkSize.takeIf { size -> size > 0 } ?: PendingItemEntity.DEFAULT_CHUNK_SIZE,
                    receivedBytes = session.receivedBytes,
                    nextChunk = session.nextChunk,
                    uploadState = when (session.state.uppercase()) {
                        "COMPLETED" -> "COMPLETED"
                        "FAILED" -> "FAILED"
                        else -> if (session.receivedBytes > 0) "UPLOADING" else "QUEUED"
                    },
                    localError = if (session.state.equals("FAILED", true)) "服务器判定本次上传失败" else null,
                )
            }
            when (session.state.uppercase()) {
                "COMPLETED" -> return
                "FAILED" -> return
            }

            val chunkSize = session.chunkSize.takeIf { it > 0 } ?: PendingItemEntity.DEFAULT_CHUNK_SIZE
            var received = session.receivedBytes
            var nextChunk = session.nextChunk
            while (received < item.sizeBytes) {
                checkpoint(localId)
                val length = min(chunkSize.toLong(), item.sizeBytes - received).toInt()
                val bytes = try {
                    readChunk(item, received, length)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    operations.markTransientError(localId, e.userMessage(), "MEDIA_READ_ERROR")
                    recoveryAttempts++
                    backoffWait(localId, recoveryAttempts)
                    continue@uploadLoop
                }
                val digest = sha256Hex(bytes)
                val response: UploadSessionDto = try {
                    retrying(localId) { p ->
                        api.uploadChunk(p, uploadId, nextChunk, bytes, digest)
                    }
                } catch (e: ApiException) {
                    if (e.code == "CHUNK_REJECTED" || e.code == "UPLOAD_STATE_INVALID") {
                        recoveryAttempts++
                        operations.markTransientError(localId, e.userMessage(), e.code)
                        if (recoveryAttempts >= 6) {
                            backoffWait(localId, recoveryAttempts)
                        }
                        continue@uploadLoop
                    }
                    throw e
                }
                recoveryAttempts = 0
                received = response.receivedBytes
                nextChunk = response.nextChunk
                operations.updateItem(localId, ordinal) {
                    it.copy(
                        receivedBytes = received,
                        nextChunk = nextChunk,
                        uploadState = if (response.state.equals("COMPLETED", true)) "COMPLETED" else "UPLOADING",
                        localError = null,
                    )
                }
                operations.get(localId)?.let { publishNotification(it, "正在上传原文件") }
                // “当前分片完成后协作停止”: no new chunk is started after this point.
                checkpoint(localId)
                if (response.state.equals("COMPLETED", true)) {
                    operations.updateItem(localId, ordinal) { it.copy(uploadState = "COMPLETED") }
                    return
                }
            }

            checkpoint(localId)
            retrying(localId) { p -> api.completeUpload(p, uploadId) }
            operations.updateItem(localId, ordinal) {
                it.copy(uploadState = "COMPLETED", receivedBytes = item.sizeBytes, localError = null)
            }
            operations.get(localId)?.let { publishNotification(it, "上传完成，等待服务器校验") }
            return
        }
    }

    /**
     * Fetches and persists the server snapshot immediately after each accepted
     * upload, then waits only for that item to reach a terminal item state.
     * Room updates on every poll, so the task page's uploaded/ended/verified
     * counters advance while later items are still waiting to be uploaded.
     */
    private suspend fun awaitUploadResolution(localId: String, ordinal: Int) {
        while (true) {
            checkpoint(localId)
            val current = operations.get(localId) ?: return
            val serverOperationId = current.operation.serverOperationId ?: return
            val dto = retrying(localId) { profile -> api.getOperation(profile, serverOperationId) }
            val updated = operations.applyServerOperation(
                localId,
                dto,
                preferredLocalState = LocalOperationState.UPLOADING,
            ) ?: return
            publishNotification(updated, "等待服务器校验")
            val local = runCatching { LocalOperationState.valueOf(updated.operation.localState) }
                .getOrDefault(LocalOperationState.FAILED)
            val item = updated.orderedItems.firstOrNull { it.ordinal == ordinal } ?: return
            val active = local in setOf(
                LocalOperationState.PREPARING,
                LocalOperationState.UPLOADING,
                LocalOperationState.WAITING_REMOTE,
            )
            if (!active ||
                item.action != "upload" ||
                item.uploadState == "FAILED" ||
                item.serverItemState in ENDED_SERVER_ITEM_STATES
            ) return
            waitPauseAware(localId, UPLOAD_RESULT_POLL_INTERVAL_MS)
        }
    }

    /**
     * Re-read the current profile for every attempt. Only authentication and
     * transport/server-transient failures are retried here; semantic errors
     * are surfaced to the caller so state can follow the server snapshot.
     */
    private suspend fun <T> retrying(localId: String, block: suspend (ApiProfile) -> T): T {
        var attempts = 0
        while (true) {
            checkpoint(localId)
            val op = operations.get(localId)?.operation ?: throw ApiException(
                "NOT_FOUND", 404, "本地任务不存在", false,
            )
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            }
            if (profile == null) {
                operations.setLocalState(localId, LocalOperationState.PAUSED_SYSTEM)
                throw OperationPaused()
            }
            if (profile.baseUrl != op.serverBaseUrl) {
                operations.setLocalState(localId, LocalOperationState.PAUSED_SYSTEM)
                throw OperationPaused()
            }
            try {
                checkpoint(localId)
                val result = block(profile)
                operations.clearError(localId)
                return result
            } catch (e: OperationPaused) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (!shouldRetry(e)) throw e
                operations.markTransientError(localId, e.userMessage(), e.code)
                backoffWait(localId, attempts++)
            } catch (e: IOException) {
                operations.markTransientError(localId, e.userMessage(), "NETWORK")
                backoffWait(localId, attempts++)
            }
        }
    }

    private fun shouldRetry(e: ApiException): Boolean {
        if (e.code in NON_TRANSIENT_CODES) return false
        return e.isAuthentication || e.retryable
    }

    private suspend fun backoffWait(localId: String, attempt: Int) {
        val exp = 500L * (1L shl attempt.coerceIn(0, 6))
        val base = min(30_000L, exp)
        waitPauseAware(localId, base + Random.nextLong(0, 251))
    }

    private suspend fun waitPauseAware(localId: String, millis: Long) {
        var remaining = millis
        while (remaining > 0) {
            checkpoint(localId)
            val slice = min(100L, remaining)
            delay(slice)
            remaining -= slice
        }
        checkpoint(localId)
    }

    private fun checkpoint(localId: String) {
        if (pauseRequest.isRequested(localId)) {
            log("checkpoint pause id=$localId")
            throw OperationPaused()
        }
    }

    /** A deliberate Continue clears any stop request left from the paused run. */
    fun allowResume(localId: String) {
        pauseRequest.clear(localId)
        _stoppingIds.value = _stoppingIds.value - localId
        log("allowResume $localId flag=${pauseRequest.snapshot()}")
    }

    private fun log(message: String) {
        if (BuildConfig.DEBUG) Log.d("UploadEngine", message)
    }

    /**
     * Pause only after the in-flight chunk has completed. For a queued
     * operation that the engine has not started, the persisted state can be
     * changed immediately.
     */
    suspend fun requestUserStop(localId: String) {
        if (currentLocalId == localId && _running.value) {
            pauseRequest.request(localId)
            _stoppingIds.value = _stoppingIds.value + localId
            return
        }
        val op = operations.get(localId)?.operation ?: return
        val state = LocalOperationState.valueOf(op.localState)
        if (state in setOf(
                LocalOperationState.PREPARING,
                LocalOperationState.UPLOADING,
                LocalOperationState.WAITING_REMOTE,
            )
        ) {
            operations.clearError(localId)
            operations.setLocalState(localId, LocalOperationState.PAUSED_USER)
        }
    }

    suspend fun requestUserStopCurrent() {
        val id = currentLocalId ?: return
        requestUserStop(id)
    }

    private suspend fun readChunk(item: PendingItemEntity, offset: Long, length: Int): ByteArray =
        withContext(Dispatchers.IO) {
            val uri: Uri = source.contentUri(item.mediaStoreId, MediaKind.fromWire(item.mediaKind))
            try {
                val stream = appContext.contentResolver.openInputStream(uri)
                    ?: throw IOException("无法打开原文件")
                stream.use { input ->
                    var skipped = 0L
                    while (skipped < offset) {
                        val n = input.skip(offset - skipped)
                        if (n > 0) {
                            skipped += n
                        } else {
                            if (input.read() < 0) throw IOException("原文件比已声明的长度短")
                            skipped++
                        }
                    }
                    val buffer = ByteArray(length)
                    var readTotal = 0
                    while (readTotal < length) {
                        val n = input.read(buffer, readTotal, length - readTotal)
                        if (n < 0) break
                        if (n > 0) readTotal += n
                    }
                    if (readTotal != length) throw IOException("原文件长度已发生变化")
                    buffer
                }
            } catch (e: SecurityException) {
                throw IOException("已失去读取原文件的权限", e)
            } catch (e: java.io.FileNotFoundException) {
                throw IOException("原文件已被移动或删除", e)
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException("读取原文件失败", e)
            }
        }

    private fun publishNotification(op: PendingOperationWithItems, phase: String) {
        val items = op.orderedItems
        val total = items.size.coerceAtLeast(1)
        val progress = operationProgress(items)
        val current = items.firstOrNull {
            (it.uploadState == "UPLOADING" || it.uploadState == "QUEUED") &&
                it.serverItemState == "WAITING_UPLOAD"
        }
        val finished = items.count {
            it.action != "upload" || it.uploadState == "COMPLETED" || it.serverItemState == "DONE"
        }
        if (current != null && current.sizeBytes > 0) {
            val fraction = (current.receivedBytes.toDouble() / current.sizeBytes.toDouble()).coerceIn(0.0, 1.0)
            val percent = (((finished + fraction) / total) * 100.0).toInt().coerceIn(0, 100)
            val itemPercent = (fraction * 100.0).toInt()
            _notification.value = TransferNotificationState(
                active = true,
                title = "正在备份 · ${op.operation.albumName}",
                text = "${current.originalName} · $itemPercent%",
                progress = percent,
            )
        } else {
            val waiting = op.operation.serverOperationId != null && op.operation.localState == LocalOperationState.WAITING_REMOTE.name
            _notification.value = TransferNotificationState(
                active = true,
                title = "正在备份 · ${op.operation.albumName}",
                text = when {
                    waiting -> "等待服务器校验 · 已结束 ${progress.ended}/$total · 已校验 ${progress.verified}"
                    progress.validating > 0 -> "已上传，等待校验 · 已结束 ${progress.ended}/$total · 已校验 ${progress.verified}"
                    op.operation.lastError != null -> "${op.operation.lastError} · 自动重试中"
                    else -> "$phase · 共 $total 项"
                },
                progress = null,
            )
        }
    }

    private companion object {
        const val UPLOAD_RESULT_POLL_INTERVAL_MS = 300L
        const val REMOTE_POLL_INTERVAL_MS = 500L

        val NON_TRANSIENT_CODES = setOf(
            "CHUNK_REJECTED",
            "UPLOAD_STATE_INVALID",
            "HASH_MISMATCH",
            "NOT_FOUND",
            "INVALID_INPUT",
            "INVALID_RESPONSE",
            "NAME_CONTENT_CONFLICT",
            "NO_ENABLED_TARGETS",
            "BACKFILL_TIME_UNCHANGED",
            "BATCH_LIMIT_EXCEEDED",
        )
    }
}
