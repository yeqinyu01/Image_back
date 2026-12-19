package com.example.image_back.ui.logs

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.image_back.AppContainer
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
    val logs: List<LogDto> = emptyList(),
    val nextCursor: String? = null,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasLoaded: Boolean = false,
    val error: String? = null,
    val selectionMode: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val deleting: Boolean = false,
)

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
    }

    private suspend fun reloadForSettings() {
        loadJob?.cancel()
        val profile = try {
            settings.currentProfile()
        } catch (_: Exception) {
            null
        }
        _state.update {
            if (profile == null) LogsUiState(serverReady = false)
            else it.copy(serverReady = true, logs = emptyList(), nextCursor = null, hasLoaded = false, error = null)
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
                    s.copy(
                        logs = page.logs.distinctBy { it.id },
                        nextCursor = page.nextCursor,
                        loading = false,
                        hasLoaded = true,
                        error = null,
                        selectedIds = s.selectedIds.intersect(page.logs.map { it.id }.toSet()),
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
                        logs = (cur.logs + page.logs).distinctBy { it.id },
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

    fun deleteOne(id: String) {
        if (_state.value.deleting) return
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
                        logs = s.logs.filterNot { it.id == id },
                        selectedIds = s.selectedIds - id,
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
        viewModelScope.launch {
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            } ?: return@launch
            _state.update { it.copy(deleting = true) }
            val removed = HashSet<String>()
            var failed: Throwable? = null
            try {
                for (batch in ids.chunked(BATCH_SIZE)) {
                    val result = api.deleteLogsBatch(profile, batch)
                    removed += result.deletedIds
                    removed += result.notFoundIds
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = e
            }
            _state.update { cur ->
                cur.copy(
                    deleting = false,
                    logs = cur.logs.filterNot { it.id in removed },
                    selectedIds = cur.selectedIds - removed,
                    selectionMode = if (failed == null) false else cur.selectionMode,
                )
            }
            if (failed != null) {
                _messages.tryEmit("已删除 ${removed.size} 条；其余未完成：${failed.userMessage()}")
                refresh()
            } else {
                _messages.tryEmit("已删除 ${removed.size} 条日志；备份文件和备份状态未改变")
            }
        }
    }

    companion object {
        private const val TAG = "LogsViewModel"
        private const val PAGE_SIZE = 30
        private const val BATCH_SIZE = 500
    }
}
