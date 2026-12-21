package com.example.image_back.transfer

sealed interface RangeDecision {
    data class Append(val offset: Long, val expectedLength: Long) : RangeDecision
    data class AcceptFull(val expectedLength: Long) : RangeDecision
    data class Reject(val reason: String) : RangeDecision
}

/**
 * Interprets the status and Content-Range of a restore download before any
 * bytes are appended to a partial file. A 200 after asking for a range means
 * the server chose to send the entire representation, so the old partial
 * bytes must be discarded rather than concatenated.
 */
fun decideRangeResponse(
    statusCode: Int,
    requestedOffset: Long,
    expectedSize: Long,
    contentRange: String?,
): RangeDecision {
    if (expectedSize <= 0 || requestedOffset < 0 || requestedOffset > expectedSize) {
        return RangeDecision.Reject("下载起点或期望大小不合法")
    }
    if (statusCode == 200) {
        if (requestedOffset == 0L) return RangeDecision.AcceptFull(expectedSize)
        // If-Range mismatch or a server deliberately ignoring Range. Restart.
        return RangeDecision.AcceptFull(expectedSize)
    }
    if (statusCode != 206) return RangeDecision.Reject("服务器返回了无法识别的下载状态")
    if (requestedOffset == 0L) return RangeDecision.Reject("未请求分段却返回了部分内容")
    val match = Regex("^bytes (\\d+)-(\\d+)/(\\d+|[*])$").matchEntire(contentRange?.trim().orEmpty())
        ?: return RangeDecision.Reject("206 响应缺少有效的 Content-Range")
    val start = match.groupValues[1].toLongOrNull()
    val end = match.groupValues[2].toLongOrNull()
    val total = match.groupValues[3].toLongOrNull()
    if (start == null || end == null || total == null) return RangeDecision.Reject("Content-Range 数值无效")
    if (start != requestedOffset || total != expectedSize || end < start || end >= expectedSize) {
        return RangeDecision.Reject("服务器返回的范围与请求或文件大小不一致")
    }
    val expected = end - start + 1
    if (expected != expectedSize - requestedOffset) {
        return RangeDecision.Reject("服务器返回的部分文件长度不完整")
    }
    return RangeDecision.Append(requestedOffset, expected)
}

fun safeResumeOffset(partialBytes: Long, expectedSize: Long): Long =
    if (partialBytes in 0..expectedSize) partialBytes else 0L
