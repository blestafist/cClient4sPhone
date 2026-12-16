package eu.pestit.answers.data.network

import eu.pestit.answers.data.model.AnswerItem
import org.junit.Assert.assertEquals
import org.junit.Test

class AnswerFilterTest {

    @Test
    fun `keeps only matching group and user answers sorted by question`() {
        val items = listOf(
            AnswerItem(id = "a3", seq = 3, questionNumber = 3, answerText = "Q3 mine", group = "v1", user = "u1"),
            AnswerItem(id = "a2-other-user", seq = 2, questionNumber = 2, answerText = "Q2 u2", group = "v1", user = "u2"),
            AnswerItem(id = "a1-other-group", seq = 1, questionNumber = 1, answerText = "Q1 v2", group = "v2", user = "u1"),
            AnswerItem(id = "a1-mine", seq = 4, questionNumber = 1, answerText = "Q1 mine", group = "1", user = "1")
        )

        val filtered = AnswerFilter.filterAndSort(
            items = items,
            expectedGroupSlug = "v1",
            expectedUserSlug = "u1"
        )

        assertEquals(listOf("a1-mine", "a3"), filtered.map { it.id })
    }

    @Test
    fun `single user mode filters by group only`() {
        val items = listOf(
            AnswerItem(id = "a2", seq = 2, questionNumber = 2, answerText = "Two", group = "v2", user = null),
            AnswerItem(id = "a1", seq = 1, questionNumber = 1, answerText = "One", group = "v1", user = null)
        )

        val filtered = AnswerFilter.filterAndSort(
            items = items,
            expectedGroupSlug = "v2",
            expectedUserSlug = null
        )

        assertEquals(listOf("a2"), filtered.map { it.id })
    }
}
