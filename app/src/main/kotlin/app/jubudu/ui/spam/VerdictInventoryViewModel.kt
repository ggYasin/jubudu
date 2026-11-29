package app.jubudu.ui.spam

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.jubudu.data.repository.MessageRepository
import app.jubudu.di.IoDispatcher
import app.jubudu.domain.rules.VerdictEntry
import app.jubudu.domain.rules.VerdictExportOptions
import app.jubudu.domain.rules.VerdictExporter
import app.jubudu.domain.rules.VerdictInventory
import app.jubudu.domain.rules.VerdictKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** File format of an inventory export. */
enum class VerdictExportFormat(
    val mimeType: String,
    val extension: String,
) {
    TEXT("text/plain", "txt"),
    JSON("application/json", "json"),
}

/** What the owner asked to do with the rows; real message text leaves the app, so each one is confirmed first. */
enum class VerdictOutput { COPY, SHARE, EXPORT_TEXT, EXPORT_JSON }

data class VerdictInventoryUiState(
    val inventory: VerdictInventory = VerdictInventory(),
    val tab: VerdictKind = VerdictKind.MARKED_SPAM_NO_RULE,
    /** Selected message ids (one set for both tabs; ids are unique). */
    val selected: Set<Long> = emptySet(),
    val options: VerdictExportOptions = VerdictExportOptions(),
) {
    val entries: List<VerdictEntry>
        get() =
            when (tab) {
                VerdictKind.MARKED_SPAM_NO_RULE -> inventory.markedSpamNoRule
                VerdictKind.MARKED_NOT_SPAM_RULE_MATCHED -> inventory.markedNotSpamRuleMatched
            }

    /** What copy / export / share act on: the selection, or every row of the tab when none is selected. */
    val target: List<VerdictEntry>
        get() = entries.filter { selected.isEmpty() || it.message.id in selected }
}

@HiltViewModel
class VerdictInventoryViewModel
    @Inject
    constructor(
        private val messageRepository: MessageRepository,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        private val tab = MutableStateFlow(VerdictKind.MARKED_SPAM_NO_RULE)
        private val selected = MutableStateFlow<Set<Long>>(emptySet())
        private val options = MutableStateFlow(VerdictExportOptions())

        val uiState: StateFlow<VerdictInventoryUiState> =
            combine(messageRepository.observeVerdictInventory(), tab, selected, options) { inventory, tab, selected, options ->
                val live = (inventory.markedSpamNoRule + inventory.markedNotSpamRuleMatched).map { it.message.id }
                VerdictInventoryUiState(inventory, tab, selected.intersect(live.toSet()), options)
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VerdictInventoryUiState())

        /** The output waiting for the "real message text leaves the app" confirmation. */
        private val pendingOutputState = MutableStateFlow<VerdictOutput?>(null)
        val pendingOutput: StateFlow<VerdictOutput?> = pendingOutputState

        /** An export payload waiting for the system file picker (kept here so a recreate does not lose it). */
        val pendingExport = MutableStateFlow<String?>(null)

        fun requestOutput(output: VerdictOutput) {
            pendingOutputState.value = output
        }

        fun cancelOutput() {
            pendingOutputState.value = null
        }

        /** Confirms the pending output and returns it (null when none). */
        fun confirmOutput(): VerdictOutput? = pendingOutputState.getAndUpdate { null }

        fun selectTab(kind: VerdictKind) {
            tab.value = kind
            selected.value = emptySet()
        }

        fun toggle(messageId: Long) = selected.update { if (messageId in it) it - messageId else it + messageId }

        fun selectAll() {
            val all = uiState.value.entries
            selected.value = all.map { it.message.id }.toSet()
        }

        fun clearSelection() {
            selected.value = emptySet()
        }

        fun setIncludeRules(value: Boolean) = options.update { it.copy(includeRules = value) }

        fun setMaskDigits(value: Boolean) = options.update { it.copy(maskDigits = value) }

        /** Clears the manual choice of the selected rows (re-classifies them). */
        fun clearChoice(ids: Collection<Long>) {
            if (ids.isEmpty()) return
            viewModelScope.launch(ioDispatcher) { messageRepository.setVerdict(ids.toList(), null) }
        }

        /** The export text of [state]'s target rows; dates are rendered by [dateLabel] (the app's date helpers). */
        fun exportText(
            state: VerdictInventoryUiState,
            format: VerdictExportFormat,
            dateLabel: (Long) -> String,
        ): String =
            when (format) {
                VerdictExportFormat.TEXT -> {
                    VerdictExporter.toText(state.tab, state.target, state.options, state.inventory.userRules, dateLabel)
                }

                VerdictExportFormat.JSON -> {
                    VerdictExporter.toJson(state.tab, state.target, state.options, state.inventory.userRules)
                }
            }
    }
