package com.example.image_back.ui.online

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.os.StatFs
import com.example.image_back.AppContainer
import com.example.image_back.data.local.RestoreTaskWithItems
import com.example.image_back.data.media.OnlineMediaSession
import com.example.image_back.data.remote.ApiException
import com.example.image_back.data.remote.OnlineAlbumDto
import com.example.image_back.data.remote.OnlineAlbumMediaPageDto
import com.example.image_back.data.remote.toDomain
import com.example.image_back.data.remote.userMessage
import com.example.image_back.domain.OnlineAlbum
import com.example.image_back.domain.OnlineFailure
import com.example.image_back.domain.OnlineFailureKind
import com.example.image_back.domain.OnlineMedia
import com.example.image_back.domain.OnlineSaveOrigin
import com.example.image_back.domain.OnlineSaveRequest
import com.example.image_back.domain.ApiProfile
import com.example.image_back.domain.RestoreTaskState
import com.example.image_back.domain.hasEnoughRestoreSpace
import com.example.image_back.domain.restoreSpaceRequirement
import com.example.image_back.transfer.RestorePublishException
import com.example.image_back.util.formatBytes
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class OnlineLibraryUiState(
    /** null while not checked yet; false means no saved profile/token. */
    val configured: Boolean? = null,
    val serverBaseUrl: String? = null,
    val albumsLoading: Boolean = false,
    val albumsRefreshing: Boolean = false,
    val albumsLoaded: Boolean = false,
    val albums: List<OnlineAlbum> = emptyList(),
    val albumsCursor: String? = null,
    val albumsLoadingMore: Boolean = false,
    val albumsError: OnlineFailure? = null,
    val selectedAlbumId: String? = null,
    val selectedAlbum: OnlineAlbum? = null,
    val media: List<OnlineMedia> = emptyList(),
    val mediaLoading: Boolean = false,
    val mediaRefreshing: Boolean = false,
    val mediaLoadingMore: Boolean = false,
    val mediaCursor: String? = null,
    val mediaError: OnlineFailure? = null,
    val previewMediaId: String? = null,
    val preparingSave: Boolean = false,
    val saveConfirmation: OnlineSaveRequest? = null,
    val confirmingSave: Boolean = false,
    val restore: RestoreTaskWithItems? = null,
    val mediaSession: OnlineMediaSession? = null,
) {
    val previewMedia: OnlineMedia?
        get() = previewMediaId?.let { id -> media.firstOrNull { it.mediaId == id } }

    val visibleRestore: RestoreTaskWithItems?
        get() = restore?.takeIf {
            it.task.serverBaseUrl == serverBaseUrl &&
                runCatching { RestoreTaskState.valueOf(it.task.state) }.getOrNull()?.isActive == true
        }
}

/**
 * State holder for the online-only server library. It never reads MediaStore
 * to fill the catalogue; the separately persisted RestoreEngine is the only
 * path that may write a verified original into the system gallery.
 */
class OnlineLibraryViewModel(private val container: AppContainer) : ViewModel() {
    private val api = container.api
    private val settings = container.settingsStore
    private val _state = MutableStateFlow(OnlineLibraryUiState())
    val state: StateFlow<OnlineLibraryUiState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var albumsJob: Job? = null
    private var mediaJob: Job? = null
    private var prepareSaveJob: Job? = null

    init {
        viewModelScope.launch {
            container.settingsRevision.drop(1).collect {
                albumsJob?.cancel()
                mediaJob?.cancel()
                prepareSaveJob?.cancel()
                _state.update {
                    OnlineLibraryUiState(
                        restore = it.restore,
                    )
                }
            }
        }
        viewModelScope.launch {
            container.database.restoreDao().observeActive().collect { task ->
                _state.update { it.copy(restore = task) }
            }
        }
    }

    /** Called each time the online tab becomes the visible top-level page. */
    fun onVisible() {
        val current = _state.value
        if (current.selectedAlbumId == null) {
            refreshAlbums(showSpinner = !current.albumsLoaded)
        } else {
            refreshCurrentAlbum(showSpinner = current.media.isEmpty())
        }
    }

    fun refreshAlbums(showSpinner: Boolean = false) {
        albumsJob?.cancel()
        albumsJob = viewModelScope.launch {
            val current = _state.value
            _state.update {
                it.copy(
                    albumsLoading = showSpinner && it.albums.isEmpty(),
                    albumsRefreshing = !showSpinner || it.albums.isNotEmpty(),
                    albumsError = null,
                )
            }
            var profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            }
            if (profile == null) {
                val savedBase = runCatching { settings.currentBaseUrl() }.getOrNull()
                if (!savedBase.isNullOrBlank()) {
                    // Keystore/DataStore can be briefly unavailable while the
                    // activity resumes from a runtime-permission dialog. One
                    // short retry avoids a false "not configured" screen.
                    delay(150)
                    profile = runCatching { settings.currentProfile() }.getOrNull()
                }
            }
            if (profile == null) {
                val savedBase = runCatching { settings.currentBaseUrl() }.getOrNull()
                if (!savedBase.isNullOrBlank()) {
                    // A base may exist while the device-protected token cannot
                    // currently be decrypted. Do not misreport that as "never
                    // configured"; tell the user to re-save credentials.
                    _state.update {
                        it.copy(
                            configured = true,
                            serverBaseUrl = savedBase,
                            albumsLoading = false,
                            albumsRefreshing = false,
                            albumsLoadingMore = false,
                            albums = emptyList(),
                            albumsLoaded = false,
                            albumsError = OnlineFailure(
                                OnlineFailureKind.AUTH,
                                "无法读取已保存的访问令牌。请到设置重新验证并保存访问令牌后再试。",
                                retryable = false,
                            ),
                            mediaSession = null,
                        )
                    }
                    return@launch
                }
                _state.update {
                    it.copy(
                        configured = false,
                        serverBaseUrl = null,
                        albumsLoading = false,
                        albumsRefreshing = false,
                        albumsLoaded = false,
                        albums = emptyList(),
                        albumsCursor = null,
                        albumsError = null,
                        mediaSession = null,
                        selectedAlbumId = null,
                        selectedAlbum = null,
                        media = emptyList(),
                        previewMediaId = null,
                        saveConfirmation = null,
                    )
                }
                return@launch
            }
            try {
                val session = container.onlineMediaSessions.forProfile(profile)
                val page = api.getOnlineAlbums(profile, limit = PAGE_LIMIT)
                val albums = page.items.map { it.toDomain(api, profile) }
                requireUniqueAlbums(albums)
                if (_state.value.serverBaseUrl == null || _state.value.serverBaseUrl == profile.baseUrl) {
                    _state.update {
                        it.copy(
                            configured = true,
                            serverBaseUrl = profile.baseUrl,
                            albums = albums,
                            albumsCursor = page.nextCursor,
                            albumsLoaded = true,
                            albumsError = null,
                            albumsLoading = false,
                            albumsRefreshing = false,
                            albumsLoadingMore = false,
                            mediaSession = session,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failure = e.toOnlineFailure(rootListing = true)
                _state.update {
                    it.copy(
                        configured = true,
                        serverBaseUrl = profile.baseUrl,
                        albumsLoading = false,
                        albumsRefreshing = false,
                        albumsLoadingMore = false,
                        albumsError = failure,
                        // A revoked token must not leave previously loaded
                        // private metadata on screen. A temporary network error
                        // may leave the already observed in-memory snapshot,
                        // clearly covered by the error banner.
                        albums = if (failure.kind == OnlineFailureKind.AUTH) emptyList() else it.albums,
                        media = if (failure.kind == OnlineFailureKind.AUTH) emptyList() else it.media,
                        mediaSession = if (failure.kind == OnlineFailureKind.AUTH) null else it.mediaSession,
                    )
                }
            }
        }
    }

    fun loadMoreAlbums() {
        val current = _state.value
        if (current.albumsLoading || current.albumsRefreshing || current.albumsLoadingMore) return
        val cursor = current.albumsCursor ?: return
        albumsJob = viewModelScope.launch {
            _state.update { it.copy(albumsLoadingMore = true, albumsError = null) }
            val profile = currentProfileOrMessage() ?: run {
                _state.update { it.copy(albumsLoadingMore = false) }
                return@launch
            }
            try {
                val page = api.getOnlineAlbums(profile, limit = PAGE_LIMIT, cursor = cursor)
                val incoming = page.items.map { it.toDomain(api, profile) }
                requireUniqueAlbums(incoming)
                if (_state.value.serverBaseUrl != profile.baseUrl) return@launch
                _state.update { s ->
                    val known = s.albums.map { it.albumId }.toSet()
                    s.copy(
                        albums = s.albums + incoming.filter { it.albumId !in known },
                        albumsCursor = page.nextCursor,
                        albumsLoadingMore = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(albumsLoadingMore = false, albumsError = e.toOnlineFailure(rootListing = true))
                }
            }
        }
    }

    fun openAlbum(album: OnlineAlbum) {
        albumsJob?.cancel()
        mediaJob?.cancel()
        prepareSaveJob?.cancel()
        _state.update {
            it.copy(
                selectedAlbumId = album.albumId,
                selectedAlbum = album,
                media = emptyList(),
                mediaLoading = true,
                mediaRefreshing = false,
                mediaLoadingMore = false,
                mediaCursor = null,
                mediaError = null,
                previewMediaId = null,
                saveConfirmation = null,
                preparingSave = false,
            )
        }
        mediaJob = viewModelScope.launch {
            val profile = currentProfileOrMessage() ?: run {
                _state.update { it.copy(mediaLoading = false) }
                return@launch
            }
            try {
                val page = api.getOnlineAlbumMedia(profile, album.albumId, limit = MEDIA_PAGE_LIMIT)
                val result = page.toUi(profile, album.albumId)
                if (_state.value.selectedAlbumId != album.albumId) return@launch
                _state.update {
                    it.copy(
                        selectedAlbum = result.album,
                        media = result.items,
                        mediaCursor = page.nextCursor,
                        mediaLoading = false,
                        mediaError = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_state.value.selectedAlbumId != album.albumId) return@launch
                _state.update {
                    it.copy(
                        mediaLoading = false,
                        mediaError = e.toOnlineFailure(rootListing = false),
                        media = if (e is ApiException && e.isAuthentication) emptyList() else it.media,
                    )
                }
            }
        }
    }

    fun refreshCurrentAlbum(showSpinner: Boolean = false) {
        val albumId = _state.value.selectedAlbumId ?: return
        mediaJob?.cancel()
        prepareSaveJob?.cancel()
        mediaJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    mediaLoading = showSpinner && it.media.isEmpty(),
                    mediaRefreshing = !showSpinner || it.media.isNotEmpty(),
                    mediaError = null,
                    preparingSave = false,
                )
            }
            val profile = currentProfileOrMessage() ?: run {
                _state.update { it.copy(mediaLoading = false, mediaRefreshing = false) }
                return@launch
            }
            try {
                val page = api.getOnlineAlbumMedia(profile, albumId, limit = MEDIA_PAGE_LIMIT)
                val result = page.toUi(profile, albumId)
                if (_state.value.selectedAlbumId != albumId) return@launch
                val stillHasPreview = result.items.any { it.mediaId == _state.value.previewMediaId }
                _state.update {
                    it.copy(
                        selectedAlbum = result.album,
                        media = result.items,
                        mediaCursor = page.nextCursor,
                        mediaLoading = false,
                        mediaRefreshing = false,
                        mediaError = null,
                        previewMediaId = if (stillHasPreview) it.previewMediaId else null,
                        saveConfirmation = if (it.saveConfirmation?.origin == OnlineSaveOrigin.ALBUM) null else it.saveConfirmation,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_state.value.selectedAlbumId != albumId) return@launch
                _state.update {
                    it.copy(
                        mediaLoading = false,
                        mediaRefreshing = false,
                        mediaError = e.toOnlineFailure(rootListing = false),
                        media = if (e is ApiException && e.isAuthentication) emptyList() else it.media,
                    )
                }
            }
        }
    }

    fun loadMoreMedia() {
        val current = _state.value
        val albumId = current.selectedAlbumId ?: return
        if (current.mediaLoading || current.mediaRefreshing || current.mediaLoadingMore) return
        val cursor = current.mediaCursor ?: return
        mediaJob = viewModelScope.launch {
            _state.update { it.copy(mediaLoadingMore = true, mediaError = null) }
            val profile = currentProfileOrMessage() ?: run {
                _state.update { it.copy(mediaLoadingMore = false) }
                return@launch
            }
            try {
                val page = api.getOnlineAlbumMedia(profile, albumId, limit = MEDIA_PAGE_LIMIT, cursor = cursor)
                val result = page.toUi(profile, albumId)
                if (_state.value.selectedAlbumId != albumId) return@launch
                _state.update { s ->
                    val known = s.media.map { it.mediaId }.toSet()
                    s.copy(
                        media = s.media + result.items.filter { it.mediaId !in known },
                        mediaCursor = page.nextCursor,
                        mediaLoadingMore = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    if (it.selectedAlbumId != albumId) it else it.copy(
                        mediaLoadingMore = false,
                        mediaError = e.toOnlineFailure(rootListing = false),
                    )
                }
            }
        }
    }

    fun closeAlbum() {
        albumsJob?.cancel()
        mediaJob?.cancel()
        prepareSaveJob?.cancel()
        _state.update {
            it.copy(
                selectedAlbumId = null,
                selectedAlbum = null,
                media = emptyList(),
                mediaLoading = false,
                mediaRefreshing = false,
                mediaLoadingMore = false,
                mediaCursor = null,
                mediaError = null,
                previewMediaId = null,
                preparingSave = false,
                saveConfirmation = null,
                confirmingSave = false,
            )
        }
    }

    fun openPreview(mediaId: String) {
        if (_state.value.media.none { it.mediaId == mediaId }) return
        _state.update { it.copy(previewMediaId = mediaId) }
    }

    fun closePreview() {
        _state.update {
            it.copy(
                previewMediaId = null,
                saveConfirmation = if (it.saveConfirmation?.origin == OnlineSaveOrigin.SINGLE) null else it.saveConfirmation,
            )
        }
    }

    fun requestSaveSingle(media: OnlineMedia) {
        val current = _state.value
        val album = current.selectedAlbum ?: return
        if (current.preparingSave || current.confirmingSave) return
        _state.update {
            it.copy(
                saveConfirmation = OnlineSaveRequest(
                    albumId = album.albumId,
                    albumName = album.name,
                    origin = OnlineSaveOrigin.SINGLE,
                    items = listOf(media),
                ),
            )
        }
    }

    /** Fetches every metadata page first so the confirmation is a complete fixed manifest. */
    fun requestSaveAlbum() {
        val current = _state.value
        val albumId = current.selectedAlbumId ?: return
        val albumName = current.selectedAlbum?.name ?: return
        if (current.preparingSave || current.confirmingSave) return
        if (current.saveConfirmation != null) return
        prepareSaveJob?.cancel()
        prepareSaveJob = viewModelScope.launch {
            _state.update { it.copy(preparingSave = true, mediaError = null) }
            val profile = currentProfileOrMessage() ?: run {
                _state.update { it.copy(preparingSave = false) }
                return@launch
            }
            try {
                val all = ArrayList<OnlineMedia>()
                val seen = HashSet<String>()
                var cursor: String? = null
                var pages = 0
                do {
                    val page = api.getOnlineAlbumMedia(profile, albumId, limit = MEDIA_PAGE_LIMIT, cursor = cursor)
                    val result = page.toUi(profile, albumId)
                    for (media in result.items) {
                        if (!seen.add(media.mediaId)) {
                            throw ApiException("INVALID_RESPONSE", 200, "在线图集分页返回了重复媒体", false)
                        }
                        all += media
                    }
                    val next = page.nextCursor
                    if (isRepeatedPaginationCursor(cursor, next)) {
                        throw ApiException("INVALID_RESPONSE", 200, "在线图集分页游标没有前进", false)
                    }
                    cursor = next
                    pages++
                    if (pages > MAX_SNAPSHOT_PAGES) {
                        throw ApiException("INVALID_RESPONSE", 200, "在线图集分页超过安全上限", false)
                    }
                } while (cursor != null)
                if (_state.value.selectedAlbumId != albumId) return@launch
                if (all.isEmpty()) {
                    _messages.tryEmit("这个在线图集当前没有可保存的项目")
                    return@launch
                }
                _state.update {
                    it.copy(
                        saveConfirmation = OnlineSaveRequest(
                            albumId = albumId,
                            albumName = albumName,
                            origin = OnlineSaveOrigin.ALBUM,
                            items = all,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ApiException && e.isAuthentication) {
                    _state.update { it.copy(mediaSession = null) }
                }
                _messages.tryEmit("准备保存清单失败：${e.onlineMessage()}")
            } finally {
                _state.update { it.copy(preparingSave = false) }
            }
        }
    }

    fun dismissSaveConfirmation() {
        if (_state.value.confirmingSave) return
        _state.update { it.copy(saveConfirmation = null) }
    }

    /**
     * Called only after the user confirmed the dialog and, on old Android
     * versions, granted write permission. Enqueue is persisted before FGS start.
     */
    fun confirmSave() {
        val current = _state.value
        val request = current.saveConfirmation ?: return
        if (current.confirmingSave || current.preparingSave) return
        val required = restoreSpaceRequirement(request)
        val available = availableStorageBytes()
        if (available == null) {
            _messages.tryEmit("无法确认手机可用存储空间，请稍后重试。")
            return
        }
        if (!hasEnoughRestoreSpace(available, request)) {
            _messages.tryEmit(
                "手机可用空间不足：保存至少需要约 ${formatBytes(required)}（含最大原文件的临时写入空间），" +
                    "当前可用 ${formatBytes(available)}。请释放空间后再试。",
            )
            return
        }
        _state.update { it.copy(confirmingSave = true) }
        viewModelScope.launch {
            val profile = try {
                settings.currentProfile()
            } catch (_: Exception) {
                null
            }
            if (profile == null) {
                _state.update { it.copy(confirmingSave = false) }
                _messages.tryEmit("请先保存服务器地址和访问令牌")
                return@launch
            }
            try {
                container.restoreEngine.enqueue(profile, request)
                _state.update { it.copy(confirmingSave = false, saveConfirmation = null) }
                container.startRestores()
                _messages.tryEmit("已开始保存到手机，可在“在线图库”查看进度；完成后结果记入“日志”")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(confirmingSave = false) }
                _messages.tryEmit(e.onlineMessage())
            }
        }
    }

    fun retryRestore(taskId: String) {
        viewModelScope.launch {
            try {
                container.restoreEngine.retryFailed(taskId)
                container.startRestores()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.tryEmit(e.onlineMessage())
            }
        }
    }

    fun resumeRestore(taskId: String) {
        viewModelScope.launch {
            try {
                container.restoreEngine.resumePaused(taskId)
                container.startRestores()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.tryEmit(e.onlineMessage())
            }
        }
    }

    fun cancelRestore(taskId: String) {
        viewModelScope.launch {
            try {
                container.restoreEngine.cancelTask(taskId)
            } catch (e: Exception) {
                _messages.tryEmit(e.onlineMessage())
            }
        }
    }

    fun dismissRestore(taskId: String) {
        viewModelScope.launch {
            try {
                container.restoreEngine.dismissTask(taskId)
            } catch (e: Exception) {
                _messages.tryEmit(e.onlineMessage())
            }
        }
    }

    private suspend fun currentProfileOrMessage(): ApiProfile? {
        val profile = try {
            settings.currentProfile()
        } catch (_: Exception) {
            null
        }
        if (profile == null) _messages.tryEmit("请先在设置中保存服务器地址和访问令牌")
        return profile
    }

    private fun availableStorageBytes(): Long? = runCatching {
        val dir = container.appContext.getExternalFilesDir(null) ?: container.appContext.filesDir
        StatFs(dir.absolutePath).availableBytes
    }.getOrNull()

    private fun OnlineAlbumMediaPageDto.toUi(profile: ApiProfile, expectedAlbumId: String): PageResult {
        if (album.albumId != expectedAlbumId) {
            throw ApiException("INVALID_RESPONSE", 200, "在线图集分页响应对应的不是当前图集", false)
        }
        val mappedAlbum = album.toDomain(api, profile)
        val mappedItems = items.map { it.toDomain(api, profile) }
        if (mappedItems.map { it.mediaId }.distinct().size != mappedItems.size) {
            throw ApiException("INVALID_RESPONSE", 200, "在线图集媒体分页内有重复项", false)
        }
        return PageResult(mappedAlbum, mappedItems)
    }

    private fun requireUniqueAlbums(albums: List<OnlineAlbum>) {
        if (albums.map { it.albumId }.distinct().size != albums.size) {
            throw ApiException("INVALID_RESPONSE", 200, "在线图集分页返回了重复图集", false)
        }
    }

    private data class PageResult(val album: OnlineAlbum, val items: List<OnlineMedia>)

    companion object {
        private const val PAGE_LIMIT = 50
        private const val MEDIA_PAGE_LIMIT = 60
        private const val MAX_SNAPSHOT_PAGES = 1000
    }
}

/**
 * A null nextCursor is the normal terminal page, including when the first page
 * already contains the whole album. Only a repeated non-null token is a loop.
 */
internal fun isRepeatedPaginationCursor(previous: String?, next: String?): Boolean =
    next != null && next == previous

private fun Throwable.onlineMessage(): String = when (this) {
    is RestorePublishException -> message
    is ApiException -> when (code) {
        "LIBRARY_ALBUM_UNAVAILABLE", "LIBRARY_MEDIA_UNAVAILABLE", "NOT_FOUND" ->
            "服务端对象已不可用，请刷新在线图库后重试"
        "RESTORE_BUSY", "EMPTY_SAVE", "INVALID_SAVE_LIST" -> message
        else -> userMessage()
    }
    is IOException -> "网络连接中断或服务不可达，请检查局域网后重试"
    else -> message?.takeIf { it.isNotBlank() } ?: "操作未完成，请重试"
}

private fun Throwable.toOnlineFailure(rootListing: Boolean): OnlineFailure = when (this) {
    is ApiException -> when {
        isAuthentication -> OnlineFailure(
            OnlineFailureKind.AUTH,
            "访问令牌无效或已失效，请到设置更新访问令牌",
            retryable = false,
        )
        code == "INVALID_RESPONSE" -> OnlineFailure(
            OnlineFailureKind.INCOMPATIBLE,
            "服务响应格式不兼容，请确认后端版本与在线图库接口",
            retryable = false,
        )
        rootListing && httpStatus == 404 -> OnlineFailure(
            OnlineFailureKind.INCOMPATIBLE,
            "当前后端尚未提供在线图库接口，请先更新服务端",
            retryable = false,
        )
        code == "LIBRARY_ALBUM_UNAVAILABLE" || code == "LIBRARY_MEDIA_UNAVAILABLE" ||
            (!rootListing && httpStatus == 404) -> OnlineFailure(
            OnlineFailureKind.UNAVAILABLE,
            "服务端原文件或图集已不可读取，请刷新后重试",
            retryable = true,
        )
        httpStatus >= 500 -> OnlineFailure(
            OnlineFailureKind.SERVER,
            "服务器暂时不可用，请稍后重试",
            retryable = true,
        )
        else -> OnlineFailure(
            OnlineFailureKind.OTHER,
            message.ifBlank { "在线图库请求未完成，请重试" },
            retryable,
        )
    }
    is UnknownHostException -> OnlineFailure(
        OnlineFailureKind.NETWORK,
        "找不到服务器地址，请检查局域网、IP 或域名后重试",
    )
    is ConnectException -> OnlineFailure(
        OnlineFailureKind.NETWORK,
        "无法连接服务器，请确认后端已启动并与手机在同一局域网",
    )
    is SocketTimeoutException -> OnlineFailure(
        OnlineFailureKind.NETWORK,
        "连接服务器超时，请检查局域网后重试",
    )
    is IOException -> OnlineFailure(
        OnlineFailureKind.NETWORK,
        "网络不可用或连接中断，请检查局域网后重试",
    )
    else -> OnlineFailure(
        OnlineFailureKind.OTHER,
        message?.takeIf { it.isNotBlank() } ?: "在线图库请求未完成，请重试",
    )
}
