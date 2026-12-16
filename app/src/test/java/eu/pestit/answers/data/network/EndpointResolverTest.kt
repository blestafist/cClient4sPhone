package eu.pestit.answers.data.network

import eu.pestit.answers.data.model.TestInfoResponse
import eu.pestit.answers.data.settings.AppSettings
import eu.pestit.answers.data.settings.MultiUserMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointResolverTest {

    @Test
    fun `builds info and group-only urls`() {
        assertEquals(
            "https://answers.pestit.eu/info",
            EndpointResolver.infoUrl("https://answers.pestit.eu/")
        )
        assertEquals(
            "https://answers.pestit.eu/v2",
            EndpointResolver.answersUrl(
                baseUrl = "https://answers.pestit.eu/",
                groupNumber = 2,
                userNumber = 1,
                isMultiUser = false
            )
        )
    }

    @Test
    fun `builds multi-user urls and handles edge inputs`() {
        assertEquals(
            "https://answers.pestit.eu/v1/u1",
            EndpointResolver.answersUrl(
                baseUrl = "answers.pestit.eu",
                groupNumber = 1,
                userNumber = 1,
                isMultiUser = true
            )
        )
        assertEquals(
            "http://192.168.1.10:8080/v1/u1",
            EndpointResolver.answersUrl(
                baseUrl = "HTTP://192.168.1.10:8080/",
                groupNumber = 0,
                userNumber = -2,
                isMultiUser = true,
                afterSeq = 0L
            )
        )
        assertEquals(
            AppSettings.DEFAULT_BASE_URL,
            EndpointResolver.normalizeBaseUrl("   ")
        )
        assertEquals(
            "https://answers.pestit.eu/v2/u3?after_seq=12",
            EndpointResolver.answersUrl(
                baseUrl = "https://answers.pestit.eu",
                groupNumber = 2,
                userNumber = 3,
                isMultiUser = true,
                afterSeq = 12L
            )
        )
    }

    @Test
    fun `resolves multi-user mode from info or override`() {
        val multiInfo = TestInfoResponse(testId = "t1", title = "Test", multiUser = true)
        val singleInfo = TestInfoResponse(testId = "t1", title = "Test", multiUser = false)

        assertTrue(EndpointResolver.resolveMultiUser(MultiUserMode.AUTO, multiInfo))
        assertFalse(EndpointResolver.resolveMultiUser(MultiUserMode.AUTO, singleInfo))
        assertTrue(EndpointResolver.resolveMultiUser(MultiUserMode.MULTI_USER, singleInfo))
        assertFalse(EndpointResolver.resolveMultiUser(MultiUserMode.SINGLE_USER, multiInfo))
    }
}
