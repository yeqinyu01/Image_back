package com.example.image_back.ui.logs

import com.example.image_back.data.local.RestoreItemEntity
import com.example.image_back.data.local.RestoreTaskEntity
import com.example.image_back.data.local.RestoreTaskWithItems
import com.example.image_back.data.remote.LogDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveLogMappingTest {
    private fun item(
        ordinal: Int,
        state: String,
        name: String = "photo-$ordinal.jpg",
        errorMessage: String? = null,
    ) = RestoreItemEntity(
        taskId = "task-1",
        ordinal = ordinal,
        mediaId = "media-$ordinal",
        originalName = name,
        mediaKind = "image",
        mimeType = "image/jpeg",
        sizeBytes = 100,
        sha256 = "ignored-in-log",
        state = state,
        receivedBytes = if (state == "SAVED" || state == "ALREADY_EXISTS") 100 else 0,
        errorMessage = errorMessage,
    )

    private fun task(
        state: String,
        items: List<RestoreItemEntity>,
        createdAt: Long = 1_000,
        updatedAt: Long = 2_000,
    ) = RestoreTaskWithItems(
        RestoreTaskEntity(
            localId = "task-1",
            serverBaseUrl = "http://192.168.1.20:8787",
            albumId = "album-1",
            albumName = "Camera",
            createdAtMs = createdAt,
            updatedAtMs = updatedAt,
            state = state,
        ),
        items,
    )

    @Test
    fun `terminal phone save becomes a local save log with saved existing and downloaded totals`() {
        val entry = task(
            "COMPLETED",
            listOf(item(0, "SAVED"), item(1, "ALREADY_EXISTS")),
        ).toSaveLogEntry()

        assertNotNull(entry)
        entry!!
        assertEquals(LogOrigin.SAVE_TO_PHONE, entry.origin)
        assertEquals("save", entry.kind)
        assertEquals("保存到手机", kindLabel(entry.kind))
        assertEquals("task-1", entry.taskId)
        assertEquals(saveLogKey("task-1"), entry.id)
        assertEquals(2, entry.successCount)
        assertEquals("项已保存到手机（含已存在）", entry.successLabel)
        assertTrue(entry.doubtful.isEmpty())
        assertTrue(entry.notes.first().contains("新保存 1 项"))
        assertTrue(entry.notes.first().contains("已存在 1 项"))
        assertTrue(entry.notes.any { it.contains("不会修改服务器文件") })
        assertTrue(entry.notes.none { it.contains("ignored-in-log") || it.contains("sha256") })
        assertFalse(entry.canRetrySave)
        assertEquals(2_000L, entry.finalizedAt)
    }

    @Test
    fun `partial save lists only unfinished original names and can retry from the log`() {
        val entry = task(
            "PARTIAL",
            listOf(
                item(0, "SAVED"),
                item(1, "CONFLICT", "same-name.jpg", null),
                item(2, "FAILED", "offline.jpg", "网络连接中断"),
            ),
        ).toSaveLogEntry()!!

        assertEquals(1, entry.successCount)
        assertEquals(listOf("same-name.jpg", "offline.jpg"), entry.doubtful.map { it.name })
        assertTrue(entry.doubtful[0].reason!!.contains("同名但内容不同"))
        assertEquals("网络连接中断", entry.doubtful[1].reason)
        assertTrue(entry.canRetrySave)
        assertTrue(entry.notes.first().contains("失败 2 项"))
    }

    @Test
    fun `cancelled and active saves are distinguished`() {
        val cancelled = task(
            "CANCELLED",
            listOf(item(0, "SAVED"), item(1, "CANCELLED", "not-written.mp4")),
        ).toSaveLogEntry()!!
        assertEquals(1, cancelled.successCount)
        assertEquals(listOf("not-written.mp4"), cancelled.doubtful.map { it.name })
        assertEquals("保存已取消，未写入系统图集", cancelled.doubtful.single().reason)
        assertFalse(cancelled.canRetrySave)
        assertTrue(cancelled.notes.any { it.contains("已取消：") })

        assertNull(task("RUNNING", listOf(item(0, "RUNNING"))).toSaveLogEntry())
        assertNull(task("PAUSED_SYSTEM", listOf(item(0, "PENDING"))).toSaveLogEntry())
    }

    @Test
    fun `merge orders backup and save logs together and keeps origin specific ids`() {
        val server = listOf(
            LogDto(id = "new", kind = "manual", createdAt = 1_000, finalizedAt = 5_000, successCount = 3),
            LogDto(id = "old", kind = "backfill", createdAt = 3_000, finalizedAt = 3_000, successCount = 1),
        )
        val saves = listOf(
            task("COMPLETED", listOf(item(0, "SAVED")), createdAt = 1_500, updatedAt = 4_000),
            task("RUNNING", listOf(item(0, "RUNNING")), createdAt = 6_000, updatedAt = 6_000),
        )

        val entries = mergeLogEntries(server, saves)

        assertEquals(listOf("server:new", "save:task-1", "server:old"), entries.map { it.id })
        assertEquals("项全部启用目录已校验", entries.first().successLabel)
        assertEquals("backfill", entries.last().kind)
        assertEquals("旧文件补齐", kindLabel(entries.last().kind))
        assertEquals("照片备份", kindLabel("manual"))
        assertEquals("new", serverLogIdFromKey(serverLogKey("new")))
        assertEquals("task-1", saveTaskIdFromKey(saveLogKey("task-1")))
        assertEquals("save:task-1", serverLogIdFromKey(serverLogKey("save:task-1")))
        assertNull(serverLogIdFromKey(saveLogKey("task-1")))
        assertNull(saveTaskIdFromKey(serverLogKey("task-1")))
    }
}
