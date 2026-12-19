package com.example.image_back.ui.media

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.example.image_back.domain.BackupStatus
import com.example.image_back.domain.FingerprintedMedia
import com.example.image_back.domain.LocalOperationState
import com.example.image_back.domain.MediaItem
import com.example.image_back.domain.MediaKind
import com.example.image_back.domain.ServerBackupState
import com.example.image_back.domain.TargetBackupResult
import com.example.image_back.ui.components.Dot
import com.example.image_back.ui.components.MediaThumbnail
import com.example.image_back.ui.components.StatusPill
import com.example.image_back.ui.components.contentUri
import com.example.image_back.ui.components.mediaUri
import com.example.image_back.ui.components.statusColor
import com.example.image_back.util.formatBytes
import com.example.image_back.util.formatDateTime
import com.example.image_back.util.formatDuration

@Composable
fun MediaPreviewDialog(
    item: MediaItem,
    status: BackupStatus?,
    fingerprint: FingerprintedMedia?,
    active: ActiveUpload?,
    loader: ImageLoader,
    cached: Boolean,
    onDismiss: () -> Unit,
    onVerify: (String) -> Unit,
    onOpenLogs: () -> Unit,
) {
    var submittedVerification by remember(item.key) { mutableStateOf(false) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .background(Color(0xFF090D0F))
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            val landscape = maxWidth > maxHeight
            val detailsMaxHeight = maxHeight * 0.47f
            if (landscape) {
                Row(Modifier.fillMaxSize()) {
                    PreviewStageColumn(item, loader, active, modifier = Modifier.weight(1f).fillMaxHeight(), onDismiss)
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        modifier = Modifier.widthIn(max = 380.dp).fillMaxHeight(),
                    ) {
                        PreviewDetails(
                            item, status, fingerprint, active, cached, submittedVerification = submittedVerification,
                            onVerify = {
                                val id = status?.mediaId ?: return@PreviewDetails
                                submittedVerification = true
                                onVerify(id)
                            },
                            onOpenLogs = onOpenLogs,
                            modifier = Modifier.verticalScroll(rememberScrollState()),
                        )
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    PreviewStageColumn(
                        item, loader, active,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        onDismiss = onDismiss,
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(max = detailsMaxHeight),
                    ) {
                        PreviewDetails(
                            item, status, fingerprint, active, cached, submittedVerification = submittedVerification,
                            onVerify = {
                                val id = status?.mediaId ?: return@PreviewDetails
                                submittedVerification = true
                                onVerify(id)
                            },
                            onOpenLogs = onOpenLogs,
                            modifier = Modifier.verticalScroll(rememberScrollState()),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewStageColumn(
    item: MediaItem,
    loader: ImageLoader,
    active: ActiveUpload?,
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit,
) {
    Column(modifier.background(Color(0xFF090D0F))) {
        Row(
            Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭预览", tint = Color.White)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    item.originalName,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${item.albumName} · ${item.mediaKind.label}" +
                        if (item.mediaKind == MediaKind.VIDEO) " · ${formatDuration(item.durationMs)}" else "",
                    color = Color.White.copy(alpha = 0.68f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (active != null) {
                Surface(
                    color = Color.White.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.padding(end = 10.dp),
                ) {
                    Text(
                        active.label,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }
        }
        Box(
            Modifier.fillMaxWidth().weight(1f).background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (item.mediaKind == MediaKind.IMAGE) {
                ZoomablePreviewImage(item, loader)
            } else {
                VideoPreview(item)
            }
        }
    }
}

@Composable
private fun ZoomablePreviewImage(item: MediaItem, loader: ImageLoader) {
    var scale by remember(item.key) { mutableFloatStateOf(1f) }
    var offset by remember(item.key) { mutableStateOf(Offset.Zero) }
    var boxSize by remember(item.key) { mutableStateOf(IntSize.Zero) }
    var loadError by remember(item.key) { mutableStateOf(false) }
    val gestureState = rememberTransformableState { zoomChange, panChange, _ ->
        val newScale = (scale * zoomChange).coerceIn(1f, 5f)
        val maxX = ((newScale - 1f) * boxSize.width) / 2f
        val maxY = ((newScale - 1f) * boxSize.height) / 2f
        val nextOffset = if (newScale <= 1f) Offset.Zero else Offset(
            (offset.x + panChange.x).coerceIn(-maxX, maxX),
            (offset.y + panChange.y).coerceIn(-maxY, maxY),
        )
        scale = newScale
        offset = nextOffset
    }
    Box(
        Modifier.fillMaxSize().clipToBounds().onSizeChanged { boxSize = it }.transformable(gestureState),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = loader.mediaUri(item),
            imageLoader = loader,
            contentDescription = "图片预览：${item.originalName}，可双指缩放",
            contentScale = ContentScale.Fit,
            onError = { loadError = true },
            onSuccess = { loadError = false },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
        )
        if (loadError) {
            PreviewFailure("无法显示这张图片的预览", "仍可备份原始文件，预览失败不会改变原图。")
        }
        if (scale <= 1f) {
            Surface(
                color = Color.Black.copy(alpha = 0.46f),
                shape = RoundedCornerShape(50),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
            ) {
                Text(
                    "双指缩放查看 · ${
                        formatDateTime(item.dateTakenMs ?: item.dateModifiedMs, "yyyy-MM-dd")
                    }",
                    color = Color.White.copy(alpha = 0.86f),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun VideoPreview(item: MediaItem) {
    val context = LocalContext.current
    var error by remember(item.key) { mutableStateOf<String?>(null) }
    val player = remember(item.key) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(ExoMediaItem.fromUri(contentUri(item.mediaStoreId, item.mediaKind)))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player, item.key) {
        val listener = object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                error = "无法播放这段视频"
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = true
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    keepScreenOn = true
                    setShutterBackgroundColor(AndroidColor.BLACK)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                }
            },
            update = { it.player = player },
            modifier = Modifier.fillMaxSize(),
        )
        if (error != null) {
            PreviewFailure(error!!, "视频可能由此设备解码器不支持；原始字节仍可备份。")
        }
    }
}

@Composable
private fun PreviewFailure(title: String, message: String) {
    Surface(
        color = Color.Black.copy(alpha = 0.70f),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.padding(24.dp),
    ) {
        Column(
            Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.ErrorOutline, null, tint = Color(0xFFFFD6D0), modifier = Modifier.size(32.dp))
            Spacer(Modifier.height(8.dp))
            Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(message, color = Color.White.copy(alpha = 0.78f), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun PreviewDetails(
    item: MediaItem,
    status: BackupStatus?,
    fingerprint: FingerprintedMedia?,
    active: ActiveUpload?,
    cached: Boolean,
    submittedVerification: Boolean,
    onVerify: () -> Unit,
    onOpenLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp)) {
        val state = status?.state ?: ServerBackupState.UNKNOWN
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            StatusPill(
                text = status?.shortLabel ?: "未同步",
                state = state,
                icon = when (state) {
                    ServerBackupState.GREEN -> Icons.Rounded.Verified
                    ServerBackupState.BLUE -> Icons.Rounded.Sync
                    else -> Icons.Rounded.Info
                },
            )
            Text(
                when {
                    status == null -> "尚未取得服务器确认"
                    cached -> "上次确认 ${formatDateTime(status.lastConfirmedAt)}"
                    else -> "最近确认 ${formatDateTime(status.lastConfirmedAt)}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(item.originalName, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(4.dp))
        Text(
            "${item.albumName} · ${item.mediaKind.label}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (cached) {
            Spacer(Modifier.height(8.dp))
            Text(
                "当前颜色来自上次确认的缓存，不代表此刻的备份状态；联网刷新后再以服务器确认结果为准。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        if (status?.conflict == true) {
            Spacer(Modifier.height(10.dp))
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                    Text(
                        "同一图集里已有同名但内容不同的文件。服务器不会覆盖旧文件，本次结果会列在日志的“有疑惑”中。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
        if (active != null) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    "本机任务：${active.label}" +
                        if (active.localState == LocalOperationState.WAITING_REMOTE && active.enabledCount > 0)
                            " · ${active.verifiedCount}/${active.enabledCount} 个目录" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))
        Spacer(Modifier.height(10.dp))
        Text("原始文件信息", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(7.dp))
        DetailRow("所属图集", item.albumName)
        DetailRow("媒体类型", item.mediaKind.label)
        DetailRow("格式", item.mimeType + fileExtension(item.originalName))
        DetailRow("原始大小", formatBytes(fingerprint?.byteCount ?: item.sizeBytes))
        if (item.mediaKind == MediaKind.VIDEO) DetailRow("时长", formatDuration(item.durationMs))
        DetailRow(
            "创建时间",
            formatDateTime(item.createdSortAtMs) + if (item.dateAddedMs == null) "（修改时间回退）" else "",
        )
        if (item.dateTakenMs != null) DetailRow("拍摄时间", formatDateTime(item.dateTakenMs))
        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("各启用目录备份结果", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (status != null && status.enabledCount > 0) {
                Text(
                    "${status.verifiedCount}/${status.enabledCount} 已校验",
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor(state),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        when {
            status == null -> Text(
                "还没有服务器确认结果。未同步不会被显示为已备份或未备份。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            status.targets.isNotEmpty() -> {
                for ((index, target) in status.targets.withIndex()) {
                    TargetRow(target, index)
                }
            }
            status.state == ServerBackupState.UNAVAILABLE -> Text(
                "后端没有启用备份目录，暂时不可备份。请管理员先配置并启用目录。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            status.enabledCount > 0 -> Text(
                "服务器确认 ${status.verifiedCount}/${status.enabledCount} 个启用目录已通过校验；本接口未返回逐目录别名。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> Text(
                "服务器尚未返回可用的目录结果。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (status?.mediaId != null) {
            Spacer(Modifier.height(12.dp))
            if (submittedVerification) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Icon(Icons.Rounded.FactCheck, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(
                        "已提交复核，稍后自动刷新状态，并检查复核日志。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
                OutlinedButton(onClick = onVerify) {
                    Icon(Icons.Rounded.FactCheck, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("复核备份")
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    "复核会重新读取各启用目录并核对文件。发现缺失或内容不一致时，状态会撤销“已校验”并写入复核日志。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.46f),
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(13.dp)) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.ReceiptLong, null, modifier = Modifier.size(19.dp), tint = MaterialTheme.colorScheme.secondary)
                    Column(Modifier.weight(1f)) {
                        Text("日志提醒", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "有目录未完成、失败或冲突时，原始文件名会列入每次备份日志的“有疑惑”。日志永久保留，只有确认删除才会移除；删除日志不会改变备份状态、副本记录或任何文件。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onOpenLogs) { Text("打开日志") }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "预览、缩放与播放只读取原文件，不会修改或重写源文件；上传始终使用另一条只读原始字节流。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(78.dp),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun TargetRow(target: TargetBackupResult, index: Int) {
    val s = target.state.uppercase()
    val tint = when (s) {
        "VERIFIED" -> statusColor(ServerBackupState.GREEN)
        "FAILED" -> MaterialTheme.colorScheme.error
        "COPYING" -> statusColor(ServerBackupState.BLUE)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val icon = when (s) {
        "VERIFIED" -> Icons.Rounded.CheckCircle
        "FAILED" -> Icons.Rounded.WarningAmber
        "COPYING" -> Icons.Rounded.Sync
        else -> Icons.Rounded.HourglassEmpty
    }
    val label = when (s) {
        "VERIFIED" -> "已校验"
        "FAILED" -> "未完成"
        "COPYING" -> "写入中"
        "PENDING" -> "等待复制"
        else -> s
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                target.displayName.ifBlank { "备份目录 ${index + 1}" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            if (!target.reason.isNullOrBlank()) {
                Text(
                    target.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (s == "FAILED") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = tint)
    }
}

private fun fileExtension(name: String): String {
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.lastIndex) return ""
    val ext = name.substring(dot + 1)
    return if (ext.length in 1..8 && ext.all { it.isLetterOrDigit() }) " · .${ext.lowercase()}" else ""
}
