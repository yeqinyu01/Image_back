package com.example.image_back.ui.logs

import com.example.image_back.data.local.RestoreItemEntity
import com.example.image_back.data.local.RestoreTaskWithItems
import com.example.image_back.data.remote.DoubtfulDto
import com.example.image_back.data.remote.LogDto
import com.example.image_back.domain.RestoreItemState
import com.example.image_back.domain.RestoreTaskState
import com.example.image_back.domain.restoreProgress

internal const val SERVER_LOG_PREFIX = "server:"
internal const val SAVE_LOG_PREFIX = "save:"

internal fun serverLogKey(id: String): String = SERVER_LOG_PREFIX + id
internal fun saveLogKey(taskId: String): String = SAVE_LOG_PREFIX + taskId
internal fun serverLogIdFromKey(key: String): String? =
    key.removePrefix(SERVER_LOG_PREFIX).takeIf { key.startsWith(SERVER_LOG_PREFIX) }

internal fun saveTaskIdFromKey(key: String): String? =
    key.removePrefix(SAVE_LOG_PREFIX).takeIf { key.startsWith(SAVE_LOG_PREFIX) }

enum class LogOrigin { SERVER, SAVE_TO_PHONE }

/**
 * One row in the unified user log. Server backup logs and phone-save records
 * have different wording and capabilities, but share ordering, selection,
 * deletion and detail presentation.
 */
data class LogEntry(
    val id: String,
    val kind: String,
    val createdAt: Long,
    val finalizedAt: Long?,
    val successCount: Int,
    val doubtful: List<DoubtfulDto>,
    val notes: List<String>,
    val origin: LogOrigin,
    val taskId: String? = null,
    val canRetrySave: Boolean = false,
) {
    val displayTime: Long get() = finalizedAt ?: createdAt
    val isLocalSave: Boolean get() = origin == LogOrigin.SAVE_TO_PHONE
    val successLabel: String
        get() = if (isLocalSave) "项已保存到手机（含已存在）" else "项全部启用目录已校验"
}

internal fun LogDto.toLogEntry(): LogEntry = LogEntry(
    id = serverLogKey(id),
    kind = kind,
    createdAt = createdAt,
    finalizedAt = finalizedAt,
    successCount = successCount,
    doubtful = doubtful,
    notes = notes,
    origin = LogOrigin.SERVER,
)

private fun saveIssueReason(item: RestoreItemEntity): String {
    val message = item.errorMessage?.takeIf { it.isNotBlank() }
    return when (runCatching { RestoreItemState.valueOf(item.state) }.getOrNull()) {
        RestoreItemState.CONFLICT -> message ?: "手机图集中已有同名但内容不同的文件，未覆盖"
        RestoreItemState.FAILED -> message ?: "保存未完成"
        RestoreItemState.CANCELLED -> message ?: "保存已取消，未写入系统图集"
        else -> message ?: "未保存到手机"
    }
}

/**
 * A terminal restore task is already a durable local record of the fixed save
 * manifest. Present that same record as a save log instead of duplicating it
 * into another table. Active tasks stay on the online page as live progress.
 */
internal fun RestoreTaskWithItems.toSaveLogEntry(): LogEntry? {
    val taskRow = task
    val taskState = runCatching { RestoreTaskState.valueOf(taskRow.state) }.getOrNull() ?: return null
    if (taskState.isActive) return null
    val progress = restoreProgress(orderedItems)
    val issues = orderedItems
        .sortedBy { it.ordinal }
        .filter { item ->
            runCatching { RestoreItemState.valueOf(item.state) }.getOrNull()?.isSuccessful != true
        }
        .map { item -> DoubtfulDto(name = item.originalName, reason = saveIssueReason(item)) }
    val counts = buildString {
        append("本次新保存 ${progress.saved} 项，手机中已存在 ${progress.alreadyExists} 项")
        if (progress.failed > 0) append("，失败 ${progress.failed} 项")
        if (progress.cancelled > 0) append("，已取消 ${progress.cancelled} 项")
        append("。")
    }
    val notes = buildList {
        add(counts)
        when (taskState) {
            RestoreTaskState.CANCELLED -> add("保存已取消：已保存或已存在的原文件仍保留在手机中，未保存项未写入系统图集。")
            RestoreTaskState.PARTIAL, RestoreTaskState.FAILED ->
                add("未保存成功的项可重试；已保存或已存在的原文件仍保留在手机中。")
            RestoreTaskState.COMPLETED ->
                add("已保存的原文件现在可离线查看；保存本身不会修改服务器文件，也不会把备份状态写绿。")
            else -> Unit
        }
        add("这是本机保存日志，不是服务器备份日志；不会修改服务器文件、备份状态或服务器日志。")
    }
    val retryable = taskState.isRetryable && orderedItems.any { item ->
        runCatching { RestoreItemState.valueOf(item.state) }.getOrNull()?.isRetryable == true
    }
    return LogEntry(
        id = saveLogKey(taskRow.localId),
        kind = "save",
        createdAt = taskRow.createdAtMs,
        finalizedAt = taskRow.updatedAtMs,
        successCount = progress.saved + progress.alreadyExists,
        doubtful = issues,
        notes = notes,
        origin = LogOrigin.SAVE_TO_PHONE,
        taskId = taskRow.localId,
        canRetrySave = retryable,
    )
}

/** Newest displayed event first; both sources stay readable across server pagination. */
internal fun mergeLogEntries(
    serverLogs: List<LogDto>,
    finishedSaves: List<RestoreTaskWithItems>,
): List<LogEntry> =
    (serverLogs.map { it.toLogEntry() } + finishedSaves.mapNotNull { it.toSaveLogEntry() })
        .sortedWith(
            compareByDescending<LogEntry> { it.displayTime }
                .thenByDescending { it.createdAt }
                .thenByDescending { it.id },
        )
