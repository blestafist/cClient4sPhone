package eu.pestit.answers.data.network

import eu.pestit.answers.data.model.TestInfoResponse
import eu.pestit.answers.data.settings.AppSettings
import eu.pestit.answers.data.settings.MultiUserMode
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object EndpointResolver {

    fun normalizeBaseUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return AppSettings.DEFAULT_BASE_URL

        val withScheme = when {
            trimmed.startsWith("https://", ignoreCase = true) ->
                "https://" + trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) ->
                "http://" + trimmed.substring(7)
            else -> "https://$trimmed"
        }

        val parsed = withScheme.toHttpUrlOrNull() ?: return AppSettings.DEFAULT_BASE_URL
        return parsed.newBuilder()
            .query(null)
            .fragment(null)
            .build()
            .toString()
            .trimEnd('/')
    }

    fun groupSlug(groupNumber: Int): String = "v${groupNumber.coerceAtLeast(1)}"

    fun userSlug(userNumber: Int): String = "u${userNumber.coerceAtLeast(1)}"

    fun resolveMultiUser(mode: MultiUserMode, info: TestInfoResponse?): Boolean {
        return when (mode) {
            MultiUserMode.MULTI_USER -> true
            MultiUserMode.SINGLE_USER -> false
            MultiUserMode.AUTO -> info?.multiUser ?: false
        }
    }

    fun infoUrl(baseUrl: String): String {
        return "${normalizeBaseUrl(baseUrl)}/info"
    }

    fun answersUrl(
        baseUrl: String,
        groupNumber: Int,
        userNumber: Int,
        isMultiUser: Boolean,
        afterSeq: Long? = null
    ): String {
        val base = normalizeBaseUrl(baseUrl)
        val group = groupSlug(groupNumber)
        val path = if (isMultiUser) {
            "$base/$group/${userSlug(userNumber)}"
        } else {
            "$base/$group"
        }
        return if (afterSeq != null && afterSeq > 0L) {
            "$path?after_seq=$afterSeq"
        } else {
            path
        }
    }
}
