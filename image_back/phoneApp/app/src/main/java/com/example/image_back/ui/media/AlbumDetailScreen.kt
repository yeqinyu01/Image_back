package com.example.image_back.ui.media

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.ImageLoader
import com.example.image_back.domain.BackupStatus
import com.example.image_back.domain.LocalOperationState
import com.example.image_back.domain.MediaItem
import com.example.image_back.domain.MediaKind
import com.example.image_back.domain.QuantityPlan
import com.example.image_back.domain.ServerBackupState
import com.example.image_back.ui.components.Dot
import com.example.image_back.ui.components.EmptyState
import com.example.image_back.ui.components.MediaThumbnail
import com.example.image_back.ui.components.ToneBanner
import com.example.image_back.ui.components.TypeGlyph
import com.example.image_back.ui.components.statusColor
import com.example.image_back.util.formatBytes
import com.example.image_back.util.formatDateTime
import com.example.image_back.util.formatDuration
import com.example.image_back.util.formatTime

@Composable
fun AlbumDetailScreen(
    state: MediaUiState,
    imageLoader: ImageLoader,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSyncAll: () -> Unit,
    onSetFilter: (BackupFilter) -> Unit,
    onEnterSelection: () -> Unit,
    onExitSelection: () -> Unit,
    onToggleSelected: (String) -> Unit,
    onSubmitManual: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenQuantity: () -> Unit,
    onQuantityInput: (String) -> Unit,
    onQuantityNext: () -> Unit,
    onQuantityBack: () -> Unit,
    onQuantityConfirm: () -> Unit,
    onQuantityDismiss: () -> Unit,
    onVerify: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    var previewKey by rememberSaveable { mutableStateOf<String?>(null) }
    var showManualConfirm by remember { mutableStateOf(false) }
    val previewItem = previewKey?.let { key -> state.albumItems.firstOrNull { it.key == key } }

    Column(modifier.fillMaxSize()) {
        AlbumTopBar(
            state = state,
            onBack = onBack,
            onRefresh = onRefresh,
            onEnterSelection = onEnterSelection,
            onExitSelection = onExitSelection,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))
        if (state.albumMissing) {
            EmptyState(
                icon = Icons.Rounded.CloudOff,
                title = "这个图集已不存在",
                message = "它可能已在系统相册中被删除或重命名。返回图集列表后刷新即可看到最新媒体库。",
                actionLabel = "返回图集",
                onAction = onBack,
            )
        } else {
            Box(Modifier.fillMaxSize()) {
                AlbumGrid(
                    state = state,
                    imageLoader = imageLoader,
                    onOpenItem = { previewKey = it.key },
                    onToggleSelected = onToggleSelected,
                    onRetry = onSyncAll,
                    onOpenSettings = onOpenSettings,
                    onOpenQuantity = onOpenQuantity,
                    onSetFilter = onSetFilter,
                    onClearFilter = { onSetFilter(BackupFilter.ALL) },
                )
                if (state.selectionMode) {
                    SelectionBottomBar(
                        state = state,
                        onCancel = onExitSelection,
                        onConfirm = { showManualConfirm = true },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
    }

    if (previewItem != null) {
        val status = state.statuses[previewItem.key]
        val active = state.activeUploads["${previewItem.albumName}\u0000${previewItem.originalName}\u0000${state.fingerprints[previewItem.key]?.sha256}"]
        MediaPreviewDialog(
            item = previewItem,
            status = status,
            fingerprint = state.fingerprints[previewItem.key],
            active = active,
            loader = imageLoader,
            cached = state.statusMeta.fromCache,
            onDismiss = { previewKey = null },
            onVerify = onVerify,
            onOpenLogs = {
                previewKey = null
                onOpenLogs()
            },
        )
    }

    state.quantity?.let { q ->
        QuantityDialog(
            albumName = state.albumName.orEmpty(),
            quantity = q,
            fingerprints = state.fingerprints,
            onInput = onQuantityInput,
            onNext = onQuantityNext,
            onBack = onQuantityBack,
            onConfirm = {
                onRequestNotifications()
                onQuantityConfirm()
            },
            onDismiss = onQuantityDismiss,
        )
    }

    if (showManualConfirm) {
        val selected = state.selectedItems
        val imageCount = selected.count { it.mediaKind == MediaKind.IMAGE }
        val videoCount = selected.count { it.mediaKind == MediaKind.VIDEO }
        AlertDialog(
            onDismissRequest = { showManualConfirm = false },
            icon = { Icon(Icons.Rounded.CheckCircle, contentDescription = null) },
            title = { Text("备份所选 ${selected.size} 项？") },
            text = {
                Column {
                    Text(
                        "共 ${formatBytes(state.selectedBytes)} · " +
                            buildList {
                                if (imageCount > 0) add("$imageCount 张图片")
                                if (videoCount > 0) add("$videoCount 段视频")
                            }.joinToString("，"),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "确认后按原始字节顺序上传，不压缩、不转码、不改名。只有后端确认所有启用目录均已校验后才会变绿。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "上传开始后可切换到其他页面，任务页可停止和继续。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    showManualConfirm = false
                    onRequestNotifications()
                    onSubmitManual()
                }) { Text("开始备份") }
            },
            dismissButton = { TextButton(onClick = { showManualConfirm = false }) { Text("再想想") } },
        )
    }
}

@Composable
private fun AlbumTopBar(
    state: MediaUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onEnterSelection: () -> Unit,
    onExitSelection: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(62.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回图集") }
        Column(Modifier.weight(1f)) {
            Text(
                state.albumName.orEmpty(),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${state.albumItems.size} 项 · 图片与视频混合时间线",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.selectionMode) {
            TextButton(onClick = onExitSelection, enabled = !state.busyPreparing) { Text("取消选择") }
        } else {
            TextButton(onClick = onEnterSelection, enabled = state.albumItems.isNotEmpty()) { Text("选择") }
            IconButton(onClick = onRefresh, enabled = !state.refreshing) {
                if (state.refreshing) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新并同步本图集")
                }
            }
        }
    }
}

@Composable
private fun AlbumGrid(
    state: MediaUiState,
    imageLoader: ImageLoader,
    onOpenItem: (MediaItem) -> Unit,
    onToggleSelected: (String) -> Unit,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenQuantity: () -> Unit,
    onSetFilter: (BackupFilter) -> Unit,
    onClearFilter: () -> Unit,
) {
    val items = state.albumItems
    val blueCount = items.count { state.statuses[it.key]?.state == ServerBackupState.BLUE }
    val greenCount = items.count { state.statuses[it.key]?.state == ServerBackupState.GREEN }
    val unknownCount = items.count {
        val s = state.statuses[it.key]
        s == null || s.state == ServerBackupState.UNKNOWN
    }
    val unavailable = items.any { state.statuses[it.key]?.state == ServerBackupState.UNAVAILABLE }
    val meta = state.statusMeta
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = if (state.selectionMode) 124.dp else 30.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                if (state.loadError != null) {
                    ToneBanner(
                        icon = Icons.Rounded.WarningAmber,
                        title = "读取媒体库失败",
                        message = state.loadError,
                        actionLabel = "重试",
                        onAction = onRetry,
                        tone = MaterialTheme.colorScheme.error,
                    )
                }
                when {
                    !state.serverReady -> ToneBanner(
                        icon = Icons.Rounded.CloudOff,
                        title = "尚未连接后端",
                        message = "中性边框表示状态尚未同步，不代表已备份或未备份。配置服务器后才能确认颜色。",
                        actionLabel = "去设置",
                        onAction = onOpenSettings,
                        tone = MaterialTheme.colorScheme.secondary,
                    )
                    meta.syncing -> ToneBanner(
                        icon = Icons.Rounded.Sync,
                        title = if (state.statuses.isNotEmpty()) "显示上次确认 · 正在刷新状态" else "正在同步状态",
                        message = meta.progressLabel ?: "正在查询服务器确认结果…",
                    )
                    meta.error != null -> ToneBanner(
                        icon = Icons.Rounded.WarningAmber,
                        title = if (meta.fromCache) "显示上次确认" else "状态同步未完成",
                        message = if (meta.fromCache) {
                            "${meta.error}。当前颜色来自上次确认，不代表现在的服务器状态。"
                        } else {
                            meta.error
                        },
                        actionLabel = "重试同步",
                        onAction = onRetry,
                        tone = MaterialTheme.colorScheme.error,
                    )
                    unknownCount > 0 -> ToneBanner(
                        icon = Icons.Rounded.Info,
                        title = "有 $unknownCount 项状态尚未确认",
                        message = "灰色边框只是中性占位，不会被当作已备份或未备份，也不会进入按数量选择。",
                        actionLabel = "同步状态",
                        onAction = onRetry,
                    )
                    unavailable -> ToneBanner(
                        icon = Icons.Rounded.WarningAmber,
                        title = "暂时不可备份",
                        message = "后端尚未配置或启用备份目录。请联系管理员处理后重试，应用不会创建空任务或误染色。",
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("本图集媒体", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            buildList {
                                val images = items.count { it.mediaKind == MediaKind.IMAGE }
                                val videos = items.count { it.mediaKind == MediaKind.VIDEO }
                                if (images > 0) add("$images 张图片")
                                if (videos > 0) add("$videos 段视频")
                            }.joinToString(" · ").ifEmpty { "暂无媒体" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FilledTonalButton(
                        onClick = onOpenQuantity,
                        enabled = items.isNotEmpty() && state.serverReady && !meta.syncing &&
                            !state.busyPreparing && !state.selectionMode,
                        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 0.dp),
                        modifier = Modifier.height(40.dp),
                    ) {
                        Text("按数量备份", style = MaterialTheme.typography.labelLarge)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = state.filter == BackupFilter.ALL,
                        onClick = { onSetFilter(BackupFilter.ALL) },
                        label = { Text("全部 ${items.size}") },
                        shape = RoundedCornerShape(50),
                        colors = galleryChipColors(),
                    )
                    FilterChip(
                        selected = state.filter == BackupFilter.BLUE,
                        onClick = { onSetFilter(BackupFilter.BLUE) },
                        label = { Text("未备份 $blueCount") },
                        shape = RoundedCornerShape(50),
                        colors = galleryChipColors(),
                        leadingIcon = if (state.filter == BackupFilter.BLUE) {
                            { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                        } else null,
                    )
                    FilterChip(
                        selected = state.filter == BackupFilter.GREEN,
                        onClick = { onSetFilter(BackupFilter.GREEN) },
                        label = { Text("已备份 $greenCount") },
                        shape = RoundedCornerShape(50),
                        colors = galleryChipColors(),
                        leadingIcon = if (state.filter == BackupFilter.GREEN) {
                            { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                        } else null,
                    )
                }
                StatusLegend(cached = meta.fromCache)
            }
        }

        if (state.albumItems.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    icon = Icons.Rounded.PhotoLibrary,
                    title = "图集里没有可读取的媒体",
                    message = "可能已被删除、移动，或访问权限已变化。返回后刷新查看最新图集。",
                )
            }
        } else if (state.visibleItems.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    icon = Icons.Rounded.PhotoLibrary,
                    title = if (state.filter == BackupFilter.BLUE) "没有已确认的未备份项" else "没有已确认的已备份项",
                    message = "这只表示当前筛选条件下没有符合项；未同步的中性占位不会进入筛选结果。",
                    actionLabel = "查看全部",
                    onAction = onClearFilter,
                )
            }
        } else {
            items(state.visibleItems, key = { it.key }) { item ->
                val status = state.statuses[item.key]
                val active = state.activeUploads["${item.albumName}\u0000${item.originalName}\u0000${state.fingerprints[item.key]?.sha256}"]
                val isSelected = item.key in state.selectedKeys
                MediaTile(
                    item = item,
                    status = status,
                    active = active,
                    loader = imageLoader,
                    selectionMode = state.selectionMode,
                    isSelected = isSelected,
                    cached = meta.fromCache,
                    onClick = {
                        if (state.selectionMode) onToggleSelected(item.key) else onOpenItem(item)
                    },
                )
            }
        }
    }
}

@Composable
private fun galleryChipColors() = FilterChipDefaults.filterChipColors(
    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
    iconColor = MaterialTheme.colorScheme.primary,
    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
    selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
)

@Composable
private fun StatusLegend(cached: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LegendChip(ServerBackupState.GREEN, "已备份：全部启用目录已校验")
            Spacer(Modifier.width(12.dp))
            LegendChip(ServerBackupState.BLUE, "未备份：未全部完成")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            LegendNeutral("未同步：中性占位")
            Spacer(Modifier.width(12.dp))
            Text(
                if (cached) "颜色来自上次确认" else "仅服务器确认后变绿",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LegendChip(state: ServerBackupState, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(13.dp)
                .border(2.dp, statusColor(state), RoundedCornerShape(4.dp)),
        )
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun LegendNeutral(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(13.dp)
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp)),
        )
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MediaTile(
    item: MediaItem,
    status: BackupStatus?,
    active: ActiveUpload?,
    loader: ImageLoader,
    selectionMode: Boolean,
    isSelected: Boolean,
    cached: Boolean,
    onClick: () -> Unit,
) {
    val state = status?.state ?: ServerBackupState.UNKNOWN
    val color = statusColor(state)
    val borderWidth = if (state == ServerBackupState.GREEN || state == ServerBackupState.BLUE) 3.dp else 1.dp
    val statusLabel = status?.shortLabel ?: "未同步"
    val description = buildString {
        append(item.originalName)
        append("，").append(item.mediaKind.label)
        append("，").append(statusLabel)
        if (status != null && status.lastConfirmedAt != null) {
            append("，上次确认 ").append(formatDateTime(status.lastConfirmedAt))
        }
        if (cached && status != null) append("，来自上次确认")
        if (active != null) append("，").append(active.label)
        if (selectionMode) append(if (isSelected) "，已选择" else "，未选择")
    }
    val clickLabel = if (selectionMode) {
        if (isSelected) "取消选择 ${item.originalName}" else "选择 ${item.originalName}"
    } else {
        "预览 ${item.originalName}"
    }
    val shape = RoundedCornerShape(18.dp)
    val inner = RoundedCornerShape(if (borderWidth == 3.dp) 15.dp else 17.dp)
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(color)
            .clickable(onClickLabel = clickLabel, onClick = onClick)
            .semantics {
                contentDescription = description
                role = Role.Button
                selected = isSelected
                onClick(label = clickLabel) { onClick(); true }
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(borderWidth)
                .clip(inner)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            MediaThumbnail(item, loader, Modifier.fillMaxSize())
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.12f),
                            0.35f to Color.Transparent,
                            0.7f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.50f),
                        ),
                    ),
            )
            if (isSelected) {
                Box(Modifier.fillMaxSize().background(color.copy(alpha = 0.16f)))
            }
            TypeGlyph(item.mediaKind, Modifier.align(Alignment.TopStart).padding(6.dp))
            Column(
                Modifier.align(Alignment.TopEnd).padding(5.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (item.mediaKind == MediaKind.VIDEO) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.66f),
                        shape = RoundedCornerShape(50),
                    ) {
                        Text(
                            formatDuration(item.durationMs),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                }
                if (selectionMode) {
                    Surface(
                        shape = CircleShape,
                        color = if (isSelected) color else Color.Black.copy(alpha = 0.28f),
                        border = if (isSelected) null else androidx.compose.foundation.BorderStroke(1.5.dp, Color.White),
                        modifier = Modifier.size(25.dp),
                    ) {
                        if (isSelected) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(17.dp))
                            }
                        }
                    }
                }
                if (active != null) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.66f),
                        shape = RoundedCornerShape(50),
                    ) {
                        Text(
                            active.label,
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                }
            }
            Row(
                Modifier.align(Alignment.BottomStart).padding(start = 6.dp, end = 6.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Surface(color = Color.Black.copy(alpha = 0.64f), shape = RoundedCornerShape(50)) {
                    Row(
                        Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Dot(color = if (state == ServerBackupState.UNKNOWN) Color(0xFFD5DBDB) else color, size = 6.dp)
                        Text(
                            statusLabel,
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (active?.progressPercent != null && active.localState == LocalOperationState.UPLOADING) {
                LinearProgressIndicator(
                    progress = { active.progressPercent.coerceIn(0, 100) / 100f },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color.Black.copy(alpha = 0.28f),
                    drawStopIndicator = {},
                )
            }
        }
    }
}

@Composable
private fun SelectionBottomBar(
    state: MediaUiState,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 14.dp,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.55f)),
    ) {
        if (state.busyPreparing) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("正在准备所选媒体", style = MaterialTheme.typography.titleSmall)
                    Text(
                        state.preparingLabel ?: "正在计算原始文件指纹…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 13.dp, bottom = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("已选 ${state.selectedItems.size} 项", style = MaterialTheme.typography.titleMedium)
                    Text(
                        formatBytes(state.selectedBytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onCancel) { Text("取消") }
                Button(onClick = onConfirm, enabled = state.selectedItems.isNotEmpty()) {
                    Text("备份所选")
                }
            }
        }
    }
}

@Composable
private fun QuantityDialog(
    albumName: String,
    quantity: QuantityDialogState,
    fingerprints: Map<String, com.example.image_back.domain.FingerprintedMedia>,
    onInput: (String) -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = { if (!quantity.busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).widthIn(max = 480.dp).heightIn(max = 680.dp),
            shape = RoundedCornerShape(32.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
        ) {
            Column(Modifier.padding(horizontal = 22.dp, vertical = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("按数量备份", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "当前图集 · $albumName",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onClick = onDismiss, enabled = !quantity.busy) { Text("关闭") }
                }
                Spacer(Modifier.height(14.dp))
                when (quantity.step) {
                    QuantityStep.INPUT -> QuantityInputStep(quantity, onInput, onNext)
                    QuantityStep.CHECKING -> QuantityCheckingStep(quantity)
                    QuantityStep.NO_CANDIDATES -> QuantityNoCandidates(quantity, onDismiss)
                    QuantityStep.PREVIEW -> QuantityPreviewStep(quantity, fingerprints, onBack, onConfirm)
                }
            }
        }
    }
}

@Composable
private fun QuantityInputStep(
    quantity: QuantityDialogState,
    onInput: (String) -> Unit,
    onNext: () -> Unit,
) {
    Column {
        Text(
            "只在当前图集里，从蓝色未备份项中按创建时间戳从早到晚选取。图片和视频各计 1 项；部分目录已完成的项目也算候选。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(
            value = quantity.input,
            onValueChange = onInput,
            shape = RoundedCornerShape(18.dp),
            label = { Text("要备份的数量 n") },
            placeholder = { Text("例如 10") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            isError = quantity.error != null,
            supportingText = {
                Text(quantity.error ?: "正整数。n 大于未备份数时处理当前图集全部未备份项。")
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "下一步会先确认全部可读项目的服务器状态，并展示实际将处理的原始文件名、数量和总大小。此时尚未创建任务。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onNext,
            enabled = quantity.input.toIntOrNull()?.let { it > 0 } == true,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("下一步：核对清单") }
    }
}

@Composable
private fun QuantityCheckingStep(quantity: QuantityDialogState) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(Modifier.size(38.dp), strokeWidth = 3.dp)
        Spacer(Modifier.height(18.dp))
        Text("正在核对当前图集", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            quantity.progressLabel ?: "正在确认原文件指纹和服务器状态…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "尚未创建备份任务。请保持页面打开。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun QuantityNoCandidates(quantity: QuantityDialogState, onDismiss: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = statusColor(ServerBackupState.GREEN), modifier = Modifier.size(44.dp))
        Spacer(Modifier.height(12.dp))
        Text("当前图集没有未备份项", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "服务器确认的蓝色候选为 0，因此没有创建空任务。"
                + (quantity.plan?.let { "输入的数量为 ${it.requestedCount}。" } ?: ""),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("知道了") }
    }
}

@Composable
private fun QuantityPreviewStep(
    quantity: QuantityDialogState,
    fingerprints: Map<String, com.example.image_back.domain.FingerprintedMedia>,
    onBack: () -> Unit,
    onConfirm: () -> Unit,
) {
    val plan = quantity.plan ?: return
    val actualBytes = plan.chosen.sumOf { fingerprints[it.key]?.byteCount ?: it.sizeBytes }
    Column {
        Text(
            if (plan.requestedMoreThanAvailable) {
                "输入 n = ${plan.requestedCount} 大于未备份数 ${plan.candidateCount}，将处理全部 ${plan.candidateCount} 项未备份媒体。"
            } else {
                "按创建时间戳从早到晚，选取最早的 ${plan.chosen.size} 项（共 ${plan.candidateCount} 项未备份）。"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                PreviewStat("本次处理", "${plan.chosen.size} 项")
                PreviewStat("图片", "${plan.chosen.count { it.mediaKind == MediaKind.IMAGE }}")
                PreviewStat("视频", "${plan.chosen.count { it.mediaKind == MediaKind.VIDEO }}")
                PreviewStat("总大小", formatBytes(actualBytes))
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("实际清单（${plan.chosen.size} 项）", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(5.dp))
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            itemsIndexed(plan.chosen, key = { _, item -> item.key }) { index, item ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.size(25.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                "${index + 1}",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.originalName,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${item.mediaKind.label} · ${formatBytes(fingerprints[item.key]?.byteCount ?: item.sizeBytes)} · 创建于 ${formatDateTime(item.createdSortAtMs, "yyyy-MM-dd HH:mm")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "部分目录已完成的项只补缺失副本，服务器不会重写已校验的目录。上传完成后仍需等待服务器复制并校验，只有全部启用目录通过才会变绿。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "确认将创建本次备份任务并开始上传；可随时到任务页停止。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = onBack, enabled = !quantity.busy, modifier = Modifier.weight(1f)) {
                Text("返回修改")
            }
            Button(
                onClick = onConfirm,
                enabled = !quantity.busy,
                modifier = Modifier.weight(1.25f),
            ) {
                if (quantity.busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Text("开始备份 ${plan.chosen.size} 项")
                }
            }
        }
        if (quantity.error != null) {
            Spacer(Modifier.height(8.dp))
            Text(quantity.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (quantity.busy && quantity.progressLabel != null) {
            Spacer(Modifier.height(6.dp))
            Text(quantity.progressLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PreviewStat(label: String, value: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleSmall)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
