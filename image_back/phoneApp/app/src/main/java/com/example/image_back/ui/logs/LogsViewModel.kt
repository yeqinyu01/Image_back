package com.example.image_back.ui.logs

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.image_back.AppContainer
import com.example.image_back.data.local.RestoreTaskWithItems
import com.example.image_back.data.remote.ApiException
import com.example.image_back.data.remote.LogDto
import com.example.image_back.data.remote.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LogsUiState(
    val serverReady: Boolean = false,
    val serverLogs: List<LogDto> = emptyList(),
    val finishedSaves: List<RestoreTaskWithItems> = emptyList(),
    val nextCursor: String? = null,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasLoaded: Boolean = false,
    val error: String? = null,
    val selectionMode: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val deleting: Boolean = false,
) {
    /** Server backup logs and terminal phone saves share one newest-first list. */
    val logs: List<LogEntry> get() = mergeLogEntries(serverLogs, finishedSaves)
}

class LogsViewModel(private val container: AppContainer) : ViewModel() {
    private val api = container.api
    private val settings = container.settingsStore
    private val _state = MutableStateFlow(LogsUiState())
    val state: StateFlow<LogsUiState> = _state.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()
    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            container.settingsRevision.collectLatest { reloadForSettings() }
        }
        viewModelScope.launch {
            container.database.restoreDao().observeFinished().collect { finished ->
                _state.update { current ->
                    val keys = mergeLogEntries(current.serverLogs, finished).map { it.id }.toSet()
                    current.copy(
                        finishedSaves = finished,
                        selectedIds = current.selectedIds.intersect(keys),
                    )
                }
            }
        }
    }

    private suspend fun reloadForSettings() {
        loadJob?.cancel()
        val profile = try {
            settings.currentProfile()
        } catch (_: Exception) {
            null
        }
        _state.update {
            if (profile == null) {
                LogsUiState(serverReady = false, finishedSaves = it.finishedSaves)
            } else {
                it.copy(
                    serverReady = true,
                    serverLogs = emptyList(),
                    nextCursor = null,
                    hasLoaded = false,
                    error = null,
                    selectionMode = false,
                    selectedIds = emptySet(),
                )
            }
        }
        if (profile != null && _state.value.hasLoaded.not()) {
            // Do not fetch until the Logs tab becomes visible.
        }
    }

    fun onVisible() {
        if (_state.value.deleting) return
        viewModelScope.launch {
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            }
            if (profile == null) {
                _state.update { it.copy(serverReady = false) }
                return@launch
            }
            _state.update { it.copy(serverReady = true) }
            if (_state.value.loading) return@launch
            loadFirst()
        }
    }

    fun refresh() {
        viewModelScope.launch {
            if (_state.value.loading || _state.value.deleting) return@launch
            loadFirst()
        }
    }

    private suspend fun loadFirst() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            }
            if (profile == null) {
                _state.update { it.copy(serverReady = false, loading = false) }
                return@launch
            }
            _state.update { it.copy(loading = true, error = null, serverReady = true) }
            try {
                val page = api.getLogs(profile, PAGE_SIZE, null)
                _state.update { s ->
                    val keys = (page.logs.map { serverLogKey(it.id) } +
                        s.finishedSaves.map { saveLogKey(it.task.localId) }).toSet()
                    s.copy(
                        serverLogs = page.logs.distinctBy { it.id },
                        nextCursor = page.nextCursor,
                        loading = false,
                        hasLoaded = true,
                        error = null,
                        selectedIds = s.selectedIds.intersect(keys),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "读取日志首页失败", e)
                _state.update { it.copy(loading = false, hasLoaded = true, error = e.userMessage()) }
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        val cursor = s.nextCursor ?: return
        if (s.loadingMore || s.loading || s.deleting) return
        viewModelScope.launch {
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            } ?: return@launch
            _state.update { it.copy(loadingMore = true, error = null) }
            try {
                val page = api.getLogs(profile, PAGE_SIZE, cursor)
                _state.update { cur ->
                    cur.copy(
                        serverLogs = (cur.serverLogs + page.logs).distinctBy { it.id },
                        nextCursor = page.nextCursor,
                        loadingMore = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "加载更多日志失败", e)
                _state.update { it.copy(loadingMore = false, error = e.userMessage()) }
            }
        }
    }

    fun enterSelection() {
        if (_state.value.deleting) return
        _state.update { it.copy(selectionMode = true, selectedIds = emptySet()) }
    }

    fun exitSelection() {
        if (_state.value.deleting) return
        _state.update { it.copy(selectionMode = false, selectedIds = emptySet()) }
    }

    fun toggleSelected(id: String) {
        val s = _state.value
        if (!s.selectionMode || s.deleting) return
        val next = s.selectedIds.toMutableSet()
        if (!next.add(id)) next.remove(id)
        _state.update { it.copy(selectedIds = next) }
    }

    fun selectAllLoaded() {
        val s = _state.value
        if (!s.selectionMode || s.deleting) return
        _state.update { it.copy(selectedIds = s.logs.map { log -> log.id }.toSet()) }
    }

    fun deleteOne(key: String) {
        if (_state.value.deleting) return
        val taskId = saveTaskIdFromKey(key)
        if (taskId != null) {
            viewModelScope.launch {
                _state.update { it.copy(deleting = true) }
                try {
                    container.restoreEngine.dismissTask(taskId)
                    _state.update { s ->
                        s.copy(
                            deleting = false,
                            finishedSaves = s.finishedSaves.filterNot { it.task.localId == taskId },
                            selectedIds = s.selectedIds - key,
                        )
                    }
                    _messages.tryEmit("保存日志已删除；手机里的文件和其他日志未改变")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { it.copy(deleting = false) }
                    _messages.tryEmit(e.userMessage())
                }
            }
            return
        }
        val id = serverLogIdFromKey(key) ?: return
        viewModelScope.launch {
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            } ?: return@launch
            _state.update { it.copy(deleting = true) }
            try {
                try {
                    api.deleteLog(profile, id)
                } catch (e: ApiException) {
                    if (e.code != "NOT_FOUND" && e.httpStatus != 404) throw e
                }
                _state.update { s ->
                    s.copy(
                        deleting = false,
                        serverLogs = s.serverLogs.filterNot { it.id == id },
                        selectedIds = s.selectedIds - key,
                    )
                }
                _messages.tryEmit("日志已删除；备份文件和备份状态未改变")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(deleting = false) }
                _messages.tryEmit(e.userMessage())
            }
        }
    }

    fun deleteSelected() {
        val s = _state.value
        if (s.deleting || s.selectedIds.isEmpty()) return
        val ids = s.logs.map { it.id }.filter { it in s.selectedIds }
            .ifEmpty { s.selectedIds.toList() }
        val taskIds = ids.mapNotNull { saveTaskIdFromKey(it) }
        val serverIds = ids.mapNotNull { serverLogIdFromKey(it) }
        viewModelScope.launch {
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            }
            _state.update { it.copy(deleting = true) }
            val removedKeys = HashSet<String>()
            val removedServerIds = HashSet<String>()
            var failed: Throwable? = null
            for (taskId in taskIds) {
                try {
                    container.restoreEngine.dismissTask(taskId)
                    removedKeys += saveLogKey(taskId)
                    _state.update { cur ->
                        cur.copy(
                            finishedSaves = cur.finishedSaves.filterNot { it.task.localId == taskId },
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = e
                    break
                }
            }
            if (failed == null && serverIds.isNotEmpty()) {
                if (profile == null) {
                    failed = ApiException("UNAUTHENTICATED", 401, "请先保存服务器地址和访问令牌", false)
                } else {
                    try {
                        for (batch in serverIds.chunked(BATCH_SIZE)) {
                            val result = api.deleteLogsBatch(profile, batch)
                            removedServerIds += result.deletedIds
                            removedServerIds += result.notFoundIds
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed = e
                    }
                }
            }
            removedKeys += removedServerIds.map { serverLogKey(it) }
            _state.update { cur ->
                cur.copy(
                    deleting = false,
                    serverLogs = cur.serverLogs.filterNot { it.id in removedServerIds },
                    selectedIds = cur.selectedIds - removedKeys,
                    selectionMode = if (failed == null) false else cur.selectionMode,
                )
            }
            if (failed != null) {
                _messages.tryEmit("已删除 ${removedKeys.size} 条；其余未完成：${failed.userMessage()}")
                refresh()
            } else {
                _messages.tryEmit("已删除 ${removedKeys.size} 条日志；文件和备份状态未改变")
            }
        }
    }

    fun retrySave(taskId: String) {
        if (_state.value.deleting) return
        viewModelScope.launch {
            try {
                container.restoreEngine.retryFailed(taskId)
                container.startRestores()
                _messages.tryEmit("已重试未完成的保存项，可在“在线图库”查看进度")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.tryEmit(e.userMessage())
            }
        }
    }

    companion object {
        private const val TAG = "LogsViewModel"
        private const val PAGE_SIZE = 30
        private const val BATCH_SIZE = 500
    }
}
