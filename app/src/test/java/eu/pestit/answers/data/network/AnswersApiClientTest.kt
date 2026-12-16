package eu.pestit.answers.data.network

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AnswersApiClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: AnswersApiClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = AnswersApiClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `parses info endpoint contract`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "test_id": "exam-1",
                      "title": "Networks Midterm",
                      "active": true,
                      "multi_user": true,
                      "groups": [
                        {"id": "v1", "number": 1, "label": "Group 1"},
                        {"id": "v2", "number": 2, "label": "Group 2"}
                      ],
                      "users": [
                        {"id": "u1", "number": 1, "label": "User 1"}
                      ],
                      "poll_interval_ms": 1500,
                      "updated_at": "2026-12-16T09:00:00Z"
                    }
                    """.trimIndent()
                )
        )

        val result = client.fetchInfo(server.url("/info").toString())
        assertTrue(result is FetchInfoResult.Success)
        val info = (result as FetchInfoResult.Success).info
        assertEquals("Networks Midterm", info.title)
        assertTrue(info.multiUser)
        assertEquals(2, info.groups.size)
        assertEquals(1500L, info.pollIntervalMs)
    }

    @Test
    fun `handles 200 answers and 304 not modified with ETag`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("ETag", "\"seq-5\"")
                .setBody(
                    """
                    {
                      "test_id": "exam-1",
                      "group": "v1",
                      "user": "u1",
                      "seq": 5,
                      "updated_at": "2026-12-16T09:05:00Z",
                      "answers": [
                        {
                          "id": "q1",
                          "seq": 5,
                          "question_number": 1,
                          "answer_text": "TCP uses 3-way handshake",
                          "group": "v1",
                          "user": "u1",
                          "status": "final"
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(MockResponse().setResponseCode(304))

        val url = server.url("/v1/u1").toString()
        val first = client.fetchAnswers(url, null)
        assertTrue(first is FetchAnswersResult.Success)
        val success = first as FetchAnswersResult.Success
        assertEquals("\"seq-5\"", success.etag)
        assertEquals(1, success.data.answers.size)
        assertEquals("Question 1. TCP uses 3-way handshake", success.data.answers[0].spokenText())

        val second = client.fetchAnswers(url, success.etag)
        assertTrue(second is FetchAnswersResult.NotModified)
        val recordedFirstReq = server.takeRequest()
        assertEquals("/v1/u1", recordedFirstReq.path)
        val recordedSecondReq = server.takeRequest()
        assertEquals("\"seq-5\"", recordedSecondReq.getHeader("If-None-Match"))
    }

    @Test
    fun `parses 429 retry-after and 404 error envelope`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "4")
                .setBody("""{"error":{"code":"RATE_LIMIT","message":"Slow down"}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("""{"error":{"code":"USER_NOT_FOUND","message":"Missing u9"}}""")
        )

        val r429 = client.fetchAnswers(server.url("/v1/u1").toString())
        assertTrue(r429 is FetchAnswersResult.Error)
        val e429 = r429 as FetchAnswersResult.Error
        assertEquals(429, e429.httpCode)
        assertEquals(4000L, e429.retryAfterMs)
        assertTrue(e429.message.contains("RATE_LIMIT"))

        val r404 = client.fetchAnswers(server.url("/v1/u9").toString())
        assertTrue(r404 is FetchAnswersResult.Error)
        val e404 = r404 as FetchAnswersResult.Error
        assertEquals(404, e404.httpCode)
        assertTrue(e404.message.contains("USER_NOT_FOUND"))
    }
}
