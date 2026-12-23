package com.example.image_back.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.image_back.AppContainer
import com.example.image_back.data.remote.ApiException
import com.example.image_back.data.remote.BackfillDto
import com.example.image_back.data.remote.BackfillUpdateRequest
import com.example.image_back.data.remote.userMessage
import com.example.image_back.domain.AddressResult
import com.example.image_back.domain.ApiProfile
import com.example.image_back.domain.ServerAddress
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class TestKind {
    SUCCESS,
    INVALID,
    UNREACHABLE,
    AUTH,
    INCOMPATIBLE,
    ERROR,
}

data class ConnectionTest(
    val kind: TestKind,
    val message: String,
)

data class SettingsUiState(
    val host: String = "",
    val port: String = "",
    val tokenInput: String = "",
    val hasStoredToken: Boolean = false,
    val configuredBaseUrl: String? = null,
    val testing: Boolean = false,
    val saving: Boolean = false,
    val test: ConnectionTest? = null,
    val backfill: BackfillDto? = null,
    val backfillLoading: Boolean = false,
    val backfillSaving: Boolean = false,
    val backfillError: String? = null,
    val backfillDeletingMediaId: String? = null,
    val backfillDeleteError: String? = null,
    val selectedStartAt: Long? = null,
    val userPickedTime: Boolean = false,
)

class SettingsViewModel(private val container: AppContainer) : ViewModel() {
    private val settings = container.settingsStore
    private val api = container.api
    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()
    private var backfillJob: Job? = null

    init {
        viewModelScope.launch {
            val base = try {
                settings.currentBaseUrl()
            } catch (_: Exception) {
                null
            }
            val hasToken = try {
                settings.hasStoredToken.first()
            } catch (_: Exception) {
                false
            }
            val parsed = ServerAddress.parseStored(base)
            _state.update {
                it.copy(
                    host = parsed?.first ?: "",
                    port = parsed?.second ?: "",
                    hasStoredToken = hasToken,
                    configuredBaseUrl = base,
                )
            }
        }
    }

    fun onHostChanged(value: String) {
        if (_state.value.testing || _state.value.saving) return
        _state.update { it.copy(host = value, test = null) }
    }

    fun onPortChanged(value: String) {
        if (_state.value.testing || _state.value.saving) return
        if (value.length <= 5 && value.all { it.isDigit() }) {
            _state.update { it.copy(port = value, test = null) }
        }
    }

    fun onTokenChanged(value: String) {
        if (_state.value.testing || _state.value.saving) return
        _state.update { it.copy(tokenInput = value, test = null) }
    }

    private fun normalizedOrError(token: String?): Pair<String, String>? {
        val state = _state.value
        return when (val result = ServerAddress.normalize(state.host, state.port)) {
            is AddressResult.Invalid -> {
                _state.update { it.copy(test = ConnectionTest(TestKind.INVALID, result.message)) }
                null
            }
            is AddressResult.Valid -> result.baseUrl to token.orEmpty()
        }
    }

    private suspend fun currentTokenOrNull(): String? {
        val entered = _state.value.tokenInput.trim()
        if (entered.isNotEmpty()) return entered
        return try {
            settings.tokenForTestOrNull()
        } catch (_: Exception) {
            null
        }
    }

    fun testConnection() {
        val state = _state.value
        if (state.testing || state.saving) return
        when (val result = ServerAddress.normalize(state.host, state.port)) {
            is AddressResult.Invalid -> {
                _state.update { it.copy(test = ConnectionTest(TestKind.INVALID, result.message)) }
                return
            }
            is AddressResult.Valid -> Unit
        }
        viewModelScope.launch {
            val base = (ServerAddress.normalize(_state.value.host, _state.value.port) as? AddressResult.Valid)?.baseUrl
                ?: return@launch
            val token = currentTokenOrNull()
            if (token == null) {
                _state.update {
                    it.copy(test = ConnectionTest(TestKind.INVALID, "请先输入访问令牌"))
                }
                return@launch
            }
            _state.update { it.copy(testing = true, test = null) }
            val test = validateConnection(base, token)
            _state.update { it.copy(testing = false, test = test) }
        }
    }

    /**
     * Saving always reruns /health and an authenticated lightweight request.
     * A failed check never overwrites the previously saved working settings.
     */
    fun saveServer() {
        val state = _state.value
        if (state.testing || state.saving || state.backfillDeletingMediaId != null) return
        val normalized = when (val result = ServerAddress.normalize(state.host, state.port)) {
            is AddressResult.Invalid -> {
                _state.update { it.copy(test = ConnectionTest(TestKind.INVALID, result.message)) }
                return
            }
            is AddressResult.Valid -> result.baseUrl
        }
        viewModelScope.launch {
            val token = currentTokenOrNull()
            if (token == null) {
                _state.update { it.copy(test = ConnectionTest(TestKind.INVALID, "请先输入访问令牌")) }
                return@launch
            }
            _state.update { it.copy(saving = true, test = null, backfillError = null) }
            val result = validateConnection(normalized, token)
            if (result.kind != TestKind.SUCCESS) {
                _state.update { it.copy(saving = false, test = result) }
                return@launch
            }
            try {
                val newToken = _state.value.tokenInput.trim().takeIf { it.isNotEmpty() }
                settings.saveTestedServer(normalized, newToken)
                val parsed = ServerAddress.parseStored(normalized)
                _state.update {
                    it.copy(
                        saving = false,
                        host = parsed?.first ?: it.host,
                        port = parsed?.second ?: it.port,
                        tokenInput = "",
                        hasStoredToken = true,
                        configuredBaseUrl = normalized,
                        test = ConnectionTest(TestKind.SUCCESS, "${result.message} · 设置已保存"),
                        backfill = null,
                        backfillDeleteError = null,
                        selectedStartAt = null,
                        userPickedTime = false,
                    )
                }
                container.notifySettingsChanged()
                backfillJob?.cancel()
                backfillJob = null
                loadBackfill()
                container.onAppForeground()
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        saving = false,
                        test = ConnectionTest(TestKind.ERROR, "已验证连接，但保存加密设置失败：${e.message ?: "未知错误"}"),
                    )
                }
            }
        }
    }

    private suspend fun validateConnection(baseUrl: String, token: String): ConnectionTest {
        val health = try {
            api.health(baseUrl)
        } catch (e: IOException) {
            return ConnectionTest(TestKind.UNREACHABLE, "地址不可达：${e.userMessage()}")
        } catch (e: ApiException) {
            return when {
                e.httpStatus == 404 -> ConnectionTest(TestKind.INCOMPATIBLE, "服务版本不兼容：未找到 v1 健康检查")
                e.httpStatus >= 500 -> ConnectionTest(TestKind.ERROR, "服务器暂时不可用：${e.userMessage()}")
                e.isAuthentication -> ConnectionTest(TestKind.AUTH, "认证失败：访问令牌无效或已失效")
                e.code == "INVALID_RESPONSE" -> ConnectionTest(TestKind.INCOMPATIBLE, "服务版本不兼容：健康检查响应格式无法识别")
                else -> ConnectionTest(TestKind.ERROR, "连接检查失败：${e.userMessage()}")
            }
        } catch (e: Exception) {
            return ConnectionTest(TestKind.UNREACHABLE, "地址不可达：${e.userMessage()}")
        }
        if (health.apiVersion != 1) {
            return ConnectionTest(TestKind.INCOMPATIBLE, "服务版本不兼容：需要 App API v1，服务返回 ${health.apiVersion ?: "未知版本"}")
        }
        if (!health.ready) {
            return ConnectionTest(TestKind.ERROR, "服务尚未就绪，请稍后重试")
        }
        return try {
            api.getBackfill(ApiProfile(baseUrl, token))
            ConnectionTest(TestKind.SUCCESS, "连接成功，令牌有效 · 服务版本 ${health.version.ifBlank { "v1" }}")
        } catch (e: IOException) {
            ConnectionTest(TestKind.UNREACHABLE, "地址不可达：${e.userMessage()}")
        } catch (e: ApiException) {
            when {
                e.isAuthentication -> ConnectionTest(TestKind.AUTH, "认证失败：访问令牌无效或已失效")
                e.httpStatus == 404 || e.code == "INVALID_RESPONSE" ->
                    ConnectionTest(TestKind.INCOMPATIBLE, "服务版本不兼容：认证接口或响应不符合 v1 约定")
                else -> ConnectionTest(TestKind.ERROR, "认证检查未通过：${e.userMessage()}")
            }
        } catch (e: Exception) {
            ConnectionTest(TestKind.ERROR, "认证检查未通过：${e.userMessage()}")
        }
    }

    fun clearServer() {
        if (_state.value.testing || _state.value.saving || _state.value.backfillDeletingMediaId != null) return
        viewModelScope.launch {
            backfillJob?.cancel()
            try {
                settings.clear()
                _state.update {
                    it.copy(
                        host = "",
                        port = "",
                        tokenInput = "",
                        hasStoredToken = false,
                        configuredBaseUrl = null,
                        test = null,
                        backfill = null,
                        backfillError = null,
                        backfillLoading = false,
                        backfillSaving = false,
                        backfillDeletingMediaId = null,
                        backfillDeleteError = null,
                        selectedStartAt = null,
                        userPickedTime = false,
                    )
                }
                container.notifySettingsChanged()
                container.onAppForeground()
            } catch (e: Exception) {
                _state.update { it.copy(test = ConnectionTest(TestKind.ERROR, "清除设置失败：${e.message}")) }
            }
        }
    }

    fun loadBackfill(quiet: Boolean = false) {
        if (backfillJob?.isActive == true) return
        backfillJob = viewModelScope.launch {
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            }
            if (profile == null) {
                _state.update { it.copy(backfill = null, backfillLoading = false) }
                return@launch
            }
            _state.update {
                if (quiet) it.copy(backfillError = null)
                else it.copy(backfillLoading = true, backfillError = null)
            }
            try {
                val dto = api.getBackfill(profile)
                _state.update { s ->
                    val selected = if (s.userPickedTime) s.selectedStartAt
                    else dto.startAt ?: dto.invalidatedStartAt ?: s.selectedStartAt
                    s.copy(
                        backfill = dto,
                        backfillLoading = false,
                        backfillError = null,
                        selectedStartAt = selected,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(backfillLoading = false, backfillError = e.userMessage()) }
            }
        }
    }

    fun onStartTimeSelected(ms: Long) {
        val s = _state.value
        if (s.backfillSaving) return
        _state.update { it.copy(selectedStartAt = ms, userPickedTime = true, backfillError = null) }
        if (s.backfill?.enabled == true) setBackfill(enabled = true, startAt = ms)
    }

    fun setBackfill(enabled: Boolean, startAt: Long? = _state.value.selectedStartAt) {
        val s = _state.value
        if (s.backfillSaving || s.backfillDeletingMediaId != null) return
        if (enabled && startAt == null) {
            _state.update { it.copy(backfillError = "请先选择日期和时间") }
            return
        }
        if (enabled && s.backfill?.invalidatedStartAt != null && startAt == s.backfill.invalidatedStartAt) {
            _state.update { it.copy(backfillError = "上一次补齐的时间已经失效，请先修改日期和时间再开启") }
            return
        }
        backfillJob?.cancel()
        backfillJob = viewModelScope.launch {
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            }
            if (profile == null) {
                _state.update { it.copy(backfillError = "请先保存服务器连接和访问令牌") }
                return@launch
            }
            _state.update { it.copy(backfillSaving = true, backfillError = null, backfillDeleteError = null) }
            try {
                val dto = api.updateBackfill(
                    profile,
                    BackfillUpdateRequest(
                        enabled = enabled,
                        startAt = if (startAt != null) startAt else s.selectedStartAt,
                    ),
                )
                _state.update { cur ->
                    cur.copy(
                        backfill = dto,
                        backfillSaving = false,
                        backfillError = null,
                        selectedStartAt = dto.startAt ?: dto.invalidatedStartAt ?: startAt ?: cur.selectedStartAt,
                        userPickedTime = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(backfillSaving = false, backfillError = e.userMessage()) }
            }
        }
    }

    /**
     * Delete one actionable old-file-backfill doubt. This excludes only that
     * media from future backfill; it does not delete backup files or logs.
     */
    fun deleteBackfillDoubtful(mediaId: String) {
        val s = _state.value
        if (s.testing || s.saving || s.backfillSaving || s.backfillDeletingMediaId != null) return
        backfillJob?.cancel()
        backfillJob = viewModelScope.launch {
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            }
            if (profile == null) {
                _state.update { it.copy(backfillDeleteError = "请先保存服务器连接和访问令牌") }
                return@launch
            }
            _state.update {
                it.copy(backfillDeletingMediaId = mediaId, backfillDeleteError = null)
            }
            try {
                val dto = api.deleteBackfillDoubtful(profile, mediaId)
                _state.update { cur ->
                    val selected = if (cur.userPickedTime) cur.selectedStartAt
                    else dto.startAt ?: dto.invalidatedStartAt ?: cur.selectedStartAt
                    cur.copy(
                        backfill = dto,
                        backfillDeletingMediaId = null,
                        backfillDeleteError = null,
                        selectedStartAt = selected,
                    )
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(backfillDeletingMediaId = null) }
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        backfillDeletingMediaId = null,
                        backfillDeleteError = "删除补齐疑惑失败：${e.userMessage()}",
                    )
                }
            }
        }
    }
}
