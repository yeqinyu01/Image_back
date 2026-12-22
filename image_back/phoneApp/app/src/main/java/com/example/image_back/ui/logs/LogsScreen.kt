package com.example.image_back.ui.logs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.image_back.data.remote.DoubtfulDto
import com.example.image_back.ui.components.EmptyState
import com.example.image_back.ui.components.PageHeader
import com.example.image_back.ui.components.ToneBanner
import com.example.image_back.ui.theme.LocalBackupStatusColors
import com.example.image_back.util.formatDateTime

@Composable
fun LogsScreen(
    state: LogsUiState,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onEnterSelection: () -> Unit,
    onExitSelection: () -> Unit,
    onToggleSelected: (String) -> Unit,
    onSelectAll: () -> Unit,
    onDeleteOne: (String) -> Unit,
    onDeleteSelected: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetrySave: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var detailLog by remember { mutableStateOf<LogEntry?>(null) }
    var pendingSingle by remember { mutableStateOf<LogEntry?>(null) }
    var confirmBatch by remember { mutableStateOf(false) }

    Box(modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 18.dp,
                end = 18.dp,
                top = 22.dp,
                bottom = if (state.selectionMode) 120.dp else 34.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(15.dp),
        ) {
            item {
                PageHeader(
                    kicker = "ACTIVITY LOG · 操作记录",
                    title = "备份与保存日志",
                    subtitle = "每次备份、补齐和保存到手机结束后写一条简明结果：成功数量、有疑惑的原始文件名和其他提示。服务器备份日志与这台手机的保存日志都在这里查看。",
                    trailing = {
                        if (state.logs.isNotEmpty() && !state.deleting) {
                            if (state.selectionMode) {
                                TextButton(onClick = onExitSelection) { Text("取消") }
                            } else {
                                TextButton(onClick = onEnterSelection) { Text("选择") }
                            }
                        }
                        if (!state.selectionMode) {
                            IconButton(onClick = onRefresh, enabled = !state.loading && !state.deleting) {
                                if (state.loading) {
                                    CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新日志")
                                }
                            }
                        }
                    },
                )
            }
            if (state.deleting) {
                item {
                    Column {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp))
                        Spacer(Modifier.height(5.dp))
                        Text("正在删除日志…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (!state.serverReady && state.logs.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Rounded.ReceiptLong,
                        title = "连接后端后查看日志",
                        message = "服务器备份日志保存在服务器并永久保留；保存到手机的结果记在本机。请先在设置中保存服务器地址与访问令牌，再回来查看服务器日志。",
                        actionLabel = "去设置",
                        onAction = onOpenSettings,
                    )
                }
            } else if (state.logs.isEmpty() && state.loading) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 54.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp)
                        Spacer(Modifier.height(12.dp))
                        Text("正在读取永久日志…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                if (!state.serverReady) {
                    item {
                        ToneBanner(
                            icon = Icons.Rounded.Info,
                            title = "当前仅显示本机保存日志",
                            message = "服务器备份日志需要连接后端后查看；这台手机上已经结束的保存记录仍会保留在这里。",
                        )
                    }
                }
                if (state.error != null && state.logs.isNotEmpty()) {
                    item {
                        ToneBanner(
                            icon = Icons.Rounded.WarningAmber,
                            title = "刷新日志失败",
                            message = state.error,
                            actionLabel = "重试",
                            onAction = onRefresh,
                            tone = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (state.logs.isEmpty() && !state.loading) {
                    item {
                        if (state.error != null) {
                            EmptyState(
                                icon = Icons.Rounded.WarningAmber,
                                title = "日志加载失败",
                                message = state.error,
                                actionLabel = "重试",
                                onAction = onRefresh,
                            )
                        } else {
                            EmptyState(
                                icon = Icons.Rounded.ReceiptLong,
                                title = "还没有日志",
                                message = "完成一次备份任务、一轮旧文件补齐或一项保存到手机后，这里会出现一条结果。删除日志只删除记录，不会改变任何备份状态或文件。",
                                actionLabel = "刷新",
                                onAction = onRefresh,
                            )
                        }
                    }
                } else {
                    item {
                        ToneBanner(
                            icon = Icons.Rounded.Info,
                            message = "服务器备份的成功数量只统计全部启用目录均已校验的媒体；保存到手机日志单独标明“保存到手机”，不会计入服务器备份成功数。未完成或未保存的原始文件名和原因列在“有疑惑”。",
                        )
                    }
                    if (state.selectionMode) {
                        item {
                            Text(
                                "选择要删除的日志。只删除日志记录，不删除已备份或已保存到手机的文件，不改变绿蓝状态、副本记录或已校验结果。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }
                    items(state.logs, key = { it.id }) { log ->
                        LogCard(
                            log = log,
                            selectionMode = state.selectionMode,
                            selected = log.id in state.selectedIds,
                            deleting = state.deleting,
                            onToggle = { onToggleSelected(log.id) },
                            onOpen = { detailLog = log },
                            onDelete = { pendingSingle = log },
                            onRetry = {
                                log.taskId?.let(onRetrySave)
                                detailLog = null
                            },
                        )
                    }
                    item {
                        LogsFooter(
                            state = state,
                            onLoadMore = onLoadMore,
                            onRetry = onRefresh,
                        )
                    }
                }
            }
        }

        if (state.selectionMode) {
            LogsSelectionBar(
                state = state,
                onSelectAll = onSelectAll,
                onDelete = { confirmBatch = true },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    detailLog?.let { log ->
        LogDetailDialog(log = log, onDismiss = { detailLog = null }) {
            log.taskId?.let(onRetrySave)
            detailLog = null
        }
    }

    pendingSingle?.let { log ->
        AlertDialog(
            onDismissRequest = { pendingSingle = null },
            icon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("删除这条日志？") },
            text = {
                Column {
                    Text(
                        "仅删除日志记录，不删除已备份或已保存到手机的文件，不改变绿蓝状态、副本记录或已校验结果。删除后无法恢复。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(9.dp))
                    Text(
                        "${kindLabel(log.kind)} · ${formatDateTime(log.finalizedAt ?: log.createdAt)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingSingle = null
                        onDeleteOne(log.id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text("删除日志") }
            },
            dismissButton = { TextButton(onClick = { pendingSingle = null }) { Text("保留") } },
        )
    }

    if (confirmBatch) {
        AlertDialog(
            onDismissRequest = { confirmBatch = false },
            icon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("删除选中的 ${state.selectedIds.size} 条日志？") },
            text = {
                Text(
                    "仅删除这些日志记录，不删除已备份或已保存到手机的文件，不改变媒体绿蓝状态、副本记录或已校验结果。其他未选日志不受影响。删除后无法恢复。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmBatch = false
                        onDeleteSelected()
                    },
                    enabled = state.selectedIds.isNotEmpty() && !state.deleting,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text("删除所选日志") }
            },
            dismissButton = { TextButton(onClick = { confirmBatch = false }) { Text("保留") } },
        )
    }
}

internal fun kindLabel(kind: String): String = when (kind.lowercase()) {
    "save" -> "保存到手机"
    "backfill" -> "旧文件补齐"
    "verify", "verification" -> "备份复核"
    "manual", "by_count", "retry" -> "照片备份"
    else -> "记录"
}

@Composable
private fun LogCard(
    log: LogEntry,
    selectionMode: Boolean,
    selected: Boolean,
    deleting: Boolean,
    onToggle: () -> Unit,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    onRetry: () -> Unit,
) {
    val previewDoubtful = log.doubtful.take(3)
    val hiddenCount = log.doubtful.size - previewDoubtful.size
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selectionMode) {
                    Modifier.clickable(enabled = !deleting, onClick = onToggle)
                } else {
                    Modifier
                },
            ),
        shape = RoundedCornerShape(30.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 7.dp,
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
    ) {
        Column(Modifier.padding(start = 17.dp, end = 12.dp, top = 14.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                if (selectionMode) {
                    Checkbox(
                        checked = selected,
                        onCheckedChange = { onToggle() },
                        enabled = !deleting,
                        modifier = Modifier.padding(end = 3.dp),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                        ) {
                            Text(
                                kindLabel(log.kind),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            formatDateTime(log.finalizedAt ?: log.createdAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            log.successCount.toString(),
                            style = MaterialTheme.typography.headlineMedium,
                            color = LocalBackupStatusColors.current.green,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            log.successLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            SectionTitle("有疑惑", if (log.doubtful.isEmpty()) "无" else "${log.doubtful.size} 项")
            if (log.doubtful.isEmpty()) {
                Text("无", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                for (d in previewDoubtful) {
                    DoubtfulLine(d)
                }
                if (hiddenCount > 0) {
                    Text(
                        "还有 $hiddenCount 项有疑惑媒体，打开完整日志查看全部原始文件名。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
            Spacer(Modifier.height(9.dp))
            SectionTitle("其他注意提示", if (log.notes.isEmpty()) "无" else "${log.notes.size} 条")
            if (log.notes.isEmpty()) {
                Text("无", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                for (note in log.notes) {
                    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.Top) {
                        Text("·", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(5.dp))
                        Text(note, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Spacer(Modifier.height(7.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.48f))
            if (!selectionMode) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onOpen) { Text(if (log.doubtful.size > 3 || log.notes.size > 2) "查看完整日志" else "详情") }
                    if (log.canRetrySave) {
                        TextButton(onClick = onRetry, enabled = !deleting) { Text("重试未完成项") }
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onDelete, enabled = !deleting) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = "删除这条日志",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            } else {
                if (log.doubtful.size > 3 || log.notes.size > 2) {
                    TextButton(onClick = onOpen, enabled = !deleting) { Text("查看完整日志") }
                } else {
                    Spacer(Modifier.height(5.dp))
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String, count: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.width(6.dp))
        Text(count, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(3.dp))
}

@Composable
private fun DoubtfulLine(d: DoubtfulDto) {
    Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
            modifier = Modifier.padding(top = 1.dp),
        ) {
            Text(
                "?",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
        Spacer(Modifier.width(7.dp))
        Column(Modifier.weight(1f)) {
            Text(d.name, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            if (!d.reason.isNullOrBlank()) {
                Text(d.reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun LogsFooter(state: LogsUiState, onLoadMore: () -> Unit, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (state.error != null) {
            Text(
                state.error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(5.dp))
        }
        when {
            state.loadingMore -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("正在加载更早的日志…", style = MaterialTheme.typography.bodySmall)
            }
            state.nextCursor != null -> OutlinedButton(onClick = if (state.error != null) onRetry else onLoadMore) {
                Text(if (state.error != null) "重试加载" else "加载更早的日志")
            }
            state.serverReady && state.hasLoaded -> Text(
                "已显示全部服务器日志 · 本机保存记录保留到手动删除",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LogsSelectionBar(
    state: LogsUiState,
    onSelectAll: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 14.dp,
    ) {
        if (state.deleting) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(23.dp), strokeWidth = 2.5.dp)
                Spacer(Modifier.width(12.dp))
                Text("正在删除所选日志…", style = MaterialTheme.typography.titleSmall)
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("已选 ${state.selectedIds.size} 条", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (state.selectedIds.isEmpty()) "勾选日志后可批量删除" else "只删除日志，不删文件",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onSelectAll, enabled = state.logs.isNotEmpty()) { Text("全选") }
                Button(
                    onClick = onDelete,
                    enabled = state.selectedIds.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Icon(Icons.Rounded.DeleteOutline, null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("删除所选")
                }
            }
        }
    }
}

@Composable
private fun LogDetailDialog(log: LogEntry, onDismiss: () -> Unit, onRetry: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).widthIn(max = 520.dp).heightIn(max = 720.dp),
            shape = RoundedCornerShape(32.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
        ) {
            Column(Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("完整日志", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "${kindLabel(log.kind)} · ${formatDateTime(log.finalizedAt ?: log.createdAt)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                Spacer(Modifier.height(10.dp))
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            log.successCount.toString(),
                            style = MaterialTheme.typography.headlineMedium,
                            color = LocalBackupStatusColors.current.green,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            log.successLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                    Spacer(Modifier.height(13.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    Spacer(Modifier.height(11.dp))
                    SectionTitle("有疑惑的原始文件名", if (log.doubtful.isEmpty()) "无" else "${log.doubtful.size} 项")
                    if (log.doubtful.isEmpty()) {
                        Text("无", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        for (d in log.doubtful) DoubtfulLine(d)
                    }
                    Spacer(Modifier.height(11.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    Spacer(Modifier.height(11.dp))
                    SectionTitle("其他注意提示", if (log.notes.isEmpty()) "无" else "${log.notes.size} 条")
                    if (log.notes.isEmpty()) {
                        Text("无", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        for (note in log.notes) {
                            Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
                                Text("·", style = MaterialTheme.typography.bodyMedium)
                                Spacer(Modifier.width(6.dp))
                                Text(note, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    if (log.canRetrySave) {
                        Button(onClick = onRetry) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("重试未完成项")
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (log.isLocalSave) {
                                "本机保存日志保留在这台手机上，直到你删除日志或清除应用数据。删除保存日志不会删除手机里已保存的原文件，也不会修改服务器文件、备份状态或服务器日志。"
                            } else {
                                "用户日志只显示以上三类内容，不包含哈希、目录结果矩阵、内部错误码或堆栈。服务器日志永久保留；删除日志不会改变任何备份状态、副本记录或文件。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}
