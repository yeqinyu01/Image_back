package com.example.image_back.ui.settings

import android.app.DatePickerDialog
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.image_back.data.remote.BackfillDoubtfulDto
import com.example.image_back.data.remote.LogDto
import com.example.image_back.ui.components.PageHeader
import com.example.image_back.ui.components.ToneBanner
import com.example.image_back.util.calendarOf
import com.example.image_back.util.formatDateTime
import com.example.image_back.util.formatHour
import com.example.image_back.util.localDateTime
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onHost: (String) -> Unit,
    onPort: (String) -> Unit,
    onToken: (String) -> Unit,
    onTest: () -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
    onRefreshBackfill: () -> Unit,
    onPollBackfill: () -> Unit,
    onPickStartTime: (Long) -> Unit,
    onSetBackfill: (Boolean, Long?) -> Unit,
    onDeleteBackfillDoubtful: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var tokenVisible by rememberSaveable { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var pendingEnable by remember { mutableStateOf(false) }
    var pendingDate by remember { mutableStateOf<Pair<Int, Int>?>(null) } // month (0..11), day
    var pendingYear by remember { mutableStateOf<Int?>(null) }
    var pendingDeleteDoubt by remember { mutableStateOf<BackfillDoubtfulDto?>(null) }
    val context = LocalContext.current

    // Poll only while this tab is composed. Leaving Settings cancels this loop;
    // work continues on the server independently of whether the App is online.
    LaunchedEffect(Unit) {
        onRefreshBackfill()
        while (isActive) {
            delay(4_000)
            // Quiet refresh never clears the user's picked time.
            onPollBackfill()
        }
    }

    val startAt = state.selectedStartAt
    val backfill = state.backfill
    val saving = state.backfillSaving
    val deletingDoubt = state.backfillDeletingMediaId
    val backfillBusy = saving || deletingDoubt != null

    fun openPicker(enableAfter: Boolean) {
        pendingEnable = enableAfter
        showDatePicker = true
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        item {
            PageHeader(
                kicker = "CONNECTION · 连接与补齐",
                title = "设置",
                subtitle = "当前仅推荐局域网使用，非局域网出现数据泄露与软件无关",
            )
        }
        item {
            Surface(
                shape = RoundedCornerShape(30.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
                shadowElevation = 7.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Security, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text("服务器连接", style = MaterialTheme.typography.titleLarge)
                            Text(
                                if (state.configuredBaseUrl != null) "已保存 ${state.configuredBaseUrl}"
                                else "尚未保存服务器设置",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (state.hasStoredToken) {
                            Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primaryContainer) {
                                Row(
                                    Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Icon(Icons.Rounded.Lock, null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                    Text("令牌已加密保存", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(15.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.Top) {
                        OutlinedTextField(
                            value = state.host,
                            onValueChange = onHost,
                            shape = RoundedCornerShape(18.dp),
                            label = { Text("服务器 IP 或域名") },
                            placeholder = { Text("192.168.1.20") },
                            singleLine = true,
                            enabled = !state.testing && !state.saving,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = state.port,
                            onValueChange = onPort,
                            shape = RoundedCornerShape(18.dp),
                            label = { Text("端口") },
                            placeholder = { Text("8787") },
                            singleLine = true,
                            enabled = !state.testing && !state.saving,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(94.dp),
                        )
                    }
                    Spacer(Modifier.height(9.dp))
                    OutlinedTextField(
                        value = state.tokenInput,
                        onValueChange = onToken,
                        shape = RoundedCornerShape(18.dp),
                        label = { Text("访问令牌") },
                        placeholder = {
                            Text(if (state.hasStoredToken) "已安全保存（不回显明文），留空沿用" else "输入管理员生成的单客户端令牌")
                        },
                        singleLine = true,
                        enabled = !state.testing && !state.saving,
                        visualTransformation = if (tokenVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { tokenVisible = !tokenVisible }) {
                                Icon(
                                    if (tokenVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (tokenVisible) "隐藏令牌输入" else "显示令牌输入",
                                )
                            }
                        },
                        supportingText = {
                            Text(
                                if (state.hasStoredToken) "令牌使用 Android Keystore 的 AES-GCM 加密保存在应用私有目录，界面不会回显已保存的明文。"
                                else "保存后不在界面或日志中明文回显；清除应用数据后需要重新录入。",
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = onTest,
                            enabled = !state.testing && !state.saving,
                            modifier = Modifier.weight(1f).height(48.dp),
                        ) {
                            if (state.testing) {
                                CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(7.dp))
                                Text("正在测试…")
                            } else {
                                Text("测试连接")
                            }
                        }
                        Button(
                            onClick = onSave,
                            enabled = !state.testing && !state.saving,
                            modifier = Modifier.weight(1f).height(48.dp),
                        ) {
                            if (state.saving) {
                                CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                Spacer(Modifier.width(7.dp))
                                Text("正在保存…")
                            } else {
                                Text("验证并保存")
                            }
                        }
                    }
                    if (state.configuredBaseUrl != null && !state.testing && !state.saving && deletingDoubt == null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { showClearConfirm = true }) {
                                Text("清除服务器连接", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    state.test?.let { result ->
                        Spacer(Modifier.height(7.dp))
                        ConnectionResultBanner(result)
                    }
                    if (Build.VERSION.SDK_INT >= 37) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Android 17 首次测试或保存局域网连接时，系统会询问“本地网络”权限，请选择允许；若曾拒绝，需先在系统设置中为本应用开启本地网络，再回来重试。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(30.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
                shadowElevation = 7.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CalendarMonth, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text("旧文件补齐", style = MaterialTheme.typography.titleLarge)
                            Text(
                                "服务器把已有媒体复制到新增或重新启用的目录，不访问手机，不扫描新媒体。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (backfill != null) {
                            IconButton(
                                onClick = onRefreshBackfill,
                                enabled = !state.backfillLoading && !backfillBusy,
                            ) {
                                if (state.backfillLoading) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新补齐状态")
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    if (!state.hasStoredToken || state.configuredBaseUrl == null) {
                        ToneBanner(
                            icon = Icons.Rounded.Info,
                            message = "请先保存服务器连接和访问令牌，再设置旧文件补齐。补齐计划由后端执行，不要求 App 保持在线。",
                        )
                    } else if (backfill == null && state.backfillLoading) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 18.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("正在读取补齐计划…", style = MaterialTheme.typography.bodyMedium)
                        }
                    } else {
                        if (backfill != null) {
                            if (backfill.doubtful.isNotEmpty()) {
                                BackfillDoubtfulBlock(
                                    items = backfill.doubtful,
                                    deletingMediaId = deletingDoubt,
                                    onRequestDelete = { issue ->
                                        if (deletingDoubt == null && !saving) pendingDeleteDoubt = issue
                                    },
                                )
                            }
                            if (state.backfillDeleteError != null) {
                                Spacer(Modifier.height(9.dp))
                                ToneBanner(
                                    icon = Icons.Rounded.WarningAmber,
                                    title = "无法删除这条补齐疑惑",
                                    message = state.backfillDeleteError,
                                    tone = MaterialTheme.colorScheme.error,
                                )
                            }
                            Spacer(Modifier.height(13.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("开启旧文件补齐", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        if (backfill.enabled) "计划生效中；关闭会停止后续补齐，已校验副本保留。"
                                        else "开启时必须选择新的日期和时间；上一次失效的时间不能复用。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Switch(
                                    checked = backfill.enabled,
                                    enabled = !backfillBusy && !state.backfillLoading,
                                    onCheckedChange = { wantEnabled ->
                                        if (wantEnabled) {
                                            val picked = startAt
                                            val invalidated = backfill.invalidatedStartAt
                                            if (picked == null || (invalidated != null && picked == invalidated)) {
                                                openPicker(enableAfter = true)
                                            } else {
                                                onSetBackfill(true, picked)
                                            }
                                        } else {
                                            onSetBackfill(false, startAt)
                                        }
                                    },
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            Surface(
                                onClick = { if (!backfillBusy) openPicker(enableAfter = false) },
                                enabled = !backfillBusy && !state.backfillLoading,
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.58f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Rounded.Schedule, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(21.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("补齐起点（设备本地时间）", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            when {
                                                startAt == null -> "尚未选择日期和时间"
                                                backfill.invalidatedStartAt != null && startAt == backfill.invalidatedStartAt ->
                                                    "${formatHour(startAt)}（已失效）"
                                                else -> formatHour(startAt)
                                            },
                                            style = MaterialTheme.typography.titleMedium,
                                            color = if (backfill.invalidatedStartAt != null && startAt == backfill.invalidatedStartAt)
                                                MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    Text(
                                        if (saving) "正在保存…" else if (deletingDoubt != null) "正在删除…" else "修改",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            Spacer(Modifier.height(7.dp))
                            Text(
                                "输入的是你设备本地时区的“年月日时”，保存时转换为 UTC 毫秒。到期后即使服务器短暂离线，恢复且开关仍有效时也会继续。补齐全部完成会自动关闭开关并让该时间失效。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            backfill.lastResult?.let { last ->
                                Spacer(Modifier.height(12.dp))
                                LastBackfillResult(last)
                            }
                            if (state.backfillError != null) {
                                Spacer(Modifier.height(10.dp))
                                ToneBanner(
                                    icon = Icons.Rounded.WarningAmber,
                                    title = "补齐设置提示",
                                    message = state.backfillError,
                                    tone = MaterialTheme.colorScheme.error,
                                )
                            }
                        } else {
                            if (state.backfillError != null) {
                                ToneBanner(
                                    icon = Icons.Rounded.WarningAmber,
                                    title = "无法读取补齐设置",
                                    message = state.backfillError,
                                    actionLabel = "重试",
                                    onAction = onRefreshBackfill,
                                    tone = MaterialTheme.colorScheme.error,
                                )
                            } else {
                                ToneBanner(
                                    icon = Icons.Rounded.Info,
                                    message = "服务器尚未返回补齐设置。点右上角刷新重试。",
                                    actionLabel = "刷新",
                                    onAction = onRefreshBackfill,
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            ToneBanner(
                icon = Icons.Rounded.Security,
                title = "权限、隐私与范围",
                message = "应用只读取系统媒体库中你授权访问的照片和视频，预览与上传均为只读。原始字节中的 EXIF、位置和设备信息会原样保留在备份里；管理员可以读取备份目录。本版不提供端到端加密、去元数据、设备列表或自动扫描新款媒体。",
            )
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            icon = { Icon(Icons.Rounded.CloudOff, contentDescription = null) },
            title = { Text("清除服务器连接？") },
            text = {
                Text("将删除已保存的服务器地址和加密访问令牌，并停止在本机继续访问服务器。服务器上的备份日志与文件不会删除；已创建的任务和断点保留，但重新配置原服务器后才能继续。")
            },
            confirmButton = {
                Button(onClick = {
                    showClearConfirm = false
                    onClear()
                }) { Text("清除连接") }
            },
            dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text("取消") } },
        )
    }

    pendingDeleteDoubt?.let { issue ->
        AlertDialog(
            onDismissRequest = { if (deletingDoubt == null) pendingDeleteDoubt = null },
            icon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) },
            title = { Text("删除这条补齐疑惑？") },
            text = {
                Column {
                    Text(
                        "将删除「${issue.albumName}/${issue.originalName}」的旧文件补齐待办。以后旧文件补齐不会再尝试这个文件，也不会重复生成相同疑惑。",
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "不会删除备份目录、已校验副本或历史日志。以后从手机重新备份或重试这个文件，会自动恢复补齐资格。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteDoubt = null
                        onDeleteBackfillDoubtful(issue.mediaId)
                    },
                    enabled = deletingDoubt == null && !saving,
                ) {
                    Text(if (deletingDoubt == issue.mediaId) "正在删除…" else "删除")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteDoubt = null },
                    enabled = deletingDoubt == null,
                ) { Text("取消") }
            },
        )
    }

    if (showDatePicker) {
        val initial = startAt?.let(::calendarOf) ?: Calendar.getInstance()
        val dialog = remember(showDatePicker, initial.timeInMillis) {
            DatePickerDialog(
                context,
                { _, year, month, day ->
                    showDatePicker = false
                    pendingYear = year
                    pendingDate = month to day
                },
                initial.get(Calendar.YEAR),
                initial.get(Calendar.MONTH),
                initial.get(Calendar.DAY_OF_MONTH),
            ).apply {
                setOnCancelListener {
                    showDatePicker = false
                    pendingEnable = false
                }
            }
        }
        DisposableEffect(showDatePicker) {
            if (showDatePicker) dialog.show()
            onDispose { if (dialog.isShowing) dialog.dismiss() }
        }
    }

    val monthDay = pendingDate
    val year = pendingYear
    if (monthDay != null && year != null) {
        AlertDialog(
            onDismissRequest = {
                pendingDate = null
                pendingYear = null
                pendingEnable = false
            },
            icon = { Icon(Icons.Rounded.Schedule, null) },
            title = { Text("选择小时 · 本地时间") },
            text = {
                Column {
                    Text(
                        "${year}年${monthDay.first + 1}月${monthDay.second}日，选择 0～23 时（分钟固定为 00）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(9.dp))
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 264.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items((0..23).toList()) { hour ->
                            Surface(
                                onClick = {
                                    val selected = localDateTime(year, monthDay.first, monthDay.second, hour)
                                    pendingDate = null
                                    pendingYear = null
                                    onPickStartTime(selected)
                                    if (pendingEnable) onSetBackfill(true, selected)
                                    pendingEnable = false
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.66f),
                                modifier = Modifier.height(42.dp),
                            ) {
                                androidx.compose.foundation.layout.Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    Text(String.format(Locale.ROOT, "%02d:00", hour), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = {
                    pendingDate = null
                    pendingYear = null
                    pendingEnable = false
                }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ConnectionResultBanner(result: ConnectionTest) {
    val tone = when (result.kind) {
        TestKind.SUCCESS -> MaterialTheme.colorScheme.primary
        TestKind.AUTH, TestKind.INCOMPATIBLE -> MaterialTheme.colorScheme.secondary
        TestKind.INVALID, TestKind.UNREACHABLE, TestKind.ERROR -> MaterialTheme.colorScheme.error
    }
    val icon = when (result.kind) {
        TestKind.SUCCESS -> Icons.Rounded.CheckCircle
        TestKind.INVALID -> Icons.Rounded.Info
        TestKind.UNREACHABLE -> Icons.Rounded.CloudOff
        TestKind.AUTH -> Icons.Rounded.Lock
        TestKind.INCOMPATIBLE -> Icons.Rounded.WarningAmber
        TestKind.ERROR -> Icons.Rounded.WarningAmber
    }
    val title = when (result.kind) {
        TestKind.SUCCESS -> "连接检查通过"
        TestKind.INVALID -> "请检查输入"
        TestKind.UNREACHABLE -> "地址不可达"
        TestKind.AUTH -> "认证失败"
        TestKind.INCOMPATIBLE -> "服务版本不兼容"
        TestKind.ERROR -> "连接检查未通过"
    }
    ToneBanner(icon = icon, title = title, message = result.message, tone = tone)
}

@Composable
private fun BackfillDoubtfulBlock(
    items: List<BackfillDoubtfulDto>,
    deletingMediaId: String?,
    onRequestDelete: (BackfillDoubtfulDto) -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.24f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("待处理疑惑 · ${items.size} 项", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(3.dp))
            Text(
                "删除只会把这些文件从后续旧文件补齐中排除，不会删除备份文件或历史日志。重新从手机备份或重试该文件后，会自动恢复补齐资格。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for (item in items) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(15.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.84f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${item.albumName}/${item.originalName}",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                item.reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(5.dp))
                        TextButton(
                            onClick = { onRequestDelete(item) },
                            enabled = deletingMediaId == null,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            if (deletingMediaId == item.mediaId) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(17.dp))
                            }
                            Spacer(Modifier.width(3.dp))
                            Text(if (deletingMediaId == item.mediaId) "删除中…" else "删除")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LastBackfillResult(log: LogDto) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.53f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("最近一次补齐记录（历史）", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(3.dp))
            Text(
                "成功 ${log.successCount} 项 · 当时有疑惑 ${log.doubtful.size} 项 · ${formatDateTime(log.finalizedAt ?: log.createdAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (log.doubtful.isNotEmpty()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    "历史日志保留原文；它只作记录，不会让已删除的疑惑重新进入补齐队列。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (log.notes.isNotEmpty()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    log.notes.joinToString("；"),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
