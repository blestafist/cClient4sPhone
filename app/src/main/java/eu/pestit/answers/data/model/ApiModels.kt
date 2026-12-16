package eu.pestit.answers.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class TestInfoResponse(
    @SerialName("test_id") val testId: String,
    @SerialName("title") val title: String,
    @SerialName("active") val active: Boolean = true,
    @SerialName("multi_user") val multiUser: Boolean = false,
    @SerialName("groups") val groups: List<GroupInfo> = emptyList(),
    @SerialName("users") val users: List<UserInfo> = emptyList(),
    @SerialName("poll_interval_ms") val pollIntervalMs: Long = 2000L,
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("server_version") val serverVersion: String? = null
)

@Serializable
data class GroupInfo(
    @SerialName("id") val id: String,
    @SerialName("number") val number: Int,
    @SerialName("label") val label: String = id
)

@Serializable
data class UserInfo(
    @SerialName("id") val id: String,
    @SerialName("number") val number: Int,
    @SerialName("label") val label: String = id
)

@Serializable
data class AnswersResponse(
    @SerialName("test_id") val testId: String = "",
    @SerialName("group") val group: String = "",
    @SerialName("user") val user: String? = null,
    @SerialName("seq") val seq: Long = 0L,
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("answers") val answers: List<AnswerItem> = emptyList()
)

@Serializable
data class AnswerItem(
    @SerialName("id") val id: String,
    @SerialName("seq") val seq: Long = 0L,
    @SerialName("question_number") val questionNumber: Int = 0,
    @SerialName("question_label") val questionLabel: String? = null,
    @SerialName("question_text") val questionText: String? = null,
    @SerialName("answer_text") val answerText: String,
    @SerialName("tts_text") val ttsText: String? = null,
    @SerialName("group") val group: String? = null,
    @SerialName("user") val user: String? = null,
    @SerialName("confidence") val confidence: Double? = null,
    @SerialName("status") val status: String = "final",
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null
) {
    val displayLabel: String
        get() = questionLabel?.takeIf { it.isNotBlank() } ?: questionNumber.toString()

    val isFinal: Boolean
        get() = status.equals("final", ignoreCase = true)

    fun spokenText(): String {
        val custom = ttsText?.trim()
        if (!custom.isNullOrEmpty()) return custom
        return "Question $displayLabel. $answerText"
    }
}

@Serializable
data class ApiErrorEnvelope(
    @SerialName("error") val error: ApiErrorDetail? = null
)

@Serializable
data class ApiErrorDetail(
    @SerialName("code") val code: String = "UNKNOWN",
    @SerialName("message") val message: String = "Unknown error"
)
