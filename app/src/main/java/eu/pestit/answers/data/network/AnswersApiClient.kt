package eu.pestit.answers.data.network

import eu.pestit.answers.data.model.AnswersResponse
import eu.pestit.answers.data.model.ApiErrorEnvelope
import eu.pestit.answers.data.model.TestInfoResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed interface FetchInfoResult {
    data class Success(val info: TestInfoResponse) : FetchInfoResult
    data class Error(val httpCode: Int?, val message: String) : FetchInfoResult
}

sealed interface FetchAnswersResult {
    data class Success(val data: AnswersResponse, val etag: String?) : FetchAnswersResult
    data object NotModified : FetchAnswersResult
    data class Error(val httpCode: Int?, val message: String) : FetchAnswersResult
}

class AnswersApiClient(
    private val client: OkHttpClient = defaultOkHttpClient(),
    private val json: Json = defaultJson()
) {

    suspend fun fetchInfo(infoUrl: String): FetchInfoResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(infoUrl)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext FetchInfoResult.Error(
                        httpCode = response.code,
                        message = extractErrorMessage(response.code, body)
                    )
                }
                val parsed = json.decodeFromString(TestInfoResponse.serializer(), body)
                FetchInfoResult.Success(parsed)
            }
        } catch (e: IOException) {
            FetchInfoResult.Error(null, e.message ?: "Network error")
        } catch (e: Exception) {
            FetchInfoResult.Error(null, "Invalid /info JSON: ${e.message}")
        }
    }

    suspend fun fetchAnswers(
        answersUrl: String,
        ifNoneMatch: String? = null
    ): FetchAnswersResult = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(answersUrl)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .get()

        if (!ifNoneMatch.isNullOrBlank()) {
            builder.header("If-None-Match", ifNoneMatch)
        }

        try {
            client.newCall(builder.build()).execute().use { response ->
                if (response.code == 304) {
                    return@withContext FetchAnswersResult.NotModified
                }
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext FetchAnswersResult.Error(
                        httpCode = response.code,
                        message = extractErrorMessage(response.code, body)
                    )
                }
                val parsed = json.decodeFromString(AnswersResponse.serializer(), body)
                val etag = response.header("ETag")
                FetchAnswersResult.Success(parsed, etag)
            }
        } catch (e: IOException) {
            FetchAnswersResult.Error(null, e.message ?: "Network error")
        } catch (e: Exception) {
            FetchAnswersResult.Error(null, "Invalid answers JSON: ${e.message}")
        }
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
