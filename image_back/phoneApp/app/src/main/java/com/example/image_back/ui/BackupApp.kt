package com.example.image_back.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.image_back.AppContainer
import com.example.image_back.domain.AppTab
import com.example.image_back.domain.LocalOperationState
import com.example.image_back.ui.logs.LogsScreen
import com.example.image_back.ui.logs.LogsViewModel
import com.example.image_back.ui.components.QingyunBackdrop
import com.example.image_back.ui.theme.LocalQingyunColors
import com.example.image_back.ui.media.AlbumDetailScreen
import com.example.image_back.ui.media.AlbumsScreen
import com.example.image_back.ui.media.MediaEvent
import com.example.image_back.ui.media.MediaPermissions
import com.example.image_back.ui.media.MediaViewModel
import com.example.image_back.ui.online.OnlineLibraryScreen
import com.example.image_back.ui.online.OnlineLibraryViewModel
import com.example.image_back.ui.settings.SettingsScreen
import com.example.image_back.ui.settings.SettingsViewModel
import com.example.image_back.ui.tasks.TasksScreen
import com.example.image_back.ui.tasks.TasksViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

@Composable
fun BackupApp(container: AppContainer) {
    val context = LocalContext.current
    val factory = remember(container) { AppViewModelFactory(container) }
    val mediaVm: MediaViewModel = viewModel(factory = factory)
    val tasksVm: TasksViewModel = viewModel(factory = factory)
    val logsVm: LogsViewModel = viewModel(factory = factory)
    val settingsVm: SettingsViewModel = viewModel(factory = factory)
    val onlineVm: OnlineLibraryViewModel = viewModel(factory = factory)

    val mediaState by mediaVm.state.collectAsStateWithLifecycle()
    val tasksState by tasksVm.state.collectAsStateWithLifecycle()
    val logsState by logsVm.state.collectAsStateWithLifecycle()
    val settingsState by settingsVm.state.collectAsStateWithLifecycle()
    val onlineState by onlineVm.state.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableStateOf(AppTab.ALBUMS) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { mediaVm.onPermissionResult() }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    var pendingLocalNetworkAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val localNetworkPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val pending = pendingLocalNetworkAction
        pendingLocalNetworkAction = null
        if (granted) {
            pending?.invoke()
        } else {
            scope.launch {
                snackbar.showSnackbar("未授予本地网络权限，无法访问局域网后端；请在系统设置中允许后重试。")
            }
        }
    }

    fun requestNotificationsIfNeeded() {
        if (MediaPermissions.requiresNotificationPrompt(context)) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val storageWritePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            requestNotificationsIfNeeded()
            onlineVm.confirmSave()
        } else {
            scope.launch {
                snackbar.showSnackbar("未授予存储写入权限，无法保存到手机；在线查看不受影响，可稍后重试。")
            }
        }
    }

    fun confirmOnlineSave() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            storageWritePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            requestNotificationsIfNeeded()
            onlineVm.confirmSave()
        }
    }

    /**
     * Android 17 (API 37) requires a runtime "local network" grant for plain
     * LAN HTTP, including the emulator's 10.0.2.2 host alias. Request it at
     * the moment the user tests or saves a connection; on older releases the
     * permission does not exist and the action runs directly.
     */
    fun withLocalNetworkPermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingLocalNetworkAction = action
            localNetworkPermissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            action()
        }
    }

    val openSettings: () -> Unit = {
        if (mediaState.albumName != null) mediaVm.closeAlbum()
        onlineVm.closeAlbum()
        tab = AppTab.SETTINGS
    }
    val openLogs: () -> Unit = {
        if (mediaState.albumName != null) mediaVm.closeAlbum()
        onlineVm.closeAlbum()
        tab = AppTab.LOGS
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val currentTab by rememberUpdatedState(tab)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                mediaVm.onAppResumed()
                if (currentTab == AppTab.ONLINE) {
                    withLocalNetworkPermission { onlineVm.onVisible() }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(mediaVm) {
        mediaVm.events.collect { event ->
            when (event) {
                is MediaEvent.ShowMessage -> scope.launch { snackbar.showSnackbar(event.message) }
                MediaEvent.OpenTasks -> {
                    tab = AppTab.TASKS
                    mediaVm.closeAlbum()
                }
            }
        }
    }
    LaunchedEffect(tasksVm) {
        tasksVm.messages.collect { message -> scope.launch { snackbar.showSnackbar(message) } }
    }
    LaunchedEffect(logsVm) {
        logsVm.messages.collect { message -> scope.launch { snackbar.showSnackbar(message) } }
    }
    LaunchedEffect(onlineVm) {
        onlineVm.messages.collect { message -> scope.launch { snackbar.showSnackbar(message) } }
    }
    LaunchedEffect(container.restoreEngine, mediaVm) {
        container.restoreEngine.savedRevision.drop(1).collectLatest {
            // Coalesce a whole-album burst into a single MediaStore rescan.
            delay(350)
            mediaVm.onAppResumed()
        }
    }

    QingyunBackdrop {
    Scaffold(
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (mediaState.albumName == null && onlineState.selectedAlbumId == null) {
                BackupBottomBar(
                    selected = tab,
                    activeTasks = tasksState.operations.count {
                        runCatching { LocalOperationState.valueOf(it.operation.localState) }.getOrNull() in setOf(
                            LocalOperationState.PREPARING,
                            LocalOperationState.UPLOADING,
                            LocalOperationState.WAITING_REMOTE,
                        )
                    },
                    onSelect = { tab = it },
                )
            }
        },
    ) { innerPadding ->
        val contentModifier = Modifier.padding(innerPadding)
        val albumName = mediaState.albumName
        if (albumName != null) {
            AlbumDetailScreen(
                state = mediaState,
                imageLoader = container.imageLoader,
                onBack = mediaVm::closeAlbum,
                onRefresh = mediaVm::refreshCurrentAlbum,
                onSyncAll = mediaVm::syncAllNow,
                onSetFilter = mediaVm::setFilter,
                onEnterSelection = mediaVm::enterSelectionMode,
                onExitSelection = mediaVm::exitSelectionMode,
                onToggleSelected = mediaVm::toggleSelected,
                onSubmitManual = mediaVm::submitManualBackup,
                onRequestNotifications = ::requestNotificationsIfNeeded,
                onOpenQuantity = mediaVm::openQuantityDialog,
                onQuantityInput = mediaVm::updateQuantityInput,
                onQuantityNext = mediaVm::proceedQuantity,
                onQuantityBack = mediaVm::backToQuantityInput,
                onQuantityConfirm = mediaVm::confirmQuantity,
                onQuantityDismiss = mediaVm::dismissQuantityDialog,
                onVerify = mediaVm::requestVerification,
                onOpenSettings = openSettings,
                onOpenLogs = openLogs,
                modifier = contentModifier,
            )
        } else {
            when (tab) {
                AppTab.ALBUMS -> AlbumsScreen(
                    state = mediaState,
                    imageLoader = container.imageLoader,
                    onOpenAlbum = mediaVm::openAlbum,
                    onRefresh = mediaVm::refreshAlbums,
                    onRequestPermissions = {
                        mediaPermissionLauncher.launch(MediaPermissions.requestPermissions())
                    },
                    onOpenSettings = openSettings,
                    modifier = contentModifier,
                )
                AppTab.ONLINE -> {
                    LaunchedEffect(Unit) {
                        withLocalNetworkPermission { onlineVm.onVisible() }
                    }
                    OnlineLibraryScreen(
                        state = onlineState,
                        onRefreshAlbums = {
                            withLocalNetworkPermission {
                                onlineVm.refreshAlbums(showSpinner = onlineState.albums.isEmpty())
                            }
                        },
                        onLoadMoreAlbums = { withLocalNetworkPermission { onlineVm.loadMoreAlbums() } },
                        onOpenAlbum = { album ->
                            withLocalNetworkPermission { onlineVm.openAlbum(album) }
                        },
                        onCloseAlbum = onlineVm::closeAlbum,
                        onRefreshAlbum = {
                            withLocalNetworkPermission {
                                onlineVm.refreshCurrentAlbum(showSpinner = onlineState.media.isEmpty())
                            }
                        },
                        onLoadMoreMedia = { withLocalNetworkPermission { onlineVm.loadMoreMedia() } },
                        onOpenPreview = onlineVm::openPreview,
                        onClosePreview = onlineVm::closePreview,
                        onSaveSingle = onlineVm::requestSaveSingle,
                        onSaveAlbum = onlineVm::requestSaveAlbum,
                        onDismissSave = onlineVm::dismissSaveConfirmation,
                        onConfirmSave = { confirmOnlineSave() },
                        onOpenSettings = openSettings,
                        onRetryRestore = onlineVm::retryRestore,
                        onResumeRestore = onlineVm::resumeRestore,
                        onCancelRestore = onlineVm::cancelRestore,
                        onDismissRestore = onlineVm::dismissRestore,
                        modifier = contentModifier,
                    )
                }
                AppTab.TASKS -> TasksScreen(
                    state = tasksState,
                    onStop = tasksVm::requestStop,
                    onResume = tasksVm::resume,
                    onRetry = tasksVm::retry,
                    onRemove = tasksVm::removeLocal,
                    onOpenAlbums = { tab = AppTab.ALBUMS },
                    onOpenLogs = openLogs,
                    modifier = contentModifier,
                )
                AppTab.LOGS -> {
                    LaunchedEffect(Unit) { logsVm.onVisible() }
                    LogsScreen(
                        state = logsState,
                        onRefresh = logsVm::refresh,
                        onLoadMore = logsVm::loadMore,
                        onEnterSelection = logsVm::enterSelection,
                        onExitSelection = logsVm::exitSelection,
                        onToggleSelected = logsVm::toggleSelected,
                        onSelectAll = logsVm::selectAllLoaded,
                        onDeleteOne = logsVm::deleteOne,
                        onDeleteSelected = logsVm::deleteSelected,
                        onOpenSettings = openSettings,
                        onRetrySave = logsVm::retrySave,
                        modifier = contentModifier,
                    )
                }
                AppTab.SETTINGS -> {
                    LaunchedEffect(Unit) { settingsVm.loadBackfill() }
                    SettingsScreen(
                        state = settingsState,
                        onHost = settingsVm::onHostChanged,
                        onPort = settingsVm::onPortChanged,
                        onToken = settingsVm::onTokenChanged,
                        onTest = { withLocalNetworkPermission(settingsVm::testConnection) },
                        onSave = { withLocalNetworkPermission(settingsVm::saveServer) },
                        onClear = settingsVm::clearServer,
                        onRefreshBackfill = { settingsVm.loadBackfill(quiet = false) },
                        onPollBackfill = { settingsVm.loadBackfill(quiet = true) },
                        onPickStartTime = settingsVm::onStartTimeSelected,
                        onSetBackfill = { enabled, startAt -> settingsVm.setBackfill(enabled, startAt) },
                        onDeleteBackfillDoubtful = settingsVm::deleteBackfillDoubtful,
                        modifier = contentModifier,
                    )
                }
            }
        }
    }
    }
}

private data class TabSpec(val tab: AppTab, val icon: ImageVector)

@Composable
private fun BackupBottomBar(
    selected: AppTab,
    activeTasks: Int,
    onSelect: (AppTab) -> Unit,
) {
    val palette = LocalQingyunColors.current
    val dark = com.example.image_back.ui.theme.LocalIsDarkTheme.current
    val specs = listOf(
        TabSpec(AppTab.ALBUMS, Icons.Rounded.PhotoLibrary),
        TabSpec(AppTab.ONLINE, Icons.Rounded.CloudDownload),
        TabSpec(AppTab.TASKS, Icons.Rounded.CloudUpload),
        TabSpec(AppTab.LOGS, Icons.Rounded.ReceiptLong),
        TabSpec(AppTab.SETTINGS, Icons.Rounded.Settings),
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        color = palette.navSurface,
        tonalElevation = 0.dp,
        shadowElevation = 18.dp,
        border = BorderStroke(1.dp, Color.White.copy(alpha = if (dark) 0.09f else 0.72f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (spec in specs) {
                val active = selected == spec.tab
                val tint = if (active) palette.accentDeep else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(22.dp))
                        .clickable(role = Role.Tab, onClick = { onSelect(spec.tab) })
                        .semantics(mergeDescendants = true) { this.selected = active }
                        .padding(vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 50.dp, height = 36.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                if (active) {
                                    Brush.verticalGradient(
                                        listOf(
                                            palette.accent.copy(alpha = if (dark) 0.22f else 0.26f),
                                            palette.accent.copy(alpha = 0.03f),
                                        ),
                                    )
                                } else {
                                    Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (spec.tab == AppTab.TASKS && activeTasks > 0) {
                            BadgedBox(
                                badge = {
                                    Badge(containerColor = palette.accentDeep, contentColor = Color.White) {
                                        Text(activeTasks.toString(), fontWeight = FontWeight.Bold)
                                    }
                                },
                            ) {
                                Icon(spec.icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
                            }
                        } else {
                            Icon(spec.icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
                        }
                    }
                    Spacer(Modifier.size(3.dp))
                    Text(
                        spec.tab.label,
                        color = tint,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        letterSpacing = 0.4.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
