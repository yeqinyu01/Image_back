package com.example.image_back.ui.tasks

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.image_back.data.local.PendingItemEntity
import com.example.image_back.data.local.PendingOperationWithItems
import com.example.image_back.data.remote.TargetProgressDto
import com.example.image_back.domain.LocalOperationState
import com.example.image_back.domain.MediaKind
import com.example.image_back.domain.operationProgress
import com.example.image_back.ui.components.EmptyState
import com.example.image_back.ui.components.PageHeader
import com.example.image_back.ui.components.ToneBanner
import com.example.image_back.ui.components.statusColor
import com.example.image_back.domain.ServerBackupState
import com.example.image_back.util.formatBytes
import com.example.image_back.util.formatDateTime
import com.example.image_back.util.formatTime
import kotlinx.serialization.json.Json

@Composable
fun TasksScreen(
    state: TasksUiState,
    onStop: (String) -> Unit,
    onResume: (String) -> Unit,
    onRetry: (String) -> Unit,
    onRemove: (String) -> Unit,
    onOpenAlbums: () -> Unit,
    onOpenLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 34.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            PageHeader(
                kicker = "TRANSFER · 上传与结果",
                title = "备份任务",
                subtitle = "每次由你确认的任务都在这里。切换页面或锁屏不主动暂停；手动停止后需继续，系统回收后回来会自动续传。",
            )
        }
        if (state.operations.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Rounded.CloudUpload,
                    title = "还没有备份任务",
                    message = "只有你在图集里逐项选择，或输入数量并确认后，才会创建任务。打开应用、授权和保存设置都不会自动上传，也不会自动扫描新媒体。",
                    actionLabel = "去图集选择",
                    onAction = onOpenAlbums,
                )
            }
        } else {
            item {
                ToneBanner(
                    icon = Icons.Rounded.Info,
                    message = "每张原文件上传完成后立即校验，任务统计随服务器确认实时更新。“已上传”不等于“已校验”；只有所有启用目录都通过校验，该项才计入已校验并让相册变绿。",
                )
            }
            items(state.operations, key = { it.operation.localId }) { op ->
                OperationCard(
                    op = op,
                    stopping = op.operation.localId in state.stoppingIds,
                    currentServerBaseUrl = state.currentServerBaseUrl,
                    onStop = { onStop(op.operation.localId) },
                    onResume = { onResume(op.operation.localId) },
                    onRetry = { onRetry(op.operation.localId) },
                    onRemove = { onRemove(op.operation.localId) },
                    onOpenLogs = onOpenLogs,
                )
            }
        }
    }
}

private data class ChipStyle(val text: String, val background: Color, val foreground: Color, val icon: androidx.compose.ui.graphics.vector.ImageVector?)

@Composable
private fun chipStyle(op: PendingOperationWithItems, stopping: Boolean, otherServer: Boolean): ChipStyle {
    val local = runCatching { LocalOperationState.valueOf(op.operation.localState) }.getOrDefault(LocalOperationState.FAILED)
    val scheme = MaterialTheme.colorScheme
    val statusColors = com.example.image_back.ui.theme.LocalBackupStatusColors.current
    val progress = operationProgress(op.orderedItems)
    if (otherServer && local !in setOf(LocalOperationState.TERMINAL, LocalOperationState.FAILED)) {
        return ChipStyle("暂停 · 原服务器", scheme.surfaceVariant, scheme.onSurfaceVariant, Icons.Rounded.CloudOff)
    }
    if (stopping) {
        return ChipStyle("正在停止…", scheme.secondaryContainer, scheme.onSecondaryContainer, Icons.Rounded.Pause)
    }
    return when (local) {
        LocalOperationState.PREPARING -> ChipStyle("准备中", scheme.primaryContainer, scheme.onPrimaryContainer, Icons.Rounded.Sync)
        LocalOperationState.UPLOADING -> {
            val uploading = op.orderedItems.any {
                it.action == "upload" && it.uploadState in setOf("UPLOADING", "QUEUED") &&
                    it.serverItemState == "WAITING_UPLOAD"
            }
            if (!uploading && progress.validating > 0) {
                ChipStyle("校验中", scheme.primaryContainer, scheme.onPrimaryContainer, Icons.Rounded.Sync)
            } else {
                ChipStyle("正在上传", scheme.primaryContainer, scheme.onPrimaryContainer, Icons.Rounded.CloudUpload)
            }
        }
        LocalOperationState.WAITING_REMOTE -> ChipStyle("等待服务器校验", scheme.primaryContainer, scheme.onPrimaryContainer, Icons.Rounded.Sync)
        LocalOperationState.PAUSED_USER -> ChipStyle("已手动暂停", scheme.secondaryContainer, scheme.onSecondaryContainer, Icons.Rounded.Pause)
        LocalOperationState.PAUSED_SYSTEM -> ChipStyle("系统暂停 · 可继续", scheme.secondaryContainer, scheme.onSecondaryContainer, Icons.Rounded.Pause)
        LocalOperationState.FAILED -> ChipStyle("无法继续", scheme.errorContainer, scheme.onErrorContainer, Icons.Rounded.ErrorOutline)
        LocalOperationState.TERMINAL -> when (op.operation.serverState) {
            "COMPLETED" -> ChipStyle("已完成", statusColors.green.copy(alpha = 0.13f), statusColors.green, Icons.Rounded.CheckCircle)
            "PARTIAL" -> ChipStyle("部分完成", statusColors.blue.copy(alpha = 0.13f), statusColors.blue, Icons.Rounded.WarningAmber)
            "FAILED" -> ChipStyle("失败", scheme.errorContainer, scheme.onErrorContainer, Icons.Rounded.ErrorOutline)
            "CANCELLED" -> ChipStyle("已取消", scheme.surfaceVariant, scheme.onSurfaceVariant, Icons.Rounded.Info)
            else -> ChipStyle("已结束", scheme.surfaceVariant, scheme.onSurfaceVariant, null)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OperationCard(
    op: PendingOperationWithItems,
    stopping: Boolean,
    currentServerBaseUrl: String?,
    onStop: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    val operation = op.operation
    val items = op.orderedItems
    val local = runCatching { LocalOperationState.valueOf(operation.localState) }.getOrDefault(LocalOperationState.FAILED)
    val active = local in setOf(
        LocalOperationState.PREPARING,
        LocalOperationState.UPLOADING,
        LocalOperationState.WAITING_REMOTE,
    )
    val paused = local in setOf(LocalOperationState.PAUSED_USER, LocalOperationState.PAUSED_SYSTEM)
    val otherServer = currentServerBaseUrl != operation.serverBaseUrl && (active || paused)
    val style = chipStyle(op, stopping, otherServer)
    var expanded by rememberSaveable(operation.localId) { mutableStateOf(active || paused || local == LocalOperationState.FAILED) }
    val progress = operationProgress(items)
    val retryable = progress.retryable
    val uploading = items.filter { it.action == "upload" && it.serverItemState == "WAITING_UPLOAD" }
    val overallFraction = run {
        var done = items.count { it.action != "upload" || it.uploadState == "COMPLETED" || it.serverItemState == "DONE" }
        for (item in uploading) if (item.sizeBytes > 0) done += (item.receivedBytes.toDouble() / item.sizeBytes).toInt()
        (done.toFloat() / items.size.coerceAtLeast(1)).coerceIn(0f, 1f)
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(30.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = if (active) 10.dp else 7.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(
                        operation.albumName,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        modeLabel(operation.mode, operation.requestedCount, items.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        formatDateTime(operation.createdAtMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.82f),
                    )
                }
                Surface(shape = RoundedCornerShape(50), color = style.background) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (style.icon != null) {
                            Icon(style.icon, null, modifier = Modifier.size(14.dp), tint = style.foreground)
                        }
                        Text(style.text, style = MaterialTheme.typography.labelSmall, color = style.foreground, maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(11.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.62f),
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SummaryStat("全部", "${progress.total} 项")
                    SummaryStat("已上传", "${progress.uploaded} 项")
                    SummaryStat("已结束", "${progress.ended} 项")
                    SummaryStat(
                        "已校验",
                        "${progress.verified} 项",
                        tint = if (progress.verified > 0) statusColor(ServerBackupState.GREEN) else MaterialTheme.colorScheme.onSurface,
                    )
                    if (progress.validating > 0) {
                        SummaryStat("校验中", "${progress.validating} 项", tint = MaterialTheme.colorScheme.primary)
                    }
                    if (retryable > 0) {
                        SummaryStat("有疑惑", "$retryable 项", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
            if (local == LocalOperationState.UPLOADING || stopping) {
                Spacer(Modifier.height(11.dp))
                LinearProgressIndicator(
                    progress = { if (stopping) overallFraction else overallFraction },
                    modifier = Modifier.fillMaxWidth().height(5.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(50)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    drawStopIndicator = {},
                )
            } else if (local == LocalOperationState.WAITING_REMOTE || local == LocalOperationState.PREPARING) {
                Spacer(Modifier.height(11.dp))
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }
            if (otherServer) {
                Spacer(Modifier.height(11.dp))
                ToneBanner(
                    icon = Icons.Rounded.CloudOff,
                    message = "当前服务器设置与创建此任务时不同。任务和断点已保留；恢复到原服务器地址并保存后重试或继续。",
                    tone = MaterialTheme.colorScheme.secondary,
                )
            }
            if (!operation.lastError.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Icon(
                        Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = if (local == LocalOperationState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(17.dp),
                    )
                    Text(
                        operation.lastError +
                            if (active || local == LocalOperationState.PAUSED_SYSTEM) " · 网络恢复后自动重试" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (local == LocalOperationState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                    )
                }
            }
            if (!otherServer && (operation.serverState == "PARTIAL" || operation.serverState == "FAILED")) {
                Spacer(Modifier.height(9.dp))
                Text(
                    if (operation.serverState == "PARTIAL") "有目录未完成或未通过校验，相册仍为蓝色，详见日志的“有疑惑”。"
                    else "本次没有全部完成。已校验的目录和副本会保留，详见日志。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TextButton(onClick = { expanded = !expanded }) {
                    Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(3.dp))
                    Text(if (expanded) "收起明细" else "展开 ${items.size} 项明细")
                }
                Spacer(Modifier.weight(1f))
                when {
                    otherServer -> {
                        if (active) {
                            OutlinedButton(onClick = onStop) {
                                Icon(Icons.Rounded.Pause, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("停止")
                            }
                        }
                    }
                    active && !stopping -> {
                        OutlinedButton(onClick = onStop) {
                            Icon(Icons.Rounded.Pause, null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("停止上传")
                        }
                    }
                    stopping -> {
                        OutlinedButton(onClick = {}, enabled = false) {
                            CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                            Text("正在停止")
                        }
                    }
                    paused -> {
                        if (otherServer) {
                            // The explicit instruction above is the actionable next step.
                        } else {
                            Button(onClick = onResume) {
                                Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("继续")
                            }
                        }
                    }
                    local == LocalOperationState.FAILED -> {
                        if (operation.serverOperationId == null) {
                            Button(onClick = onRetry) { Text("重试创建") }
                            TextButton(onClick = onRemove) { Text("移除记录") }
                        } else {
                            Button(onClick = onRetry) { Text("重试任务") }
                            TextButton(onClick = onRemove) { Text("移除记录") }
                        }
                    }
                    local == LocalOperationState.TERMINAL -> {
                        if (retryable > 0 && operation.serverState in setOf("PARTIAL", "FAILED")) {
                            Button(onClick = onRetry) {
                                Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("重试未完成项")
                            }
                        }
                        if (operation.logId != null) {
                            TextButton(onClick = onOpenLogs) {
                                Icon(Icons.Rounded.ReceiptLong, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("查看日志")
                            }
                        }
                    }
                }
            }
            if (local == LocalOperationState.TERMINAL && operation.logId == null) {
                Text(
                    "本次日志已被删除或尚未生成。删除日志不会改变备份状态、副本或文件。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (paused && !otherServer) {
                Spacer(Modifier.height(6.dp))
                Text(
                    if (local == LocalOperationState.PAUSED_USER)
                        "已手动暂停。只有点击“继续”才会从这个任务已确认的分片续传。"
                    else "由系统回收或系统时限暂停。回到前台会自动恢复；也可以点击“继续”立即重试。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                Spacer(Modifier.height(10.dp))
                androidx.compose.material3.HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f),
                )
                Spacer(Modifier.height(4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    for ((index, item) in items.withIndex()) {
                        TaskItemRow(item, local, stopping, otherServer)
                        if (index != items.lastIndex) {
                            androidx.compose.material3.HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryStat(label: String, value: String, tint: Color = MaterialTheme.colorScheme.onSurface) {
    Column {
        Text(value, style = MaterialTheme.typography.labelLarge, color = tint)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun modeLabel(mode: String, requestedCount: Int?, actualCount: Int): String = when (mode) {
    "by_count" -> "按数量备份 · 输入 ${requestedCount ?: "—"} 项 · 本次处理 $actualCount 项"
    "retry" -> "手动重试未完成项 · $actualCount 项 · 新操作与新日志"
    else -> "逐项手动选择 · $actualCount 项"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskItemRow(item: PendingItemEntity, operationState: LocalOperationState, stopping: Boolean, otherServer: Boolean) {
    val targets = remember(item.targetsJson) { parseTargets(item.targetsJson) }
    val percent = if (item.sizeBytes > 0) {
        ((item.receivedBytes.toDouble() / item.sizeBytes) * 100.0).toInt().coerceIn(0, 100)
    } else null
    val stateText: String
    val stateColor: Color = when {
        item.action == "conflict" -> {
            stateText = "未写入 · 同名内容不同"; MaterialTheme.colorScheme.error
        }
        item.action == "noop" || item.serverItemState == "NOOP" -> {
            stateText = "无需操作 · 已满足"; statusColor(ServerBackupState.GREEN)
        }
        item.serverItemState == "DONE" -> {
            stateText = if (item.action == "reuse") "已补齐 ${item.verifiedCount}/${item.enabledCount}" else "已校验 ${item.verifiedCount}/${item.enabledCount}"
            statusColor(ServerBackupState.GREEN)
        }
        item.serverItemState == "NOOP" -> {
            stateText = "无需操作"; statusColor(ServerBackupState.GREEN)
        }
        item.serverItemState == "DOUBTFUL" -> {
            stateText = when {
                item.action == "conflict" -> "未写入 · 同名内容不同"
                item.enabledCount > 0 -> "未全部完成 ${item.verifiedCount}/${item.enabledCount}"
                else -> "未完成"
            }
            statusColor(ServerBackupState.BLUE)
        }
        item.serverItemState == "REPLICATING" -> {
            stateText = "服务器写入中 ${item.verifiedCount}/${item.enabledCount}"; statusColor(ServerBackupState.BLUE)
        }
        operationState == LocalOperationState.PAUSED_USER -> {
            stateText = "已暂停"; MaterialTheme.colorScheme.secondary
        }
        operationState == LocalOperationState.PAUSED_SYSTEM || otherServer -> {
            stateText = "已暂停"; MaterialTheme.colorScheme.secondary
        }
        stopping -> {
            stateText = "当前步骤完成后停止"; MaterialTheme.colorScheme.secondary
        }
        item.uploadState == "FAILED" -> {
            stateText = "上传未完成"; MaterialTheme.colorScheme.error
        }
        item.action == "reuse" -> {
            stateText = if (item.serverItemState == "WAITING_UPLOAD" || item.serverItemState == null) "等待服务器补齐" else "仅补缺失副本"
            statusColor(ServerBackupState.BLUE)
        }
        item.uploadState == "COMPLETED" -> {
            stateText = "已上传，等待服务器校验"; statusColor(ServerBackupState.BLUE)
        }
        item.uploadState == "UPLOADING" -> {
            stateText = "上传中 ${percent ?: 0}%"; statusColor(ServerBackupState.BLUE)
        }
        item.uploadState == "QUEUED" -> {
            stateText = "正在读取断点 / 排队"; statusColor(ServerBackupState.BLUE)
        }
        item.action == "upload" -> {
            stateText = "排队"; statusColor(ServerBackupState.BLUE)
        }
        else -> {
            stateText = when (item.serverItemState) {
                "WAITING_UPLOAD" -> "等待上传"
                "REPLICATING" -> "服务器写入中"
                else -> item.serverItemState ?: "准备中"
            }
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(32.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        if (MediaKind.fromWire(item.mediaKind) == MediaKind.IMAGE) Icons.Rounded.Image else Icons.Rounded.Movie,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    item.originalName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${MediaKind.fromWire(item.mediaKind).label} · ${formatBytes(item.sizeBytes)}" +
                        if (item.receivedBytes > 0 && item.sizeBytes > 0) " · 已确认 ${formatBytes(item.receivedBytes)}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                stateText,
                style = MaterialTheme.typography.labelSmall,
                color = stateColor,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
            )
        }
        if (item.action == "upload" && (item.uploadState == "UPLOADING" || (item.uploadState == "QUEUED" && item.receivedBytes > 0))) {
            Spacer(Modifier.height(7.dp))
            LinearProgressIndicator(
                progress = { (percent ?: 0) / 100f },
                modifier = Modifier.fillMaxWidth().padding(start = 42.dp).height(4.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                drawStopIndicator = {},
            )
        }
        val readable = item.hint ?: item.localError
        if (!readable.isNullOrBlank()) {
            Spacer(Modifier.height(5.dp))
            Text(
                readable,
                style = MaterialTheme.typography.bodySmall,
                color = if (stateColor == MaterialTheme.colorScheme.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 42.dp),
            )
        }
        if (targets.isNotEmpty()) {
            Spacer(Modifier.height(7.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(start = 42.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                for ((index, target) in targets.withIndex()) {
                    TargetChip(target, index)
                }
            }
        }
    }
}

@Composable
private fun TargetChip(target: TargetProgressDto, index: Int) {
    val state = target.state.uppercase()
    val tint = when (state) {
        "VERIFIED" -> statusColor(ServerBackupState.GREEN)
        "FAILED" -> MaterialTheme.colorScheme.error
        "COPYING" -> statusColor(ServerBackupState.BLUE)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val label = when (state) {
        "VERIFIED" -> "已校验"
        "FAILED" -> "未完成"
        "COPYING" -> "写入中"
        "PENDING" -> "等待"
        else -> state
    }
    Surface(shape = RoundedCornerShape(50), color = tint.copy(alpha = 0.095f)) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                target.displayName.ifBlank { "目录 ${index + 1}" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(82.dp),
            )
            Text("· $label", style = MaterialTheme.typography.labelSmall, color = tint)
        }
    }
}

private fun parseTargets(raw: String?): List<TargetProgressDto> {
    if (raw.isNullOrBlank()) return emptyList()
    return try {
        Json { ignoreUnknownKeys = true }.decodeFromString<List<TargetProgressDto>>(raw)
    } catch (_: Exception) {
        emptyList()
    }
}
