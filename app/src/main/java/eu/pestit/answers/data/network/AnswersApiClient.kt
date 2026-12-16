package eu.pestit.answers.data.network

import eu.pestit.answers.data.model.AnswersResponse
import eu.pestit.answers.data.model.ApiErrorEnvelope
import eu.pestit.answers.data.model.TestInfoResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface FetchInfoResult {
    data class Success(val info: TestInfoResponse) : FetchInfoResult
    data class Error(
        val httpCode: Int?,
        val message: String,
        val retryAfterMs: Long? = null
    ) : FetchInfoResult
}

sealed interface FetchAnswersResult {
    data class Success(val data: AnswersResponse, val etag: String?) : FetchAnswersResult
    data object NotModified : FetchAnswersResult
    data class Error(
        val httpCode: Int?,
        val message: String,
        val retryAfterMs: Long? = null
    ) : FetchAnswersResult
}

interface AnswersApi {
    suspend fun fetchInfo(infoUrl: String): FetchInfoResult
    suspend fun fetchAnswers(answersUrl: String, ifNoneMatch: String? = null): FetchAnswersResult
}

class AnswersApiClient(
    private val client: OkHttpClient = defaultOkHttpClient(),
    private val json: Json = defaultJson()
) : AnswersApi {

    override suspend fun fetchInfo(infoUrl: String): FetchInfoResult {
        val request = try {
            Request.Builder()
                .url(infoUrl)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
        } catch (e: IllegalArgumentException) {
            return FetchInfoResult.Error(null, "Invalid URL: ${e.message}")
        }

        return try {
            executeAsync(request) { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@executeAsync FetchInfoResult.Error(
                        httpCode = response.code,
                        message = extractErrorMessage(response.code, body),
                        retryAfterMs = parseRetryAfterMs(response.header("Retry-After"))
                    )
                }
                val parsed = json.decodeFromString(TestInfoResponse.serializer(), body)
                FetchInfoResult.Success(parsed)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IOException) {
            FetchInfoResult.Error(null, e.message ?: "Network error")
        } catch (e: SerializationException) {
            FetchInfoResult.Error(null, "Invalid /info JSON: ${e.message}")
        }
    }

    override suspend fun fetchAnswers(
        answersUrl: String,
        ifNoneMatch: String?
    ): FetchAnswersResult {
        val request = try {
            val builder = Request.Builder()
                .url(answersUrl)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .get()
            if (!ifNoneMatch.isNullOrBlank()) {
                builder.header("If-None-Match", ifNoneMatch)
            }
            builder.build()
        } catch (e: IllegalArgumentException) {
            return FetchAnswersResult.Error(null, "Invalid URL: ${e.message}")
        }

        return try {
            executeAsync(request) { response ->
                if (response.code == 304) {
                    return@executeAsync FetchAnswersResult.NotModified
                }
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@executeAsync FetchAnswersResult.Error(
                        httpCode = response.code,
                        message = extractErrorMessage(response.code, body),
                        retryAfterMs = parseRetryAfterMs(response.header("Retry-After"))
                    )
                }
                val parsed = json.decodeFromString(AnswersResponse.serializer(), body)
                val etag = response.header("ETag")
                FetchAnswersResult.Success(parsed, etag)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IOException) {
            FetchAnswersResult.Error(null, e.message ?: "Network error")
        } catch (e: SerializationException) {
            FetchAnswersResult.Error(null, "Invalid answers JSON: ${e.message}")
        }
    }

    private suspend fun <T> executeAsync(
        request: Request,
        mapper: (Response) -> T
    ): T = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) {
                    cont.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    try {
                        val mapped = mapper(res)
                        if (cont.isActive) {
                            cont.resume(mapped)
                        }
                    } catch (t: Throwable) {
                        if (cont.isActive) {
                            cont.resumeWithException(t)
                        }
                    }
                }
            }
        })
    }

    private fun parseRetryAfterMs(header: String?): Long? {
        val raw = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        raw.toLongOrNull()?.let { seconds ->
            return (seconds * 1000L).coerceIn(500L, 60_000L)
        }
        val parsedMs = runCatching {
            ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant()
                .toEpochMilli()
        }.getOrNull() ?: return null
        return (parsedMs - System.currentTimeMillis()).coerceIn(500L, 60_000L)
    }

    private fun extractErrorMessage(code: Int, body: String): String {
        val envelope = runCatching {
            json.decodeFromString(ApiErrorEnvelope.serializer(), body)
        }.getOrNull()
        val detail = envelope?.error
        return if (detail != null) {
            "HTTP $code (${detail.code}): ${detail.message}"
        } else {
            "HTTP $code"
        }
    }

    companion object {
        private const val USER_AGENT = "cClient4Phone/1.0 (OnePlus12-CPH2581; Android)"

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        fun defaultJson(): Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }
    }
}
