package com.example.image_back.ui.media

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.image_back.AppContainer
import com.example.image_back.data.media.BackendNotConfiguredException
import com.example.image_back.data.media.MediaUnreadableException
import com.example.image_back.data.remote.ApiException
import com.example.image_back.data.remote.userMessage
import com.example.image_back.domain.AlbumSummary
import com.example.image_back.domain.BackupStatus
import com.example.image_back.domain.FingerprintedMedia
import com.example.image_back.domain.LocalOperationState
import com.example.image_back.domain.MediaItem
import com.example.image_back.domain.QuantityPlan
import com.example.image_back.domain.SelectionPlanner
import com.example.image_back.domain.ServerBackupState
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class BackupFilter(val label: String) {
    ALL("全部"),
    BLUE("未备份"),
    GREEN("已备份"),
}

data class MediaStatusMeta(
    val syncing: Boolean = false,
    val fromCache: Boolean = false,
    val error: String? = null,
    val lastAttemptAt: Long? = null,
    val progressLabel: String? = null,
)

enum class QuantityStep {
    INPUT,
    CHECKING,
    PREVIEW,
    NO_CANDIDATES,
}

data class QuantityDialogState(
    val step: QuantityStep = QuantityStep.INPUT,
    val input: String = "",
    val plan: QuantityPlan? = null,
    val error: String? = null,
    val progressLabel: String? = null,
    val busy: Boolean = false,
)

data class ActiveUpload(
    val operationLocalId: String,
    val localState: LocalOperationState,
    val label: String,
    val progressPercent: Int?,
    val verifiedCount: Int,
    val enabledCount: Int,
)

sealed interface MediaEvent {
    data class ShowMessage(val message: String) : MediaEvent
    data object OpenTasks : MediaEvent
}

data class MediaUiState(
    val permission: MediaPermissionSnapshot = MediaPermissionSnapshot(MediaAccess.NONE, false, false),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val albums: List<AlbumSummary> = emptyList(),
    val allItems: List<MediaItem> = emptyList(),
    val loadError: String? = null,
    val albumName: String? = null,
    val albumItems: List<MediaItem> = emptyList(),
    val visibleItems: List<MediaItem> = emptyList(),
    val albumMissing: Boolean = false,
    val fingerprints: Map<String, FingerprintedMedia> = emptyMap(),
    val statuses: Map<String, BackupStatus> = emptyMap(),
    val statusMeta: MediaStatusMeta = MediaStatusMeta(),
    val filter: BackupFilter = BackupFilter.ALL,
    val selectionMode: Boolean = false,
    val selectedKeys: Set<String> = emptySet(),
    val busyPreparing: Boolean = false,
    val preparingLabel: String? = null,
    val quantity: QuantityDialogState? = null,
    val serverReady: Boolean = false,
    val activeUploads: Map<String, ActiveUpload> = emptyMap(),
) {
    val selectedItems: List<MediaItem>
        get() = albumItems.filter { it.key in selectedKeys }

    val selectedBytes: Long
        get() = selectedItems.sumOf { fingerprints[it.key]?.byteCount ?: it.sizeBytes }
}

class MediaViewModel(
    private val container: AppContainer,
) : ViewModel() {
    private val source = container.mediaSource
    private val fingerprints = container.fingerprintService
    private val statusRepo = container.statusRepository
    private val operations = container.operationRepository
    private val settings = container.settingsStore

    private val _state = MutableStateFlow(MediaUiState())
    val state: StateFlow<MediaUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<MediaEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<MediaEvent> = _events.asSharedFlow()

    private var loadJob: Job? = null
    private var quantityJob: Job? = null
    private var backupJob: Job? = null
    private val syncMutex = Mutex()

    init {
        viewModelScope.launch {
            container.settingsRevision.collectLatest {
                refreshServerReadiness()
                val current = _state.value
                if (current.albumName != null) {
                    reloadAlbumCache(current.albumName)
                    if (_state.value.serverReady && _state.value.albumItems.isNotEmpty()) {
                        syncStatuses(computeMissing = false)
                    }
                }
            }
        }
        viewModelScope.launch {
            val seenTerminal = HashSet<String>()
            var firstEmission = true
            operations.operations.collect { list ->
                val now = System.currentTimeMillis()
                val progress = HashMap<String, ActiveUpload>()
                for (opWithItems in list) {
                    val localState = try {
                        LocalOperationState.valueOf(opWithItems.operation.localState)
                    } catch (_: Exception) {
                        continue
                    }
                    if (localState in setOf(
                            LocalOperationState.PREPARING,
                            LocalOperationState.UPLOADING,
                            LocalOperationState.WAITING_REMOTE,
                            LocalOperationState.PAUSED_USER,
                            LocalOperationState.PAUSED_SYSTEM,
                        )
                    ) {
                        for (item in opWithItems.items) {
                            if (item.action == null && localState != LocalOperationState.PREPARING) continue
                            val pct = if (item.sizeBytes > 0) {
                                ((item.receivedBytes.toDouble() / item.sizeBytes) * 100.0).toInt().coerceIn(0, 100)
                            } else null
                            val label = when {
                                localState == LocalOperationState.PAUSED_USER -> "已暂停"
                                localState == LocalOperationState.PAUSED_SYSTEM -> "系统已暂停"
                                localState == LocalOperationState.PREPARING -> "准备中"
                                localState == LocalOperationState.WAITING_REMOTE ||
                                    item.serverItemState == "REPLICATING" || item.serverItemState == "DONE" ->
                                    if (item.serverItemState == "DONE") "已上传，等待刷新" else "等待服务器校验"
                                item.uploadState == "UPLOADING" -> "上传中 ${pct ?: 0}%"
                                else -> "排队中"
                            }
                            progress["${item.albumName}\u0000${item.originalName}\u0000${item.sha256}"] = ActiveUpload(
                                operationLocalId = opWithItems.operation.localId,
                                localState = localState,
                                label = label,
                                progressPercent = if (localState == LocalOperationState.UPLOADING ||
                                    localState == LocalOperationState.WAITING_REMOTE
                                ) pct else null,
                                verifiedCount = item.verifiedCount,
                                enabledCount = item.enabledCount,
                            )
                        }
                    } else if (localState == LocalOperationState.TERMINAL) {
                        if (seenTerminal.add(opWithItems.operation.localId) && !firstEmission &&
                            _state.value.albumName == opWithItems.operation.albumName
                        ) {
                            viewModelScope.launch { syncStatuses(computeMissing = false) }
                        }
                    }
                }
                firstEmission = false
                _state.update { it.copy(activeUploads = progress) }
            }
        }
    }

    /** Called on every Activity onResume: refresh MediaStore and cached status. */
    fun onAppResumed() {
        val snapshot = MediaPermissions.inspect(container.appContext)
        val previous = _state.value.permission
        _state.update { it.copy(permission = snapshot) }
        if (!snapshot.canReadAnything) {
            loadJob?.cancel()
            _state.value = MediaUiState(permission = snapshot)
            refreshServerReadinessAsync()
            return
        }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            refreshServerReadiness()
            val loaded = reloadMetadata(showLoading = _state.value.allItems.isEmpty())
            if (loaded) {
                val name = _state.value.albumName
                if (name != null && !_state.value.albumMissing) syncStatuses(computeMissing = false)
            }
        }
    }

    /** Explicit permission result callback. */
    fun onPermissionResult() = onAppResumed()

    private suspend fun refreshServerReadiness() {
        val profile = try {
            settings.currentProfile()
        } catch (_: Exception) {
            null
        }
        _state.update { it.copy(serverReady = profile != null) }
    }

    private fun refreshServerReadinessAsync() {
        viewModelScope.launch { refreshServerReadiness() }
    }

    fun refreshAlbums() {
        val snapshot = MediaPermissions.inspect(container.appContext)
        _state.update { it.copy(permission = snapshot, refreshing = true, loadError = null) }
        if (!snapshot.canReadAnything) {
            _state.value = MediaUiState(permission = snapshot)
            return
        }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            refreshServerReadiness()
            reloadMetadata(showLoading = false)
            _state.update { it.copy(refreshing = false) }
        }
    }

    private suspend fun reloadMetadata(showLoading: Boolean): Boolean {
        if (showLoading) _state.update { it.copy(loading = true, loadError = null) }
        return try {
            val items = source.loadReadableMedia()
            val albums = SelectionPlanner.albums(items)
            val current = _state.value
            val name = current.albumName
            val albumItems = if (name != null) SelectionPlanner.browseOrder(items.filter { it.albumName == name }) else emptyList()
            val missing = name != null && albums.none { it.name == name }
            val cachedFp = if (name != null) fingerprints.cachedFor(albumItems) else emptyMap()
            val cachedStatuses = if (name != null && !albums.none { it.name == name }) {
                statusRepo.cachedStatuses(name, cachedFp.values.toList())
            } else {
                emptyMap()
            }
            val meta = if (name != null) {
                current.statusMeta.copy(
                    fromCache = cachedStatuses.isNotEmpty(),
                    error = null,
                    progressLabel = null,
                )
            } else {
                MediaStatusMeta()
            }
            _state.update {
                recomputeVisible(
                    it.copy(
                        loading = false,
                        albums = albums,
                        allItems = items,
                        albumItems = albumItems,
                        albumMissing = missing,
                        fingerprints = cachedFp,
                        statuses = cachedStatuses,
                        statusMeta = meta,
                        loadError = null,
                        selectedKeys = if (missing) emptySet() else it.selectedKeys,
                    ),
                )
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    loading = false,
                    refreshing = false,
                    loadError = "读取系统媒体库失败：${e.userMessage()}",
                )
            }
            false
        }
    }

    fun openAlbum(name: String) {
        val current = _state.value
        val albumItems = SelectionPlanner.browseOrder(current.allItems.filter { it.albumName == name })
        _state.update {
            recomputeVisible(
                it.copy(
                    albumName = name,
                    albumItems = albumItems,
                    albumMissing = current.albums.none { a -> a.name == name },
                    filter = BackupFilter.ALL,
                    selectionMode = false,
                    selectedKeys = emptySet(),
                    quantity = null,
                    fingerprints = emptyMap(),
                    statuses = emptyMap(),
                    statusMeta = MediaStatusMeta(),
                    preparingLabel = null,
                ),
            )
        }
        viewModelScope.launch {
            refreshServerReadiness()
            reloadAlbumCache(name)
            if (_state.value.serverReady && _state.value.albumItems.isNotEmpty()) {
                // A newly restored online item has bytes and metadata from the
                // system gallery but may not have a local fingerprint row yet.
                // Compute only the missing/changed entries so the saved object
                // can be confirmed by the server's existing status rules
                // instead of staying neutral grey until a manual sync.
                syncStatuses(computeMissing = true)
            }
        }
    }

    private suspend fun reloadAlbumCache(name: String) {
        val items = _state.value.albumItems
        val cachedFp = fingerprints.cachedFor(items)
        val cached = statusRepo.cachedStatuses(name, cachedFp.values.toList())
        _state.update {
            if (it.albumName != name) return@update it
            recomputeVisible(
                it.copy(
                    fingerprints = cachedFp,
                    statuses = cached,
                    albumMissing = it.albums.none { a -> a.name == name },
                    statusMeta = MediaStatusMeta(fromCache = cached.isNotEmpty()),
                    selectionMode = false,
                    selectedKeys = emptySet(),
                ),
            )
        }
    }

    fun closeAlbum() {
        loadJob?.cancel()
        quantityJob?.cancel()
        _state.update {
            recomputeVisible(
                it.copy(
                    albumName = null,
                    albumItems = emptyList(),
                    albumMissing = false,
                    fingerprints = emptyMap(),
                    statuses = emptyMap(),
                    statusMeta = MediaStatusMeta(),
                    filter = BackupFilter.ALL,
                    selectionMode = false,
                    selectedKeys = emptySet(),
                    quantity = null,
                ),
            )
        }
    }

    fun setFilter(filter: BackupFilter) {
        _state.update { recomputeVisible(it.copy(filter = filter, selectedKeys = emptySet())) }
    }

    fun refreshCurrentAlbum() {
        val name = _state.value.albumName ?: return
        loadJob?.cancel()
        quantityJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(refreshing = true, loadError = null) }
            refreshServerReadiness()
            val ok = reloadMetadata(showLoading = false)
            if (ok && _state.value.albumName == name && !_state.value.albumMissing) {
                syncStatuses(computeMissing = true)
            }
            _state.update { it.copy(refreshing = false) }
        }
    }

    fun syncAllNow() {
        if (_state.value.albumName == null) return
        if (_state.value.statusMeta.syncing) return
        loadJob?.cancel()
        loadJob = viewModelScope.launch { syncStatuses(computeMissing = true) }
    }

    private suspend fun syncStatuses(computeMissing: Boolean) {
        val name = _state.value.albumName ?: return
        syncMutex.withLock {
            if (_state.value.albumName != name) return
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            }
            if (profile == null) {
                _state.update {
                    if (it.albumName != name) it else it.copy(
                        serverReady = false,
                        statusMeta = it.statusMeta.copy(syncing = false, progressLabel = null),
                    )
                }
                return
            }
            _state.update {
                if (it.albumName != name) it else it.copy(
                    serverReady = true,
                    statusMeta = it.statusMeta.copy(syncing = true, error = null, progressLabel = "正在核对原文件指纹…"),
                )
            }
            val items = _state.value.albumItems
            val fps = HashMap(_state.value.fingerprints)
            var unreadable = 0
            var fingerprintError: String? = null
            if (computeMissing) {
                var computed = 0
                val missing = items.filter { item ->
                    val fp = fps[item.key]
                    fp == null || fp.media.dateModifiedMs != item.dateModifiedMs || fp.media.sizeBytes != item.sizeBytes
                }
                for ((index, item) in missing.withIndex()) {
                    try {
                        val fresh = fingerprints.compute(item)
                        fps[item.key] = fresh
                    } catch (e: MediaUnreadableException) {
                        unreadable++
                        if (fingerprintError == null) fingerprintError = e.message
                    }
                    computed++
                    if (index % 8 == 0 || index == missing.lastIndex) {
                        _state.update { s ->
                            if (s.albumName != name) s
                            else s.copy(
                                fingerprints = fps.toMap(),
                                statusMeta = s.statusMeta.copy(
                                    progressLabel = "正在计算原文件指纹 $computed/${missing.size}",
                                ),
                            )
                        }
                    }
                }
                _state.update { it.copy(fingerprints = fps.toMap()) }
            }
            val fpsList = items.mapNotNull { item ->
                fps[item.key]?.takeIf {
                    it.media.dateModifiedMs == item.dateModifiedMs && it.media.sizeBytes == item.sizeBytes
                }
            }
            if (fpsList.isEmpty()) {
                _state.update {
                    if (it.albumName != name) it else it.copy(
                        statusMeta = it.statusMeta.copy(
                            syncing = false,
                            progressLabel = null,
                            error = fingerprintError ?: if (computeMissing) "没有可读取的原文件" else null,
                        ),
                    )
                }
                return
            }
            _state.update {
                if (it.albumName != name) it else it.copy(
                    statusMeta = it.statusMeta.copy(progressLabel = "正在向服务器确认 ${fpsList.size} 项状态…"),
                )
            }
            val outcome = statusRepo.syncOrCached(name, fpsList)
            if (_state.value.albumName != name) return
            val merged = _state.value.statuses.toMutableMap()
            if (outcome.fromCache) {
                outcome.statuses.forEach { (key, value) -> merged[key] = value }
            } else if (outcome.error == null) {
                fpsList.forEach { fm ->
                    merged[fm.media.key] = outcome.statuses[fm.media.key] ?: BackupStatus(
                        state = ServerBackupState.UNKNOWN,
                        verifiedCount = 0,
                        enabledCount = 0,
                        lastConfirmedAt = null,
                        conflict = false,
                    )
                }
            }
            // Drop statuses for media that are no longer in this album snapshot.
            val keys = _state.value.albumItems.map { it.key }.toSet()
            merged.keys.retainAll(keys)
            val err = when {
                outcome.error != null -> outcome.error.userMessage()
                unreadable > 0 -> "${fingerprintError ?: "有 $unreadable 项原文件无法读取"}；已跳过读取失败的项目"
                else -> null
            }
            _state.update {
                if (it.albumName != name) it else recomputeVisible(
                    it.copy(
                        statuses = merged,
                        statusMeta = it.statusMeta.copy(
                            syncing = false,
                            fromCache = outcome.error != null,
                            error = err,
                            lastAttemptAt = System.currentTimeMillis(),
                            progressLabel = null,
                        ),
                    ),
                )
            }
        }
    }

    fun enterSelectionMode() {
        if (_state.value.albumItems.isEmpty()) return
        _state.update { it.copy(selectionMode = true, selectedKeys = emptySet()) }
    }

    fun exitSelectionMode() {
        if (_state.value.busyPreparing) return
        _state.update { it.copy(selectionMode = false, selectedKeys = emptySet()) }
    }

    fun toggleSelected(key: String) {
        val current = _state.value
        if (!current.selectionMode || current.busyPreparing) return
        if (current.albumItems.none { it.key == key }) return
        val next = current.selectedKeys.toMutableSet()
        if (!next.add(key)) next.remove(key)
        _state.update { it.copy(selectedKeys = next) }
    }

    /**
     * Manual confirmation entry. The UI has already shown the selected count,
     * total bytes and a confirmation dialog.
     */
    fun submitManualBackup() {
        val snapshot = _state.value
        val albumName = snapshot.albumName ?: return
        val selected = snapshot.selectedItems
        if (selected.isEmpty() || snapshot.busyPreparing) return
        backupJob?.cancel()
        backupJob = viewModelScope.launch {
            _state.update { it.copy(busyPreparing = true, preparingLabel = "正在核对所选原文件…") }
            try {
                val profile = settings.currentProfile() ?: throw BackendNotConfiguredException()
                _state.update { it.copy(serverReady = true) }
                val fp = HashMap(_state.value.fingerprints)
                var done = 0
                for (item in selected) {
                    val existing = fp[item.key]
                    if (existing == null ||
                        existing.media.dateModifiedMs != item.dateModifiedMs ||
                        existing.media.sizeBytes != item.sizeBytes
                    ) {
                        fp[item.key] = fingerprints.compute(item)
                    }
                    done++
                    _state.update {
                        it.copy(
                            fingerprints = fp.toMap(),
                            preparingLabel = "正在计算原文件指纹 $done/${selected.size}",
                        )
                    }
                }
                _state.update { it.copy(preparingLabel = "正在保存备份任务…") }
                val chosen = selected.map { item ->
                    fp[item.key] ?: throw IOException("无法读取「${item.originalName}」的指纹")
                }
                operations.createManual(albumName, chosen)
                _state.update {
                    it.copy(
                        busyPreparing = false,
                        preparingLabel = null,
                        selectionMode = false,
                        selectedKeys = emptySet(),
                    )
                }
                container.startUploads()
                _events.emit(MediaEvent.OpenTasks)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busyPreparing = false, preparingLabel = null) }
                _events.emit(MediaEvent.ShowMessage(e.userMessage()))
                if (e is BackendNotConfiguredException) refreshServerReadinessAsync()
            }
        }
    }

    fun openQuantityDialog() {
        if (_state.value.albumItems.isEmpty()) return
        if (!_state.value.serverReady) {
            _events.tryEmit(MediaEvent.ShowMessage("请先在设置中配置服务器和访问令牌"))
            return
        }
        quantityJob?.cancel()
        _state.update { it.copy(quantity = QuantityDialogState()) }
    }

    fun updateQuantityInput(value: String) {
        if (value.length > 9) return
        if (value.any { !it.isDigit() }) return
        val q = _state.value.quantity ?: return
        if (q.busy) return
        _state.update { it.copy(quantity = q.copy(input = value, error = null)) }
    }

    fun dismissQuantityDialog() {
        if (_state.value.quantity?.busy == true) return
        quantityJob?.cancel()
        _state.update { it.copy(quantity = null) }
    }

    fun proceedQuantity() {
        val q = _state.value.quantity ?: return
        if (q.busy) return
        val n = q.input.trim().toIntOrNull()
        if (n == null || n <= 0) {
            _state.update { it.copy(quantity = q.copy(error = "请输入大于 0 的整数")) }
            return
        }
        val albumName = _state.value.albumName ?: return
        quantityJob?.cancel()
        quantityJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    quantity = q.copy(
                        step = QuantityStep.CHECKING,
                        busy = true,
                        error = null,
                        progressLabel = "准备核对当前图集…",
                    ),
                )
            }
            try {
                val profile = settings.currentProfile()
                    ?: throw BackendNotConfiguredException("请先在设置中配置服务器和访问令牌")
                _state.update { it.copy(serverReady = true) }
                syncMutex.withLock {
                    val allItems = _state.value.albumItems
                    if (allItems.isEmpty()) throw IOException("当前图集没有可读取的媒体")
                    val fp = HashMap(_state.value.fingerprints)
                    val missing = allItems.filter { item ->
                        val existing = fp[item.key]
                        existing == null ||
                            existing.media.dateModifiedMs != item.dateModifiedMs ||
                            existing.media.sizeBytes != item.sizeBytes
                    }
                    for ((index, item) in missing.withIndex()) {
                        _state.update {
                            it.copy(
                                quantity = it.quantity?.copy(
                                    progressLabel = "计算原文件指纹 ${index + 1}/${missing.size} · ${item.originalName}",
                                ),
                            )
                        }
                        fp[item.key] = fingerprints.compute(item)
                        if (index % 4 == 0 || index == missing.lastIndex) {
                            _state.update { it.copy(fingerprints = fp.toMap()) }
                        }
                    }
                    _state.update { it.copy(fingerprints = fp.toMap()) }
                    val fpsList = allItems.map { item ->
                        fp[item.key] ?: throw IOException("无法取得「${item.originalName}」的内容指纹")
                    }
                    _state.update {
                        it.copy(
                            statusMeta = it.statusMeta.copy(syncing = true, error = null),
                            quantity = it.quantity?.copy(progressLabel = "正在向服务器确认全部 ${fpsList.size} 项状态…"),
                        )
                    }
                    val outcome = statusRepo.syncOrCached(albumName, fpsList)
                    if (outcome.error != null) {
                        // Reflect the cached/last confirmed state, but never plan from unconfirmed data.
                        val merged = _state.value.statuses.toMutableMap()
                        outcome.statuses.forEach { (k, v) -> merged[k] = v }
                        _state.update {
                            it.copy(
                                statuses = merged,
                                statusMeta = it.statusMeta.copy(
                                    syncing = false,
                                    fromCache = true,
                                    error = outcome.error.userMessage(),
                                    lastAttemptAt = System.currentTimeMillis(),
                                ),
                            )
                        }
                        throw outcome.error
                    }
                    val merged = _state.value.statuses.toMutableMap()
                    fpsList.forEach { fm ->
                        merged[fm.media.key] = outcome.statuses[fm.media.key] ?: BackupStatus(
                            state = ServerBackupState.UNKNOWN,
                            verifiedCount = 0,
                            enabledCount = 0,
                            lastConfirmedAt = null,
                            conflict = false,
                        )
                    }
                    val keys = allItems.map { it.key }.toSet()
                    merged.keys.retainAll(keys)
                    _state.update {
                        recomputeVisible(
                            it.copy(
                                statuses = merged,
                                statusMeta = it.statusMeta.copy(
                                    syncing = false,
                                    fromCache = false,
                                    error = null,
                                    lastAttemptAt = System.currentTimeMillis(),
                                    progressLabel = null,
                                ),
                            ),
                        )
                    }
                    val unknownCount = allItems.count { merged[it.key]?.state == ServerBackupState.UNKNOWN }
                    if (unknownCount > 0) {
                        _state.update {
                            it.copy(
                                quantity = it.quantity?.copy(
                                    step = QuantityStep.INPUT,
                                    busy = false,
                                    progressLabel = null,
                                    error = "有 $unknownCount 项状态尚未确认，本次没有创建任务。请稍后重试。",
                                ),
                            )
                        }
                        return@withLock
                    }
                    if (merged.values.any { it.state == ServerBackupState.UNAVAILABLE }) {
                        _state.update {
                            it.copy(
                                quantity = it.quantity?.copy(
                                    step = QuantityStep.INPUT,
                                    busy = false,
                                    progressLabel = null,
                                    error = "后端还没有可用的备份目录，请联系管理员配置后再试",
                                ),
                            )
                        }
                        return@withLock
                    }
                    val plan = SelectionPlanner.plan(n, allItems.asSequence(), merged, albumName)
                    _state.update {
                        it.copy(
                            quantity = it.quantity?.copy(
                                step = if (plan.candidateCount == 0) QuantityStep.NO_CANDIDATES else QuantityStep.PREVIEW,
                                busy = false,
                                plan = plan,
                                progressLabel = null,
                                error = null,
                            ),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val currentQ = _state.value.quantity ?: return@launch
                _state.update {
                    it.copy(
                        statusMeta = it.statusMeta.copy(syncing = false, progressLabel = null),
                        quantity = currentQ.copy(
                            step = QuantityStep.INPUT,
                            busy = false,
                            progressLabel = null,
                            error = e.userMessage(),
                        ),
                    )
                }
            }
        }
    }

    fun backToQuantityInput() {
        val q = _state.value.quantity ?: return
        if (q.busy) return
        _state.update { it.copy(quantity = q.copy(step = QuantityStep.INPUT, error = null, plan = null)) }
    }

    fun confirmQuantity() {
        val q = _state.value.quantity ?: return
        val plan = q.plan ?: return
        if (q.step != QuantityStep.PREVIEW || q.busy || plan.chosen.isEmpty()) return
        val albumName = _state.value.albumName ?: return
        quantityJob?.cancel()
        quantityJob = viewModelScope.launch {
            _state.update { it.copy(quantity = q.copy(busy = true, error = null, progressLabel = "正在保存备份任务…")) }
            try {
                val fpMap = _state.value.fingerprints
                val chosen = plan.chosen.map { item ->
                    fpMap[item.key] ?: throw IOException("无法读取「${item.originalName}」的指纹")
                }
                operations.createQuantity(albumName, plan.requestedCount, chosen)
                _state.update {
                    it.copy(
                        quantity = null,
                        selectionMode = false,
                        selectedKeys = emptySet(),
                    )
                }
                container.startUploads()
                _events.emit(MediaEvent.OpenTasks)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        quantity = (it.quantity ?: q).copy(
                            busy = false,
                            progressLabel = null,
                            error = e.userMessage(),
                        ),
                    )
                }
            }
        }
    }

    fun requestVerification(mediaId: String) {
        viewModelScope.launch {
            try {
                val verificationId = statusRepo.requestVerification(mediaId)
                _events.emit(MediaEvent.ShowMessage("已提交服务器复核，结果将在日志中说明"))
                // Results are asynchronous. Refresh the single item's status after a short wait.
                val deadline = System.currentTimeMillis() + 8_000
                while (System.currentTimeMillis() < deadline) {
                    val result = try {
                        statusRepo.verificationResult(verificationId)
                    } catch (_: Exception) {
                        null
                    }
                    if (result?.state == "COMPLETED") break
                    kotlinx.coroutines.delay(1_000)
                }
                syncStatuses(computeMissing = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.emit(MediaEvent.ShowMessage(e.userMessage()))
            }
        }
    }

    private fun recomputeVisible(s: MediaUiState): MediaUiState {
        val visible = when (s.filter) {
            BackupFilter.ALL -> s.albumItems
            BackupFilter.BLUE -> s.albumItems.filter { s.statuses[it.key]?.state == ServerBackupState.BLUE }
            BackupFilter.GREEN -> s.albumItems.filter { s.statuses[it.key]?.state == ServerBackupState.GREEN }
        }
        return s.copy(visibleItems = visible)
    }

}
