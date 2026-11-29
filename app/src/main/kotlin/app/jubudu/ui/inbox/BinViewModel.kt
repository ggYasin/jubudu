package app.jubudu.ui.inbox

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.data.repository.MessageRepository
import app.jubudu.di.IoDispatcher
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.model.TimeFormat
import app.jubudu.sms.ContactsSource
import app.jubudu.ui.common.RelativeTime
import app.jubudu.ui.common.displayLocaleChanges
import app.jubudu.ui.components.SenderDisplay
import app.jubudu.ui.components.brandGlyphFor
import app.jubudu.ui.components.resolveSenderDisplay
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

data class BinUiState(
    val items: List<InboxItem> = emptyList(),
    val richAvatars: Boolean = true,
    val loaded: Boolean = false,
)

/** One-shot outcomes surfaced as snackbars on the bin screen. */
sealed interface BinEvent {
    /** Restore succeeded end to end (app DB and system provider). */
    data object Restored : BinEvent

    /**
     * Restore succeeded in-app but the system-provider re-insert failed or
     * was skipped (not the default SMS app) - said so via snackbar.
     */
    data object RestoredAppOnly : BinEvent
}

/**
 * Recycle bin: committed deletions resting for 30 days (when the bin
 * setting is on). Per-row restore and delete-forever, plus empty-bin.
 * Restore re-inserts into the system SMS provider when the app holds the
 * default-SMS role; otherwise the message comes back in-app only.
 */
@HiltViewModel
class BinViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val messageRepository: MessageRepository,
        private val senderIdLookup: SenderIdLookup,
        private val contactsSource: ContactsSource,
        settings: SettingsRepository,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        private val displayCache = ConcurrentHashMap<String, SenderDisplay>()

        private val binEvents = Channel<BinEvent>(Channel.BUFFERED)
        val events: Flow<BinEvent> = binEvents.receiveAsFlow()

        val uiState: StateFlow<BinUiState> =
            combine(
                messageRepository.observeBin(),
                settings.showRichAvatars,
                // Rows pre-format their time label in the language of the
                // moment; a language switch re-runs this mapping once.
                context.displayLocaleChanges().runningFold(0) { n, _ -> n + 1 },
                // ...as does a 12/24-hour change (#158): the labels carry it.
                combine(settings.timeFormat, settings.calendarStyle, ::Pair),
            ) { messages, richAvatars, _, (timeFormat, calendar) ->
                BinUiState(
                    items = messages.map { it.toInboxItem(timeFormat, calendar) },
                    richAvatars = richAvatars,
                    loaded = true,
                )
            }.flowOn(ioDispatcher)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BinUiState())

        fun restore(messageId: Long) {
            viewModelScope.launch(ioDispatcher) {
                val result = messageRepository.restoreFromBin(listOf(messageId))
                if (result.restored == 0) return@launch
                binEvents.send(if (result.fullyReinserted) BinEvent.Restored else BinEvent.RestoredAppOnly)
            }
        }

        /** Permanently removes one message - same effect as a hard delete today. */
        fun deleteForever(messageId: Long) {
            viewModelScope.launch(ioDispatcher) { messageRepository.deleteForever(listOf(messageId)) }
        }

        /** Permanently removes everything in the bin. */
        fun emptyBin() {
            viewModelScope.launch(ioDispatcher) {
                messageRepository.deleteForever(messageRepository.binMessageIds())
            }
        }

        private fun MessageEntity.toInboxItem(
            timeFormat: TimeFormat,
            calendar: CalendarStyle,
        ): InboxItem {
            val display =
                displayCache.getOrPut(sender) {
                    resolveSenderDisplay(
                        sender = sender,
                        contactLookup = contactsSource::lookup,
                        directoryLookup = { senderIdLookup.lookup(it)?.name },
                    )
                }
            return InboxItem(
                message = this,
                display = display,
                glyph = brandGlyphFor(subCategory, display.name),
                timeLabel = RelativeTime.format(timestamp, RelativeTime.Strings.from(context, timeFormat, calendar)),
            )
        }
    }
