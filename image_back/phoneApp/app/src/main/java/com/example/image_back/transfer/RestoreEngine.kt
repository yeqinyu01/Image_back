package com.example.image_back.transfer

import android.content.Context
import androidx.room.withTransaction
import com.example.image_back.data.local.AppDatabase
import com.example.image_back.data.local.RestoreItemEntity
import com.example.image_back.data.local.RestoreTaskEntity
import com.example.image_back.data.local.RestoreTaskWithItems
import com.example.image_back.data.remote.ApiClient
import com.example.image_back.data.remote.ApiException
import com.example.image_back.data.remote.userMessage
import com.example.image_back.data.settings.SettingsStore
import com.example.image_back.domain.ApiProfile
import com.example.image_back.domain.OnlineSaveRequest
import com.example.image_back.domain.RestoreItemState
import com.example.image_back.domain.RestoreTaskState
import com.example.image_back.domain.restoreProgress
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call

data class RestoreNotificationState(
    val active: Boolean = false,
    val taskId: String? = null,
    val title: String = "保存到手机",
    val text: String = "",
    val progress: Int? = null,
)

private class RestoreCancelled : Exception()

/**
 * Local-only restore runner. It never calls an upload/operation/log endpoint:
 * a task is a Room row, bytes flow only from the authenticated library content
 * route into a private partial file, and only a fully verified file is handed
 * to SystemGalleryPublisher.
 */
class RestoreEngine(
    context: Context,
    private val db: AppDatabase,
    private val api: ApiClient,
    private val settings: SettingsStore,
    private val publisher: SystemGalleryPublisher,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val appContext = context.applicationContext
    private val dao = db.restoreDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val enqueueLock = Mutex()
    private val cacheRoot = File(appContext.cacheDir, "restore_staging")
    private val cancelRequested: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()
    private val _notification = MutableStateFlow(RestoreNotificationState())
    val notification: StateFlow<RestoreNotificationState> = _notification.asStateFlow()
    /** Incremented after a newly verified gallery item becomes visible. */
    private val _savedRevision = MutableStateFlow(0L)
    val savedRevision: StateFlow<Long> = _savedRevision.asStateFlow()

    @Volatile
    var serviceAvailable: Boolean = false
        private set

    private var runJob: Job? = null
    private var restartRequested = false

    @Volatile
    private var currentTaskId: String? = null

    @Volatile
    private var currentCall: Call? = null

    fun onServiceAvailable() {
        serviceAvailable = true
    }

    fun start() {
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
     * Called when the foreground service dies or hits its system time limit.
     * Current partial bytes and their database offset remain resumable.
     */
    fun onServiceDestroyed() {
        serviceAvailable = false
        if (!_running.value) return
        val interrupted: String?
        val job: Job?
        synchronized(lock) {
            interrupted = currentTaskId
            _running.value = false
            restartRequested = false
            job = runJob
            runJob = null
        }
        currentCall?.cancel()
        job?.cancel()
        _notification.value = RestoreNotificationState()
        if (interrupted != null) {
            scope.launch {
                withContext(NonCancellable) { markInterruptedPaused(interrupted) }
            }
        }
    }

    private suspend fun markInterruptedPaused(taskId: String) {
        if (cancelRequested.contains(taskId)) return
        val task = dao.getTask(taskId) ?: return
        if (RestoreTaskState.valueOf(task.task.state) != RestoreTaskState.RUNNING) return
        val changed = task.orderedItems.map {
            if (it.state == RestoreItemState.RUNNING.name) it.copy(state = RestoreItemState.PENDING.name) else it
        }
        db.withTransaction {
            dao.upsertItems(changed)
            dao.updateTask(taskId, RestoreTaskState.PAUSED_SYSTEM.name, task.task.lastError, now())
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
                            _notification.value = RestoreNotificationState()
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
                    _notification.value = RestoreNotificationState()
                }
            }
        }
    }

    private suspend fun drain() {
        while (currentCoroutineContext().isActive) {
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            } ?: break
            val taskId = dao.nextRunnableTaskId(profile.baseUrl) ?: break
            currentTaskId = taskId
            try {
                processTask(profile, taskId)
            } finally {
                if (currentTaskId == taskId) currentTaskId = null
                cancelRequested.remove(taskId)
            }
        }
    }

    /**
     * Creates a fixed manifest in Room. The caller starts the foreground
     * service only after this durable insert has succeeded.
     */
    suspend fun enqueue(profile: ApiProfile, request: OnlineSaveRequest): String = enqueueLock.withLock {
        if (request.items.isEmpty()) throw RestorePublishException("EMPTY_SAVE", "没有可保存的媒体")
        if (dao.activeCount() > 0) {
            throw RestorePublishException("RESTORE_BUSY", "已有保存任务正在进行，请等它完成或先取消")
        }
        if (request.items.map { it.mediaId }.distinct().size != request.items.size) {
            throw RestorePublishException("INVALID_SAVE_LIST", "保存清单中有重复项，请重新读取在线图集")
        }
        val at = now()
        val taskId = UUID.randomUUID().toString()
        val task = RestoreTaskEntity(
            localId = taskId,
            serverBaseUrl = profile.baseUrl,
            albumId = request.albumId,
            albumName = request.albumName,
            createdAtMs = at,
            updatedAtMs = at,
            state = RestoreTaskState.RUNNING.name,
        )
        val items = request.items.mapIndexed { index, media ->
            RestoreItemEntity(
                taskId = taskId,
                ordinal = index,
                mediaId = media.mediaId,
                originalName = media.originalName,
                mediaKind = media.mediaKind.wireName,
                mimeType = media.mimeType,
                sizeBytes = media.sizeBytes,
                sha256 = media.sha256,
            )
        }
        db.withTransaction {
            dao.upsertTask(task)
            dao.upsertItems(items)
        }
        taskId
    }

    suspend fun retryFailed(taskId: String) = enqueueLock.withLock {
        if (dao.activeCount() > 0) {
            throw RestorePublishException("RESTORE_BUSY", "已有保存任务正在进行，请等它完成或先取消")
        }
        val task = dao.getTask(taskId) ?: return@withLock
        val taskState = RestoreTaskState.valueOf(task.task.state)
        if (!taskState.isRetryable) return@withLock
        val changed = task.orderedItems.map { item ->
            if (RestoreItemState.valueOf(item.state).isRetryable) {
                item.copy(state = RestoreItemState.PENDING.name, errorCode = null, errorMessage = null)
            } else item
        }
        if (changed.none { it.state == RestoreItemState.PENDING.name }) return@withLock
        db.withTransaction {
            dao.upsertItems(changed)
            dao.updateTask(taskId, RestoreTaskState.RUNNING.name, null, now())
        }
    }

    suspend fun resumePaused(taskId: String) = enqueueLock.withLock {
        if (dao.activeCount() > 0) return@withLock
        val task = dao.getTask(taskId) ?: return@withLock
        if (RestoreTaskState.valueOf(task.task.state) != RestoreTaskState.PAUSED_SYSTEM) return@withLock
        dao.updateTask(taskId, RestoreTaskState.RUNNING.name, null, now())
    }

    /**
     * Cancel is cooperative for the in-flight call and immediate for queued
     * items. Already published SAVED / ALREADY_EXISTS files are never removed.
     */
    suspend fun cancelTask(taskId: String) {
        val task = dao.getTask(taskId) ?: return
        val state = runCatching { RestoreTaskState.valueOf(task.task.state) }.getOrNull() ?: return
        if (!state.isActive) return
        cancelRequested += taskId
        if (currentTaskId == taskId) currentCall?.cancel()
        val changed = task.orderedItems.map { item ->
            when (item.state) {
                RestoreItemState.PENDING.name, RestoreItemState.RUNNING.name ->
                    item.copy(state = RestoreItemState.CANCELLED.name)
                else -> item
            }
        }
        db.withTransaction {
            dao.upsertItems(changed)
            dao.updateTask(taskId, RestoreTaskState.CANCELLED.name, null, now())
        }
        cleanupUnpublished(taskId, changed)
        if (currentTaskId != taskId) cancelRequested.remove(taskId)
        _notification.value = RestoreNotificationState()
        if (currentTaskId != taskId) {
            // The service may be alive for a different task; the common loop
            // will pick up the next one. If this was the only task it stops.
        }
    }

    suspend fun dismissTask(taskId: String) {
        val task = dao.getTask(taskId) ?: return
        val state = runCatching { RestoreTaskState.valueOf(task.task.state) }.getOrNull() ?: return
        if (state.isActive) throw RestorePublishException("RESTORE_BUSY", "保存任务尚未结束，请先取消")
        cleanupUnpublished(taskId, task.orderedItems)
        dao.deleteTask(taskId)
    }

    /**
     * Changing or clearing the configured server cancels only unfinished
     * tasks bound to the old server. Completed local files stay in the gallery.
     */
    suspend fun cancelTasksNotForCurrentServer() {
        val currentBase = try {
            settings.currentBaseUrl()
        } catch (_: Exception) {
            null
        }
        for (task in dao.activeTasks()) {
            if (task.serverBaseUrl != currentBase) cancelTask(task.localId)
        }
    }

    /** A newly created process may inherit RUNNING rows; make the pause visible, then resume. */
    suspend fun prepareAfterProcessStart() {
        if (serviceAvailable) return
        dao.pauseRunningTasks(now())
    }

    suspend fun hasRunnableFor(baseUrl: String): Boolean = dao.nextRunnableTaskId(baseUrl) != null

    private suspend fun processTask(profile: ApiProfile, taskId: String) {
        var task = dao.getTask(taskId) ?: return
        if (task.task.serverBaseUrl != profile.baseUrl) {
            cancelTask(taskId)
            return
        }
        dao.updateTask(taskId, RestoreTaskState.RUNNING.name, null, now())
        task = dao.getTask(taskId) ?: return
        publishNotification(task)
        for (item in task.orderedItems) {
            if (cancelRequested.contains(taskId)) {
                cleanupUnpublished(taskId, dao.getTask(taskId)?.orderedItems.orEmpty())
                return
            }
            val current = dao.getTask(taskId)?.orderedItems?.firstOrNull { it.ordinal == item.ordinal } ?: continue
            if (!RestoreItemState.valueOf(current.state).let { it == RestoreItemState.PENDING || it == RestoreItemState.RUNNING }) {
                continue
            }
            try {
                processItemWithRetries(profile, task.task, current)
            } catch (e: RestoreCancelled) {
                cleanupUnpublished(taskId, dao.getTask(taskId)?.orderedItems.orEmpty())
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cancelRequested.contains(taskId)) {
                    cleanupUnpublished(taskId, dao.getTask(taskId)?.orderedItems.orEmpty())
                    return
                }
                val row = dao.getTask(taskId)?.orderedItems?.firstOrNull { it.ordinal == item.ordinal } ?: item
                val code = codeOf(e)
                val message = restoreErrorMessage(e)
                if (e is ApiException && e.isAuthentication ||
                    e is RestorePublishException && e.code == "WRITE_PERMISSION"
                ) {
                    abortRemaining(taskId, code, message)
                    return
                }
                val state = if (e is RestorePublishException && e.code == "LOCAL_NAME_CONFLICT") {
                    RestoreItemState.CONFLICT.name
                } else RestoreItemState.FAILED.name
                dao.upsertItem(row.copy(state = state, errorCode = code, errorMessage = message))
                notifyTask(taskId)
            }
        }
        if (cancelRequested.contains(taskId)) {
            cleanupUnpublished(taskId, dao.getTask(taskId)?.orderedItems.orEmpty())
            return
        }
        finalizeTask(taskId)
    }

    private suspend fun processItemWithRetries(
        profile: ApiProfile,
        task: RestoreTaskEntity,
        input: RestoreItemEntity,
    ) {
        var last: Exception? = null
        for (attempt in 0 until MAX_ATTEMPTS) {
            currentCoroutineContext().ensureActive()
            if (cancelRequested.contains(task.localId)) throw RestoreCancelled()
            try {
                processItemOnce(profile, task, input)
                return
            } catch (e: RestoreCancelled) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (cancelRequested.contains(task.localId)) throw RestoreCancelled()
                if (!isRetryable(e)) throw e
                last = e
                if (attempt == MAX_ATTEMPTS - 1) break
                val wait = RETRY_DELAYS_MS[min(attempt, RETRY_DELAYS_MS.lastIndex)]
                notifyTask(task.localId, "网络或图集暂时不可用，${wait / 1000} 秒后重试")
                delay(wait)
            }
        }
        throw last ?: IOException("保存失败")
    }

    private fun isRetryable(e: Exception): Boolean = when (e) {
        is RestorePublishException -> e.retryable
        is ApiException -> e.retryable || e.httpStatus == 408 || e.httpStatus == 429 || e.httpStatus >= 500
        is IOException -> true
        else -> false
    }

    private suspend fun processItemOnce(
        profile: ApiProfile,
        task: RestoreTaskEntity,
        original: RestoreItemEntity,
    ): RestoreItemEntity {
        var item = original.copy(
            state = RestoreItemState.RUNNING.name,
            errorCode = null,
            errorMessage = null,
        )
        dao.upsertItem(item)
        if (item.pendingUri != null) {
            publisher.discardPending(item.pendingUri)
            item = item.copy(pendingUri = null)
            dao.upsertItem(item)
        }
        val taskDir = File(cacheRoot, task.localId).apply { mkdirs() }
        val tempFile = File(taskDir, item.ordinal.toString() + ".part")
        if (tempFile.length() > item.sizeBytes) tempFile.delete()
        if (tempFile.length() == item.sizeBytes) {
            if (sha256HexFile(tempFile) == item.sha256) {
                item = item.copy(receivedBytes = item.sizeBytes)
                dao.upsertItem(item)
                return publishVerified(task, item, tempFile)
            }
            tempFile.delete()
        }
        var offset = safeResumeOffset(tempFile.length(), item.sizeBytes)
        if (item.receivedBytes != offset) {
            item = item.copy(receivedBytes = offset)
            dao.upsertItem(item)
        }
        val requestedEtag = if (offset > 0) item.etag else null
        val call = api.newOnlineContentCall(profile, item.mediaId, offset.takeIf { it > 0 }, requestedEtag)
        currentCall = call
        try {
            val callHandle = call
            val response = try {
                callHandle.execute()
            } catch (e: IOException) {
                if (cancelRequested.contains(task.localId)) throw RestoreCancelled()
                throw e
            }
            response.use { resp ->
                if (!resp.isSuccessful) {
                    if (resp.code == 416 && offset > 0) {
                        tempFile.delete()
                        item = item.copy(receivedBytes = 0, etag = null)
                        dao.upsertItem(item)
                        throw RestorePublishException(
                            "RANGE_NOT_SATISFIABLE",
                            "服务器无法从断点继续，已清空旧分片并从头重试",
                            true,
                        )
                    }
                    throw api.onlineError(resp)
                }
                val decision = decideRangeResponse(resp.code, offset, item.sizeBytes, resp.header("Content-Range"))
                val expectedLength: Long
                val append: Boolean
                when (decision) {
                    is RangeDecision.Append -> {
                        val returnedEtag = resp.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                        if (requestedEtag != null && returnedEtag != null && returnedEtag != requestedEtag) {
                            tempFile.delete()
                            item = item.copy(receivedBytes = 0, etag = null)
                            dao.upsertItem(item)
                            throw RestorePublishException("ETAG_CHANGED", "原文件版本已经变化，将从开头重试", true)
                        }
                        expectedLength = decision.expectedLength
                        append = true
                    }
                    is RangeDecision.AcceptFull -> {
                        if (offset > 0) {
                            tempFile.delete()
                            offset = 0
                        }
                        expectedLength = decision.expectedLength
                        append = false
                    }
                    is RangeDecision.Reject -> throw RestorePublishException(
                        "INVALID_RANGE_RESPONSE",
                        "服务器返回的文件范围无效：" + decision.reason,
                        true,
                    )
                }
                val contentLength = resp.header("Content-Length")?.toLongOrNull()
                if (contentLength == null || contentLength != expectedLength) {
                    throw RestorePublishException("INVALID_CONTENT_LENGTH", "服务器返回的文件长度与清单不一致", true)
                }
                val returnedEtag = resp.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                item = item.copy(receivedBytes = offset, etag = returnedEtag ?: if (append) requestedEtag else null)
                dao.upsertItem(item)
                val digest = MessageDigest.getInstance("SHA-256")
                if (append && offset > 0) {
                    tempFile.inputStream().use { old -> feedDigest(old, digest) }
                }
                val body = resp.body?.byteStream() ?: throw IOException("响应没有文件内容")
                var total = offset
                var lastSavedBytes = offset
                var lastSavedAt = now()
                FileOutputStream(tempFile, append).use { out ->
                    body.use { input ->
                        val buffer = ByteArray(STREAM_BUFFER)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            if (cancelRequested.contains(task.localId)) throw RestoreCancelled()
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            if (total + read > item.sizeBytes) {
                                tempFile.delete()
                                throw RestorePublishException(
                                    "HASH_MISMATCH",
                                    "下载内容超过清单大小，已丢弃残片，请重试",
                                    false,
                                )
                            }
                            out.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            total += read
                            if (total - lastSavedBytes >= PROGRESS_BYTES || now() - lastSavedAt >= 500) {
                                out.flush()
                                if (cancelRequested.contains(task.localId)) throw RestoreCancelled()
                                item = item.copy(receivedBytes = total)
                                dao.upsertItem(item)
                                notifyTask(task.localId)
                                lastSavedBytes = total
                                lastSavedAt = now()
                            }
                        }
                    }
                    out.flush()
                    out.fd.sync()
                }
                if (total != item.sizeBytes) {
                    item = item.copy(receivedBytes = total)
                    dao.upsertItem(item)
                    throw IOException("下载未完成，已保留可继续的字节")
                }
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (actual != item.sha256) {
                    tempFile.delete()
                    item = item.copy(receivedBytes = 0, etag = null)
                    dao.upsertItem(item)
                    throw RestorePublishException(
                        "HASH_MISMATCH",
                        "保存未通过原文件完整性校验，已丢弃下载内容，请重试",
                        false,
                    )
                }
            }
        } finally {
            if (currentCall === call) currentCall = null
        }
        item = item.copy(receivedBytes = item.sizeBytes, state = RestoreItemState.RUNNING.name)
        dao.upsertItem(item)
        notifyTask(task.localId)
        return publishVerified(task, item, tempFile)
    }

    private suspend fun publishVerified(
        task: RestoreTaskEntity,
        original: RestoreItemEntity,
        tempFile: File,
    ): RestoreItemEntity {
        var row = original.copy(
            state = RestoreItemState.RUNNING.name,
            receivedBytes = original.sizeBytes,
            errorCode = null,
            errorMessage = null,
        )
        val outcome = publisher.publish(tempFile, row, task.albumName) { pending ->
            row = row.copy(pendingUri = pending)
            dao.upsertItem(row)
        }
        row = when (outcome) {
            is RestorePublishOutcome.Saved -> row.copy(
                state = RestoreItemState.SAVED.name,
                savedUri = outcome.uri,
                localMediaStoreId = outcome.mediaStoreId,
                pendingUri = null,
                errorCode = null,
                errorMessage = null,
            )
            is RestorePublishOutcome.AlreadyExists -> row.copy(
                state = RestoreItemState.ALREADY_EXISTS.name,
                savedUri = outcome.uri,
                localMediaStoreId = outcome.mediaStoreId,
                pendingUri = null,
                errorCode = null,
                errorMessage = null,
            )
            is RestorePublishOutcome.Conflict -> row.copy(
                state = RestoreItemState.CONFLICT.name,
                pendingUri = null,
                errorCode = "LOCAL_NAME_CONFLICT",
                errorMessage = outcome.reason,
            )
        }
        dao.upsertItem(row)
        if (row.state == RestoreItemState.SAVED.name || row.state == RestoreItemState.ALREADY_EXISTS.name) {
            tempFile.delete()
        }
        if (row.state == RestoreItemState.SAVED.name) {
            _savedRevision.value = _savedRevision.value + 1L
        }
        notifyTask(task.localId)
        return row
    }

    private suspend fun finalizeTask(taskId: String) {
        val task = dao.getTask(taskId) ?: return
        if (cancelRequested.remove(taskId)) {
            cleanupUnpublished(taskId, task.orderedItems)
            return
        }
        val states = task.orderedItems.map { RestoreItemState.valueOf(it.state) }
        val allSuccess = states.isNotEmpty() && states.all { it.isSuccessful }
        val anySuccess = states.any { it.isSuccessful }
        val finalState = when {
            allSuccess -> RestoreTaskState.COMPLETED
            anySuccess -> RestoreTaskState.PARTIAL
            else -> RestoreTaskState.FAILED
        }
        dao.updateTask(
            taskId,
            finalState.name,
            if (finalState == RestoreTaskState.COMPLETED) null else "有些项目未保存成功，可查看原因后重试",
            now(),
        )
        if (finalState == RestoreTaskState.COMPLETED) cleanupTaskDirectory(taskId)
        notifyTask(taskId)
    }

    private suspend fun abortRemaining(taskId: String, code: String, message: String) {
        val task = dao.getTask(taskId) ?: return
        val changed = task.orderedItems.map {
            if (it.state == RestoreItemState.PENDING.name || it.state == RestoreItemState.RUNNING.name) {
                it.copy(state = RestoreItemState.FAILED.name, errorCode = code, errorMessage = message)
            } else it
        }
        db.withTransaction { dao.upsertItems(changed) }
        finalizeTask(taskId)
    }

    private suspend fun cleanupUnpublished(taskId: String, items: List<RestoreItemEntity>) {
        for (item in items) {
            if (item.state != RestoreItemState.SAVED.name) publisher.discardPending(item.pendingUri)
        }
        cleanupTaskDirectory(taskId)
    }

    private fun cleanupTaskDirectory(taskId: String) {
        runCatching { File(cacheRoot, taskId).deleteRecursively() }
    }

    private suspend fun notifyTask(taskId: String, overrideText: String? = null) {
        val task = dao.getTask(taskId) ?: return
        val progress = restoreProgress(task.orderedItems)
        val active = RestoreTaskState.valueOf(task.task.state) == RestoreTaskState.RUNNING
        val current = task.orderedItems.firstOrNull { it.state == RestoreItemState.RUNNING.name }
        val text = overrideText ?: when {
            current != null -> "${current.originalName} · ${progress.saved + progress.alreadyExists}/${progress.total} 项已到手机"
            else -> "已保存 ${progress.saved} · 已存在 ${progress.alreadyExists} · 失败 ${progress.failed} / 共 ${progress.total} 项"
        }
        _notification.value = RestoreNotificationState(
            active = active,
            taskId = taskId,
            title = "保存到手机 · ${task.task.albumName}",
            text = text,
            progress = if (active) progress.percent else null,
        )
    }

    private fun publishNotification(task: RestoreTaskWithItems) {
        val progress = restoreProgress(task.orderedItems)
        _notification.value = RestoreNotificationState(
            active = true,
            taskId = task.task.localId,
            title = "保存到手机 · ${task.task.albumName}",
            text = "已保存 ${progress.saved} · 已存在 ${progress.alreadyExists} · 失败 ${progress.failed} / 共 ${progress.total} 项",
            progress = progress.percent,
        )
    }

    private fun codeOf(e: Exception): String = when (e) {
        is RestorePublishException -> e.code
        is ApiException -> e.code
        else -> "RESTORE_FAILED"
    }

    private fun restoreErrorMessage(e: Exception): String = when (e) {
        is RestorePublishException -> e.message
        is ApiException -> if (e.code == "LIBRARY_MEDIA_UNAVAILABLE" || e.code == "NOT_FOUND") {
            "服务器上这个原文件已不可读取，请刷新在线图集后重试"
        } else if (e.isAuthentication) {
            "访问令牌无效或已失效，请到设置更新后重试"
        } else e.userMessage()
        is IOException -> "网络连接中断，下载进度已保留，可重试"
        else -> e.message?.takeIf { it.isNotBlank() } ?: "保存失败，请重试"
    }

    private fun sha256HexFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { feedDigest(it, digest) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun feedDigest(input: java.io.InputStream, digest: MessageDigest) {
        val buffer = ByteArray(STREAM_BUFFER)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) digest.update(buffer, 0, read)
        }
    }

    companion object {
        private const val MAX_ATTEMPTS = 4
        private const val STREAM_BUFFER = 64 * 1024
        private const val PROGRESS_BYTES = 512L * 1024L
        private val RETRY_DELAYS_MS = longArrayOf(1_000L, 2_000L, 4_000L)
    }
}
