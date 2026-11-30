package app.jubudu.ui.rules

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.jubudu.data.db.MessageDao
import app.jubudu.data.iranrules.IranOverlayRejected
import app.jubudu.data.iranrules.IranOverlayRepository
import app.jubudu.data.iranrules.IranPackProvider
import app.jubudu.data.iranrules.IranSettingsStore
import app.jubudu.di.IoDispatcher
import app.jubudu.domain.iranrules.CompiledText
import app.jubudu.domain.iranrules.IranOverlay
import app.jubudu.domain.iranrules.IranPack
import app.jubudu.domain.iranrules.IranRulesState
import app.jubudu.domain.iranrules.OverlayPhrases
import app.jubudu.domain.iranrules.PackOutcome
import app.jubudu.domain.iranrules.PhraseError
import app.jubudu.domain.iranrules.PhrasePreview
import app.jubudu.domain.iranrules.PhraseRow
import app.jubudu.domain.iranrules.RulesScreenModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import javax.inject.Inject

/** The phrase list of the family that is open. */
data class FamilyDetail(
    val name: String,
    val phrases: List<PhraseRow>,
    val draftError: PhraseError? = null,
    val rejected: Boolean = false,
    val preview: PhrasePreview.Result? = null,
)

data class IranRulesUi(
    val loaded: Boolean = false,
    val available: Boolean = true,
    val state: IranRulesState? = null,
    val detail: FamilyDetail? = null,
)

/** The Persian rules screen: families, protect classes, pack settings, and the phrase list of one family. */
@HiltViewModel
class IranRulesViewModel
    @Inject
    constructor(
        private val packs: IranPackProvider,
        private val overlayRepo: IranOverlayRepository,
        private val settingsStore: IranSettingsStore,
        private val messageDao: MessageDao,
        @IoDispatcher private val io: CoroutineDispatcher,
    ) : ViewModel() {
        private val ui = MutableStateFlow(IranRulesUi())
        val uiState: StateFlow<IranRulesUi> = ui.asStateFlow()
        private var openFamily: String? = null
        private var previewJob: Job? = null
        private var pack: IranPack? = null
        private var overlay: IranOverlay = IranOverlay.EMPTY

        init {
            refresh()
        }

        private fun refresh() {
            viewModelScope.launch {
                val p = packs.getOrNull()
                if (p == null) {
                    ui.value = IranRulesUi(loaded = true, available = false)
                    return@launch
                }
                val o = overlayRepo.load()
                val settings = settingsStore.overrides.first()
                pack = p
                overlay = o
                val detail =
                    openFamily?.let { name ->
                        p.family(name)?.let { f ->
                            val phrases = RulesScreenModel.phrases(f, o)
                            val current = ui.value.detail?.takeIf { it.name == name }
                            current?.copy(phrases = phrases) ?: FamilyDetail(name, phrases)
                        }
                    }
                ui.value = IranRulesUi(true, true, RulesScreenModel.build(p, o, settings), detail)
            }
        }

        fun open(name: String?) {
            previewJob?.cancel()
            openFamily = name
            ui.update { it.copy(detail = null) }
            refresh()
        }

        fun setEnabled(
            name: String,
            enabled: Boolean,
        ) = edit {
            val f = pack?.family(name) ?: return@edit
            overlayRepo.setFamilySwitch(f, enabled, f.outcomeOverride)
        }

        fun setOutcome(
            name: String,
            outcome: PackOutcome,
        ) = edit {
            val f = pack?.family(name) ?: return@edit
            overlayRepo.setFamilySwitch(f, f.enabled, outcome)
        }

        fun setSetting(
            key: String,
            value: String,
        ) = edit { settingsStore.set(key, value) }

        fun disablePhrase(row: PhraseRow) =
            edit {
                val f = pack?.family(openFamily ?: return@edit) ?: return@edit
                overlayRepo.disablePhrase(f, row.id, row.text)
            }

        /** Re-enables a disabled shipped phrase or deletes a phrase of the user. */
        fun restorePhrase(row: PhraseRow) = edit { overlayRepo.restorePhrase(openFamily ?: return@edit, row.id) }

        fun addPhrase(text: String) =
            edit {
                val f = pack?.family(openFamily ?: return@edit) ?: return@edit
                try {
                    overlayRepo.addPhrase(f, text)
                } catch (e: IranOverlayRejected) {
                    ui.update { it.copy(detail = it.detail?.copy(draftError = e.phraseError, rejected = e.phraseError == null)) }
                }
            }

        fun restoreDefaults() = edit { overlayRepo.resetFamily(openFamily ?: return@edit) }

        /** Counts, off the main thread and capped, the stored messages the phrase would match. */
        fun testPhrase(text: String) {
            previewJob?.cancel()
            val compiled = PhrasePreview.compile(text)
            if (compiled == null) {
                val error = OverlayPhrases.validate(text).error
                ui.update { it.copy(detail = it.detail?.copy(draftError = error, preview = null)) }
                return
            }
            previewJob =
                viewModelScope.launch {
                    val result =
                        withContext(io) { scan(compiled) }
                    ui.update { it.copy(detail = it.detail?.copy(draftError = null, preview = result)) }
                }
        }

        private suspend fun scan(compiled: CompiledText): PhrasePreview.Result {
            val counter = PhrasePreview.Counter(compiled)
            var afterId = 0L
            while (true) {
                val page = messageDao.pageAfter(afterId, PAGE)
                if (page.isEmpty()) break
                for (m in page) if (!m.isOutgoing && m.deletedAt == null && !counter.offer(m.body)) return counter.result()
                afterId = page.last().id
                yield()
            }
            return counter.result()
        }

        private fun edit(block: suspend () -> Unit) {
            viewModelScope.launch {
                block()
                refresh()
            }
        }

        private companion object {
            const val PAGE = 500
        }
    }
