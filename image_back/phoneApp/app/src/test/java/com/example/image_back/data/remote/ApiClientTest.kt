package com.example.image_back.data.remote

import com.example.image_back.domain.ApiProfile
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var api: ApiClient
    private lateinit var profile: ApiProfile

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = ApiClient()
        profile = ApiProfile("http://127.0.0.1:${server.port}", "test-secret-token")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun json(body: String, code: Int = 200) = MockResponse()
        .setResponseCode(code)
        .setHeader("Content-Type", "application/json; charset=utf-8")
        .setBody(body)

    @Test
    fun `health is unauthenticated and parses api version and readiness`() = runBlocking {
        server.enqueue(json("""{"version":"1.2.3","apiVersion":1,"ready":true}"""))
        val health = api.health(profile.baseUrl)
        assertEquals("1.2.3", health.version)
        assertEquals(1, health.apiVersion)
        assertTrue(health.ready)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/health", request.path)
        assertEquals(null, request.getHeader("Authorization"))
    }

    @Test
    fun `status request sends bearer token and original identity fields`() = runBlocking {
        server.enqueue(
            json(
                """{"items":[{"albumName":"Camera","originalName":"IMG_1.jpg","sizeBytes":123,"sha256":"abc","state":"blue","verifiedCount":2,"enabledCount":3,"lastConfirmedAt":1700000000000,"conflict":false,"mediaId":"m1","targets":[{"targetId":"a","displayName":"A盘","state":"VERIFIED"},{"targetId":"c","displayName":"C盘","state":"FAILED","reason":"只读"}]}]}""",
            ),
        )
        val request = StatusRequest(
            listOf(
                StatusQueryItem(
                    albumName = "Camera",
                    originalName = "IMG_1.jpg",
                    mediaKind = "image",
                    mimeType = "image/jpeg",
                    sizeBytes = 123,
                    sha256 = "abc",
                ),
            ),
        )
        val result = api.queryStatus(profile, request)
        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/api/v1/media/status", recorded.path)
        assertEquals("Bearer test-secret-token", recorded.getHeader("Authorization"))
        val postedBody = recorded.body.readUtf8()
        assertTrue(postedBody.contains("\"sha256\":\"abc\""))
        assertFalse(postedBody.contains("secret"))
        val dto = result.items.single()
        assertEquals("blue", dto.state)
        assertEquals(2, dto.verifiedCount)
        assertEquals("m1", dto.mediaId)
        assertEquals(listOf("VERIFIED", "FAILED"), dto.targets.map { it.state })
    }

    @Test
    fun `standard error envelope maps to non retryable auth exception`() {
        server.enqueue(
            json(
                """{"error":{"code":"UNAUTHENTICATED","message":"bad token","retryable":false}}""",
                code = 401,
            ),
        )
        val error = assertThrows(ApiException::class.java) {
            runBlocking {
                api.queryStatus(profile, StatusRequest(emptyList()))
            }
        }
        assertEquals("UNAUTHENTICATED", error.code)
        assertTrue(error.isAuthentication)
        assertFalse(error.retryable)
        assertEquals(401, error.httpStatus)
        server.takeRequest()
    }

    @Test
    fun `retryable server error keeps retryable classification`() {
        server.enqueue(
            json(
                """{"error":{"code":"TARGET_IO_ERROR","message":"disk busy","retryable":true}}""",
                code = 500,
            ),
        )
        val error = assertThrows(ApiException::class.java) {
            runBlocking { api.getBackfill(profile) }
        }
        assertEquals("TARGET_IO_ERROR", error.code)
        assertTrue(error.retryable)
        assertTrue(error.userMessage().contains("写入失败"))
    }

    @Test
    fun `invalid success body is reported as incompatible response`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("not-json"))
        val error = assertThrows(ApiException::class.java) {
            runBlocking { api.health(profile.baseUrl) }
        }
        assertEquals("INVALID_RESPONSE", error.code)
        assertFalse(error.retryable)
        assertTrue(error.userMessage().contains("不兼容"))
    }

    @Test
    fun `create operation sends idempotency key and snapshot then parses upload action`() = runBlocking {
        server.enqueue(
            json(
                """{"id":"op-1","kind":"manual","albumName":"Camera","state":"OPEN","items":[{"ordinal":0,"action":"upload","state":"WAITING_UPLOAD","uploadSessionId":"up-1","enabledCount":2}]}""",
            ),
        )
        val request = CreateOperationRequest(
            albumName = "Camera",
            mode = "by_count",
            requestedCount = 2,
            items = listOf(
                OperationItemInput(
                    ordinal = 0,
                    albumName = "Camera",
                    originalName = "IMG_1.jpg",
                    mediaKind = "image",
                    mimeType = "image/jpeg",
                    sizeBytes = 123,
                    sha256 = "abc",
                ),
            ),
        )
        val op = api.createOperation(profile, "idem-key-1", request)
        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/api/v1/operations", recorded.path)
        assertEquals("idem-key-1", recorded.getHeader("Idempotency-Key"))
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("\"mode\":\"by_count\""))
        assertTrue(body.contains("\"requestedCount\":2"))
        assertTrue(body.contains("\"originalName\":\"IMG_1.jpg\""))
        assertEquals("op-1", op.id)
        assertEquals("up-1", op.items.single().uploadSessionId)
        assertEquals("WAITING_UPLOAD", op.items.single().state)
    }

    @Test
    fun `chunk put carries exact raw bytes digest and octet content type`() = runBlocking {
        server.enqueue(
            json("""{"id":"up-1","chunkSize":4194304,"receivedBytes":5,"nextChunk":1,"state":"UPLOADING"}"""),
        )
        val bytes = byteArrayOf(0, 1, 2, 3, 4)
        val progress = api.uploadChunk(profile, "up-1", 0, bytes, "digest")
        val recorded = server.takeRequest()
        assertEquals("PUT", recorded.method)
        assertEquals("/api/v1/uploads/up-1/chunks/0", recorded.path)
        assertEquals("digest", recorded.getHeader("X-Chunk-SHA256"))
        assertTrue(recorded.getHeader("Content-Type")!!.startsWith("application/octet-stream"))
        assertArrayEquals(bytes, recorded.body.readByteArray())
        assertEquals(5, progress.receivedBytes)
        assertEquals(1, progress.nextChunk)
    }

    @Test
    fun `logs page uses cursor and deleting batch sends plain id array`() = runBlocking {
        server.enqueue(
            json(
                """{"logs":[{"id":"l1","kind":"backfill","createdAt":100,"finalizedAt":200,"successCount":3,"doubtful":[{"name":"VID_1.mp4","reason":"仅完成 2/3 个目录"}],"notes":["补齐已完成，开关和时间已失效"]}],"nextCursor":"next+/="}""",
            ),
        )
        val page = api.getLogs(profile, 30, "abc+/=")
        val get = server.takeRequest()
        assertEquals("/api/v1/logs?limit=30&cursor=abc%2B%2F%3D", get.path)
        assertEquals("next+/=", page.nextCursor)
        assertEquals("VID_1.mp4", page.logs.single().doubtful.single().name)
        assertEquals(3, page.logs.single().successCount)

        server.enqueue(json("""{"deletedIds":["l1"],"notFoundIds":["missing"]}"""))
        val result = api.deleteLogsBatch(profile, listOf("l1", "missing"))
        val delete = server.takeRequest()
        assertEquals("/api/v1/logs/batch-delete", delete.path)
        assertEquals("""["l1","missing"]""", delete.body.readUtf8())
        assertEquals(listOf("l1"), result.deletedIds)
        assertEquals(listOf("missing"), result.notFoundIds)
    }

    @Test
    fun `backfill update sends UTC millisecond start and parses plan state`() = runBlocking {
        server.enqueue(
            json(
                """{"enabled":true,"startAt":1700000000000,"updatedAt":1,"plan":{"id":"p1","state":"SCHEDULED","startAt":1700000000000}}""",
            ),
        )
        val dto = api.updateBackfill(
            profile,
            BackfillUpdateRequest(enabled = true, startAt = 1_700_000_000_000L),
        )
        val recorded = server.takeRequest()
        assertEquals("PUT", recorded.method)
        assertEquals("/api/v1/settings/backfill", recorded.path)
        assertEquals("""{"enabled":true,"startAt":1700000000000}""", recorded.body.readUtf8())
        assertTrue(dto.enabled)
        assertEquals("SCHEDULED", dto.plan?.state)
    }

    @Test
    fun `backfill doubt delete targets one encoded media id and parses the live list`() = runBlocking {
        server.enqueue(
            json(
                """{"enabled":false,"doubtful":[],"plan":{"id":"p1","state":"COMPLETED"},"lastResult":{"id":"l1","kind":"backfill","createdAt":100,"successCount":4,"doubtful":[{"name":"old.heic","reason":"历史原因"}]}}""",
            ),
        )
        val dto = api.deleteBackfillDoubtful(profile, "media/with space")
        val recorded = server.takeRequest()
        assertEquals("DELETE", recorded.method)
        assertEquals("/api/v1/settings/backfill/doubtful/media%2Fwith%20space", recorded.path)
        assertEquals("Bearer test-secret-token", recorded.getHeader("Authorization"))
        assertTrue(dto.doubtful.isEmpty())
        // Historical log entries are intentionally not rewritten by a delete.
        assertEquals("old.heic", dto.lastResult?.doubtful?.single()?.name)
        assertEquals("COMPLETED", dto.plan?.state)
    }

    @Test
    fun `complete post is idempotent-shaped and accepts empty success body`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        api.completeUpload(profile, "up-1")
        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/api/v1/uploads/up-1/complete", recorded.path)
        assertEquals("Bearer test-secret-token", recorded.getHeader("Authorization"))
        assertNotNull(recorded.body.readUtf8())
    }
}
