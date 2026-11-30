package app.jubudu.ui.rules

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.jubudu.data.db.MessageDao
import app.jubudu.data.iranrules.IranPackProvider
import app.jubudu.data.repository.MessageRepository
import app.jubudu.data.repository.RuleRepository
import app.jubudu.di.IoDispatcher
import app.jubudu.domain.iranrules.IranAnalyser
import app.jubudu.domain.iranrules.IranCodeSignal
import app.jubudu.domain.iranrules.RuleExplanation
import app.jubudu.domain.iranrules.WhyReason
import app.jubudu.domain.model.Category
import app.jubudu.ui.common.VerdictAction
import app.jubudu.ui.common.applyVerdictWithUndo
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** What the "Why is this here?" sheet shows for one message. [highlights] are `[start, end)` ranges of [body]. */
data class WhyUi(
    val messageId: Long,
    val body: String,
    val category: Category,
    val reason: WhyReason,
    /** Name of the user's rule when [reason] is a user rule that still exists. */
    val ruleName: String?,
    val highlights: List<IntRange>,
)

@HiltViewModel
class WhyThisViewModel
    @Inject
    constructor(
        private val messageDao: MessageDao,
        private val messages: MessageRepository,
        private val packs: IranPackProvider,
        private val rules: RuleRepository,
        @IoDispatcher private val io: CoroutineDispatcher,
    ) : ViewModel() {
        private val state = MutableStateFlow<WhyUi?>(null)
        val ui: StateFlow<WhyUi?> = state.asStateFlow()

        fun load(messageId: Long) {
            if (state.value?.messageId == messageId) return
            viewModelScope.launch {
                state.value = withContext(io) { build(messageId) }
            }
        }

        private suspend fun build(messageId: Long): WhyUi? {
            val m = messageDao.getById(messageId) ?: return null
            val packNow = packs.getOrNull()
            val report = packNow?.overlayReport
            val renamed = report?.renamedFamilies ?: emptyMap()
            val reason = RuleExplanation.of(m.matchedRuleId, m.userCategory != null, renamed)
            val userRuleId = (reason as? WhyReason.UserRule)?.ruleId
            val allRules = if (userRuleId == null) emptyList() else rules.observeRules().first()
            val ruleName = allRules.firstOrNull { it.id == userRuleId }?.name
            val marks = highlights(m.body, m.sender, m.normalizedSender, reason)
            return WhyUi(
                messageId = m.id,
                body = m.body,
                category = m.userCategory ?: m.category,
                reason = reason,
                ruleName = ruleName,
                highlights = marks,
            )
        }

        /** Re-runs the analyser on this one message; the phrases of the deciding family or class are the highlights. */
        private suspend fun highlights(
            body: String,
            sender: String,
            senderKey: String,
            reason: WhyReason,
        ): List<IntRange> {
            val name = RuleExplanation.familyOf(reason) ?: return emptyList()
            val pack = packs.getOrNull() ?: return emptyList()
            val analysis = IranAnalyser(pack).analyse(body, sender, senderKey, isContact = false, code = IranCodeSignal.NONE)
            val hits = if (reason is WhyReason.Protected) analysis.protectHits else analysis.families[name].orEmpty()
            return hits
                .filter { it.origStart >= 0 && it.origEnd > it.origStart && it.origEnd <= body.length }
                .map { it.origStart until it.origEnd }
        }

        /** Existing verdict actions (undo is not offered from the sheet). */
        fun verdict(
            action: VerdictAction,
            done: () -> Unit,
        ) {
            val id = state.value?.messageId ?: return
            viewModelScope.launch {
                withContext(io) { messages.applyVerdictWithUndo(listOf(id), action, conversationLevel = false) }
                done()
            }
        }
    }
