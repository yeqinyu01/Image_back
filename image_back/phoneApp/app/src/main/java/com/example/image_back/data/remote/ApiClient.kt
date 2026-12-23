package com.example.image_back.data.remote

import com.example.image_back.domain.ApiProfile
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Thin typed client for the v1 App API. No health/status path ever receives a
 * target path: the App only knows album, original name, bytes and fingerprints.
 */
class ApiClient(
    private val client: OkHttpClient = defaultClient(),
    private val json: Json = defaultJson(),
) {
    suspend fun health(baseUrl: String): HealthDto {
        val text = execute(Request.Builder().url("$baseUrl/health").get().build())
        return decode("健康检查", text)
    }

    suspend fun queryStatus(profile: ApiProfile, request: StatusRequest): StatusResponse =
        decode(
            "状态查询",
            execute(
                authed(profile, "$API/api/v1/media/status")
                    .post(json.encodeToString(request).toRequestBody(JSON_MEDIA))
                    .build(),
            ),
        )

    suspend fun createOperation(
        profile: ApiProfile,
        idempotencyKey: String,
        request: CreateOperationRequest,
    ): OperationDto =
        decode(
            "创建备份任务",
            execute(
                authed(profile, "$API/api/v1/operations")
                    .header("Idempotency-Key", idempotencyKey)
                    .post(json.encodeToString(request).toRequestBody(JSON_MEDIA))
                    .build(),
            ),
        )

    suspend fun getOperation(profile: ApiProfile, operationId: String): OperationDto =
        decode(
            "查询任务进度",
            execute(authed(profile, "$API/api/v1/operations/$operationId").get().build()),
        )

    suspend fun getUpload(profile: ApiProfile, uploadId: String): UploadSessionDto =
        decode(
            "查询上传进度",
            execute(authed(profile, "$API/api/v1/uploads/$uploadId").get().build()),
        )

    suspend fun uploadChunk(
        profile: ApiProfile,
        uploadId: String,
        seq: Int,
        bytes: ByteArray,
        sha256: String,
    ): UploadSessionDto =
        decode(
            "上传分片",
            execute(
                authed(profile, "$API/api/v1/uploads/$uploadId/chunks/$seq")
                    .header("X-Chunk-SHA256", sha256)
                    .put(bytes.toRequestBody(OCTET_MEDIA))
                    .build(),
            ),
        )

    suspend fun completeUpload(profile: ApiProfile, uploadId: String) {
        execute(
            authed(profile, "$API/api/v1/uploads/$uploadId/complete")
                .post("{}".toRequestBody(JSON_MEDIA))
                .build(),
        )
    }

    suspend fun getLogs(profile: ApiProfile, limit: Int, cursor: String?): LogPageDto {
        val base = "${profile.baseUrl.trimEnd('/')}/api/v1/logs".toHttpUrlOrNull()
            ?: throw ApiException("INVALID_INPUT", 0, "服务器地址格式不正确", false)
        val url = base.newBuilder()
            .addQueryParameter("limit", limit.toString())
            .apply { if (!cursor.isNullOrBlank()) addQueryParameter("cursor", cursor) }
            .build()
        return decode(
            "读取日志",
            execute(
                Request.Builder()
                    .url(url.toString())
                    .header("Authorization", "Bearer ${profile.token}")
                    .get()
                    .build(),
            ),
        )
    }

    suspend fun deleteLog(profile: ApiProfile, id: String) {
        execute(authed(profile, "$API/api/v1/logs/$id").delete().build())
    }

    suspend fun deleteLogsBatch(profile: ApiProfile, ids: List<String>): BatchDeleteResultDto =
        decode(
            "删除日志",
            execute(
                authed(profile, "$API/api/v1/logs/batch-delete")
                    .post(json.encodeToString(ids).toRequestBody(JSON_MEDIA))
                    .build(),
            ),
        )

    suspend fun getBackfill(profile: ApiProfile): BackfillDto =
        decode(
            "读取补齐设置",
            execute(authed(profile, "$API/api/v1/settings/backfill").get().build()),
        )

    suspend fun updateBackfill(profile: ApiProfile, request: BackfillUpdateRequest): BackfillDto =
        decode(
            "保存补齐设置",
            execute(
                authed(profile, "$API/api/v1/settings/backfill")
                    .put(json.encodeToString(request).toRequestBody(JSON_MEDIA))
                    .build(),
            ),
        )

    suspend fun deleteBackfillDoubtful(profile: ApiProfile, mediaId: String): BackfillDto {
        val url = "${profile.baseUrl.trimEnd('/')}$API/api/v1/settings/backfill/doubtful"
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.addPathSegment(mediaId)
            ?.build()
            ?: throw ApiException("INVALID_INPUT", 0, "服务器地址格式不正确", false)
        return decode(
            "删除补齐疑惑",
            execute(authed(profile, url.toString()).delete().build()),
        )
    }

    suspend fun startVerification(profile: ApiProfile, mediaId: String): StartVerificationResponse =
        decode(
            "开始复核",
            execute(
                authed(profile, "$API/api/v1/media/$mediaId/verify")
                    .post("{}".toRequestBody(JSON_MEDIA))
                    .build(),
            ),
        )

    suspend fun getVerification(profile: ApiProfile, verificationId: String): VerificationDto =
        decode(
            "复核结果",
            execute(authed(profile, "$API/api/v1/verifications/$verificationId").get().build()),
        )

    suspend fun getOnlineAlbums(
        profile: ApiProfile,
        limit: Int = 50,
        cursor: String? = null,
    ): OnlineAlbumPageDto {
        val url = onlineUrl(profile, "albums").newBuilder()
            .addQueryParameter("limit", limit.toString())
            .apply { if (!cursor.isNullOrBlank()) addQueryParameter("cursor", cursor) }
            .build()
        return decode("读取在线图集", execute(authed(profile, url.toString()).get().build()))
    }

    suspend fun getOnlineAlbumMedia(
        profile: ApiProfile,
        albumId: String,
        limit: Int = 60,
        cursor: String? = null,
    ): OnlineAlbumMediaPageDto {
        val url = onlineUrl(profile, "albums", albumId, "media").newBuilder()
            .addQueryParameter("limit", limit.toString())
            .apply { if (!cursor.isNullOrBlank()) addQueryParameter("cursor", cursor) }
            .build()
        return decode("读取在线图集媒体", execute(authed(profile, url.toString()).get().build()))
    }

    /**
     * URLs never contain the token. Coil and ExoPlayer use an authenticated
     * OkHttp client that adds the header to each request, including Range
     * requests. All path segments are encoded here rather than concatenated.
     */
    fun onlineThumbnailUrl(profile: ApiProfile, mediaId: String): String =
        onlineUrl(profile, "media", mediaId, "thumbnail").toString()

    fun onlineContentUrl(profile: ApiProfile, mediaId: String): String =
        onlineUrl(profile, "media", mediaId, "content").toString()

    /** Caller owns and must close the response. Used by the resume-capable restore engine. */
    fun newOnlineContentCall(
        profile: ApiProfile,
        mediaId: String,
        offsetBytes: Long? = null,
        ifRangeEtag: String? = null,
    ): Call {
        val request = Request.Builder()
            .url(onlineContentUrl(profile, mediaId))
            .header("Authorization", "Bearer ${profile.token}")
            .header("Accept-Encoding", "identity")
            .apply {
                if (offsetBytes != null && offsetBytes > 0) {
                    header("Range", "bytes=$offsetBytes-")
                    if (!ifRangeEtag.isNullOrBlank()) header("If-Range", ifRangeEtag)
                }
            }
            .get()
            .build()
        return client.newCall(request)
    }

    /** Consumes an error body and maps the standard envelope to the shared exception type. */
    fun onlineError(response: Response): ApiException = response.use {
        errorFrom(it.code, it.body?.string().orEmpty())
    }

    private fun onlineUrl(profile: ApiProfile, vararg tail: String): okhttp3.HttpUrl {
        val base = profile.baseUrl.trimEnd('/').toHttpUrlOrNull()
            ?: throw ApiException("INVALID_INPUT", 0, "服务器地址格式不正确", false)
        val builder = base.newBuilder()
        for (segment in listOf("api", "v1", "library") + tail) builder.addPathSegment(segment)
        return builder.build()
    }

    private fun authed(profile: ApiProfile, url: String): Request.Builder {
        val absolute = if (url.startsWith("http://") || url.startsWith("https://")) url
        else "${profile.baseUrl.trimEnd('/')}$url"
        return Request.Builder()
            .url(absolute)
            .header("Authorization", "Bearer ${profile.token}")
    }

    /**
     * Both waiting for headers and consuming the body happen on Dispatchers.IO.
     * Resuming a suspendCancellableCoroutine returns to the caller's dispatcher
     * (usually Main from a ViewModel), so reading ResponseBody outside this
     * block would trigger NetworkOnMainThreadException for non-trivial bodies.
     */
    private suspend fun execute(request: Request): String = withContext(Dispatchers.IO) {
        val response: Response = client.newCall(request).awaitResponse()
        response.use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw errorFrom(it.code, text)
            text
        }
    }

    private fun errorFrom(status: Int, body: String): ApiException {
        val envelope = try {
            json.decodeFromString<ErrorEnvelope>(body)
        } catch (_: Exception) {
            null
        }
        val dto = envelope?.error
        return if (dto != null) {
            ApiException(
                code = dto.code.ifBlank { if (status == 401) "UNAUTHENTICATED" else "UNKNOWN" },
                httpStatus = status,
                message = dto.message,
                retryable = dto.retryable || status >= 500,
            )
        } else {
            ApiException(
                code = if (status == 401) "UNAUTHENTICATED" else "UNKNOWN",
                httpStatus = status,
                message = "服务器返回 HTTP $status",
                retryable = status >= 500 || status == 429,
            )
        }
    }

    private inline fun <reified T> decode(what: String, text: String): T = try {
        json.decodeFromString<T>(text)
    } catch (e: SerializationException) {
        throw ApiException(
            code = "INVALID_RESPONSE",
            httpStatus = 200,
            message = "$what 响应无法解析：${e.message?.take(120).orEmpty()}",
            retryable = false,
        )
    } catch (e: IllegalArgumentException) {
        throw ApiException(
            code = "INVALID_RESPONSE",
            httpStatus = 200,
            message = "$what 响应无法解析：${e.message?.take(120).orEmpty()}",
            retryable = false,
        )
    }

    companion object {
        const val API = ""
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val OCTET_MEDIA = "application/octet-stream".toMediaType()

        fun defaultJson(): Json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}

private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (continuation.isActive) continuation.resume(response)
            else response.close()
        }
    })
}
