package eu.pestit.answers.data.network

import eu.pestit.answers.data.model.AnswerItem

object AnswerFilter {

    fun normalizeGroup(raw: String?): String? {
        val trimmed = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return if (trimmed.all { it.isDigit() }) "v$trimmed" else trimmed
    }

    fun normalizeUser(raw: String?): String? {
        val trimmed = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return if (trimmed.all { it.isDigit() }) "u$trimmed" else trimmed
    }

    /**
     * Strict ownership filter:
     * - If item specifies `group`, it MUST match configured `groupSlug` (e.g. "v1").
     * - If `expectedUserSlug` is non-null AND item specifies `user`, it MUST match `expectedUserSlug` (e.g. "u1").
     */
    fun matchesConfiguredOwner(
        item: AnswerItem,
        expectedGroupSlug: String,
        expectedUserSlug: String?
    ): Boolean {
        val targetGroup = normalizeGroup(expectedGroupSlug) ?: return false
        val itemGroup = normalizeGroup(item.group)
        if (itemGroup != null && itemGroup != targetGroup) {
            return false
        }

        val targetUser = normalizeUser(expectedUserSlug)
        val itemUser = normalizeUser(item.user)
        if (targetUser != null && itemUser != null && itemUser != targetUser) {
            return false
        }

        return true
    }

    fun filterAndSort(
        items: List<AnswerItem>,
        expectedGroupSlug: String,
        expectedUserSlug: String?
    ): List<AnswerItem> {
        return items
            .filter { matchesConfiguredOwner(it, expectedGroupSlug, expectedUserSlug) }
            .sortedWith(
                compareBy<AnswerItem> { it.questionNumber }
                    .thenBy { it.seq }
                    .thenBy { it.id }
            )
    }
}
