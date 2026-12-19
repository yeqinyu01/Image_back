package com.example.image_back.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "—"
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return if (value >= 100 || value % 1.0 == 0.0) {
        String.format(Locale.CHINA, "%.0f %s", value, units[unit])
    } else {
        String.format(Locale.CHINA, "%.1f %s", value, units[unit])
    }
}

fun formatDuration(ms: Long): String {
    if (ms <= 0) return "0:00"
    val total = ms / 1000
    val hour = total / 3600
    val min = (total % 3600) / 60
    val sec = total % 60
    return if (hour > 0) String.format(Locale.US, "%d:%02d:%02d", hour, min, sec)
    else String.format(Locale.US, "%d:%02d", min, sec)
}

fun formatDateTime(ms: Long?, pattern: String = "yyyy-MM-dd HH:mm"): String {
    if (ms == null || ms <= 0) return "—"
    return SimpleDateFormat(pattern, Locale.SIMPLIFIED_CHINESE).format(Date(ms))
}

fun formatTime(ms: Long?): String = formatDateTime(ms, "MM-dd HH:mm")

fun formatShortDate(ms: Long?): String = formatDateTime(ms, "yyyy-MM-dd")

fun formatHour(ms: Long): String = formatDateTime(ms, "yyyy-MM-dd HH:00")

/** Build a local-time timestamp for the requested calendar day and hour. */
fun localDateTime(year: Int, month: Int, day: Int, hour: Int): Long =
    Calendar.getInstance().apply {
        clear()
        set(year, month, day, hour, 0, 0)
    }.timeInMillis

fun calendarOf(ms: Long): Calendar = Calendar.getInstance().apply { timeInMillis = ms }

fun isSameLocalHour(a: Long?, b: Long?): Boolean {
    if (a == null || b == null) return false
    val ca = calendarOf(a)
    val cb = calendarOf(b)
    return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR) &&
        ca.get(Calendar.MONTH) == cb.get(Calendar.MONTH) &&
        ca.get(Calendar.DAY_OF_MONTH) == cb.get(Calendar.DAY_OF_MONTH) &&
        ca.get(Calendar.HOUR_OF_DAY) == cb.get(Calendar.HOUR_OF_DAY)
}

fun sha256Hex(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

fun nowMs(): Long = System.currentTimeMillis()
