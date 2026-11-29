package app.jubudu.ui.common

import app.jubudu.data.repository.MessageRepository
import app.jubudu.domain.model.Category

/** What a manual choice action does. */
enum class VerdictAction { SPAM, NOT_SPAM, CLEAR }

/**
 * Result of a manual choice, for the snackbar: how many received messages it touched and what each
 * had before ([previous], the Undo input). [conversationLevel] = chosen on whole conversations,
 * which covers only the messages already there.
 */
data class VerdictUiEvent(
    val action: VerdictAction,
    val count: Int,
    val conversationLevel: Boolean,
    val previous: Map<Long, Pair<Category?, Long?>>,
)

/** Applies [action] to the received messages among [ids]; null when there was nothing to change. */
suspend fun MessageRepository.applyVerdictWithUndo(
    ids: List<Long>,
    action: VerdictAction,
    conversationLevel: Boolean,
): VerdictUiEvent? {
    var previous = verdictChoices(ids)
    if (action == VerdictAction.CLEAR) previous = previous.filterValues { it.first != null }
    if (previous.isEmpty()) return null
    val target = previous.keys.toList()
    when (action) {
        VerdictAction.SPAM -> setVerdict(target, Category.SPAM)
        VerdictAction.NOT_SPAM -> markNotSpam(target)
        VerdictAction.CLEAR -> setVerdict(target, null)
    }
    return VerdictUiEvent(action, previous.size, conversationLevel, previous)
}
