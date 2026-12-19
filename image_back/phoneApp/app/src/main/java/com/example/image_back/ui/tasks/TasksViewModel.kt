package com.example.image_back.ui.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.image_back.AppContainer
import com.example.image_back.data.local.PendingOperationWithItems
import com.example.image_back.data.remote.userMessage
import com.example.image_back.domain.LocalOperationState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TasksUiState(
    val operations: List<PendingOperationWithItems> = emptyList(),
    val stoppingIds: Set<String> = emptySet(),
    val currentServerBaseUrl: String? = null,
)

class TasksViewModel(private val container: AppContainer) : ViewModel() {
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    val state: StateFlow<TasksUiState> = combine(
        container.operationRepository.operations,
        container.uploadEngine.stoppingIds,
        container.settingsStore.serverBaseUrl,
    ) { operations, stopping, base ->
        TasksUiState(operations, stopping, base)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TasksUiState())

    fun requestStop(localId: String) {
        viewModelScope.launch { container.uploadEngine.requestUserStop(localId) }
    }

    fun resume(localId: String) {
        viewModelScope.launch {
            try {
                container.resumeOperation(localId)
            } catch (e: Exception) {
                _messages.tryEmit(e.userMessage())
            }
        }
    }

    fun retry(localId: String) {
        viewModelScope.launch {
            try {
                val source = container.operationRepository.get(localId) ?: return@launch
                val local = LocalOperationState.valueOf(source.operation.localState)
                if (local == LocalOperationState.FAILED && source.operation.serverOperationId == null) {
                    if (container.operationRepository.resetFailedLocal(localId)) container.startUploads()
                    return@launch
                }
                val includeAll = local == LocalOperationState.FAILED && source.operation.serverOperationId != null
                val newId = container.operationRepository.createRetry(localId, includeAllItems = includeAll)
                if (newId == null) {
                    _messages.tryEmit("这条任务没有可重试的项目")
                } else {
                    container.startUploads()
                    _messages.tryEmit("已创建新的重试任务")
                }
            } catch (e: Exception) {
                _messages.tryEmit(e.userMessage())
            }
        }
    }

    fun removeLocal(localId: String) {
        viewModelScope.launch {
            if (container.operationRepository.deleteLocal(localId)) {
                _messages.tryEmit("已移除本地任务记录")
            }
        }
    }
}
