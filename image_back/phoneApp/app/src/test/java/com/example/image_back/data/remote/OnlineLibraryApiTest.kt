package com.example.image_back.data.remote

import com.example.image_back.domain.ApiProfile
import com.example.image_back.domain.MediaKind
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OnlineLibraryApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: ApiClient
    private lateinit var profile: ApiProfile

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = ApiClient()
        profile = ApiProfile("http://127.0.0.1:${server.port}", "online-secret-token")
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
    fun `albums read is authenticated and parses canonical name and counts`() = runBlocking {
        server.enqueue(
            json(
                """{"items":[{"albumId":"a+/1","name":"Pictures","availableCount":3,"imageCount":2,"videoCount":1,"totalBytes":900,"coverMediaId":"cover-1"}],"nextCursor":"next+/="}""",
            ),
        )
        val page = api.getOnlineAlbums(profile, limit = 50)
        val recorded = server.takeRequest()
        assertEquals("GET", recorded.method)
        assertEquals("/api/v1/library/albums?limit=50", recorded.path)
        assertEquals("Bearer online-secret-token", recorded.getHeader("Authorization"))
        assertFalse(recorded.path!!.contains("online-secret-token"))
        val album = page.items.single()
        assertEquals("a+/1", album.albumId)
        assertEquals("Pictures", album.name)
        assertEquals(3, album.availableCount)
        assertEquals(1, album.videoCount)
        assertEquals("next+/=", page.nextCursor)
        assertEquals("cover-1", album.coverMediaId)
    }

    @Test
    fun `album id and cursor are encoded as data not raw path or query`() = runBlocking {
        server.enqueue(json("""{"album":{"albumId":"a+/1","name":"A","availableCount":1,"imageCount":1,"videoCount":0,"totalBytes":5},"items":[],"nextCursor":null}"""))
        api.getOnlineAlbumMedia(profile, "a+/1", limit = 60, cursor = "c&d=/")
        val recorded = server.takeRequest()
        val url = recorded.requestUrl!!
        assertEquals(listOf("api", "v1", "library", "albums", "a+/1", "media"), url.pathSegments)
        assertTrue(recorded.path!!.contains("a+%2F1"))
        assertEquals("c&d=/", url.queryParameter("cursor"))
        assertEquals("60", url.queryParameter("limit"))
        assertEquals("Bearer online-secret-token", recorded.getHeader("Authorization"))
    }

    @Test
    fun `media DTO maps to domain URLs without embedding token`() = runBlocking {
        server.enqueue(
            json(
                """{"album":{"albumId":"a1","name":"Camera","availableCount":1,"imageCount":0,"videoCount":1,"totalBytes":42},"items":[{"mediaId":"m+/1","originalName":"VID_1.mp4","mediaKind":"video","mimeType":"video/mp4","sizeBytes":42,"sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dateAdded":1700000000000,"durationMs":5000}],"nextCursor":null}""",
            ),
        )
        val page = api.getOnlineAlbumMedia(profile, "a1")
        val media = page.items.single().toDomain(api, profile)
        assertEquals(MediaKind.VIDEO, media.mediaKind)
        assertEquals(5000L, media.durationMs)
        assertTrue(media.thumbnailUrl.endsWith("/api/v1/library/media/m+%2F1/thumbnail"))
        assertTrue(media.contentUrl.endsWith("/api/v1/library/media/m+%2F1/content"))
        assertFalse(media.thumbnailUrl.contains("online-secret-token"))
        assertFalse(media.contentUrl.contains("online-secret-token"))
        assertEquals(42, page.album.totalBytes)
    }

    @Test
    fun `content call uses bearer range and identity encoding but token never query`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 4-7/8")
                .setHeader("ETag", "\"strong-etag\"")
                .setBody("5678"),
        )
        val call = api.newOnlineContentCall(
            profile,
            "m+/1",
            offsetBytes = 4,
            ifRangeEtag = "\"strong-etag\"",
        )
        call.execute().use { response ->
            assertEquals(206, response.code)
            assertEquals("5678", response.body!!.string())
        }
        val recorded = server.takeRequest()
        assertEquals("GET", recorded.method)
        assertEquals("Bearer online-secret-token", recorded.getHeader("Authorization"))
        assertEquals("bytes=4-", recorded.getHeader("Range"))
        assertEquals("\"strong-etag\"", recorded.getHeader("If-Range"))
        assertEquals("identity", recorded.getHeader("Accept-Encoding"))
        assertEquals("/api/v1/library/media/m+%2F1/content", recorded.requestUrl!!.encodedPath)
        assertFalse(recorded.path!!.contains("online-secret-token"))
    }

    @Test
    fun `full content call has no range and online error uses standard envelope`() {
        server.enqueue(json("""{"error":{"code":"LIBRARY_MEDIA_UNAVAILABLE","message":"gone","retryable":false}}""", 404))
        val response = api.newOnlineContentCall(profile, "m1").execute()
        assertFalse(response.isSuccessful)
        val recorded = server.takeRequest()
        assertEquals(null, recorded.getHeader("Range"))
        val error = api.onlineError(response)
        assertEquals("LIBRARY_MEDIA_UNAVAILABLE", error.code)
        assertEquals(404, error.httpStatus)
        assertFalse(error.retryable)
        assertTrue(error.userMessage().contains("不可读取"))
    }

    @Test
    fun `invalid online metadata is rejected instead of trusted for save`() {
        val dto = OnlineMediaDto(
            mediaId = "m1",
            originalName = "x.jpg",
            mediaKind = "image",
            mimeType = "image/jpeg",
            sizeBytes = 10,
            sha256 = "not-a-sha256",
        )
        val error = assertThrows(ApiException::class.java) { dto.toDomain(api, profile) }
        assertEquals("INVALID_RESPONSE", error.code)
        assertFalse(error.retryable)
    }
}
