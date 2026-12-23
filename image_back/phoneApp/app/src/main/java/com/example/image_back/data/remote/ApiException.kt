package com.example.image_back.data.remote

class ApiException(
    val code: String,
    val httpStatus: Int,
    override val message: String,
    val retryable: Boolean,
) : Exception(message) {
    val isAuthentication: Boolean get() = code == "UNAUTHENTICATED" || httpStatus == 401
    val isNetwork: Boolean get() = httpStatus == 0
}

fun Throwable.userMessage(): String = when (this) {
    is ApiException -> when (code) {
        "UNAUTHENTICATED" -> "访问令牌无效或已失效，请到设置更新访问令牌"
        "NOT_FOUND" -> "服务器找不到该项，可能已被移除或服务数据已重置"
        "NO_ENABLED_TARGETS" -> "后端还没有启用的备份目录，请联系管理员先完成配置"
        "NAME_CONTENT_CONFLICT" -> "同一图集里已有同名但内容不同的文件，服务器拒绝覆盖，请查看日志"
        "INVALID_INPUT" -> message.ifBlank { "输入未通过服务器校验，请检查文件名、图集或数量" }
        "CHUNK_REJECTED" -> "分片未被服务器接受，将按服务器进度重试"
        "HASH_MISMATCH" -> "原文件内容或大小与声明不一致，本次未写入备份"
        "UPLOAD_STATE_INVALID" -> "上传会话状态已变化，将重新核对服务器进度"
        "BACKFILL_TIME_UNCHANGED" -> "本次补齐已失效，请先修改日期和时间再开启"
        "BATCH_LIMIT_EXCEEDED" -> "单次选择的日志过多，应用会自动分批处理"
        "TARGET_UNAVAILABLE" -> "有备份目录当前不可用，修复后可重试"
        "TARGET_NO_SPACE" -> "备份目录空间不足，请处理后重试"
        "TARGET_IO_ERROR" -> "备份目录写入失败，可稍后重试"
        "LIBRARY_ALBUM_UNAVAILABLE" -> "第一个备份盘上暂时没有这个图集可读取的已校验副本，请刷新后重试"
        "LIBRARY_MEDIA_UNAVAILABLE" -> "这个原文件在第一个备份盘上暂时不可读取，可能已被移动或该盘不可用，请刷新后重试"
        "THUMBNAIL_UNAVAILABLE" -> "这个缩略图暂时无法生成，仍可尝试查看或保存原文件"
        "RANGE_NOT_SATISFIABLE" -> "服务器无法返回需要的文件范围，将从头重试"
        "INVALID_RESPONSE" -> "服务响应格式不兼容，请确认后端版本与访问地址"
        else -> message.ifBlank { "服务器返回错误（$httpStatus）" }
    }
    is java.net.UnknownHostException -> "找不到服务器地址，请检查 IP、域名和网络"
    is java.net.ConnectException -> "无法连接服务器，请确认地址、端口和后端已启动"
    is java.net.SocketTimeoutException -> "连接服务器超时，请检查局域网连接后重试"
    is java.io.IOException -> "网络不可用或连接中断，将自动重试"
    else -> message?.takeIf { it.isNotBlank() } ?: "操作失败，请稍后重试"
}
