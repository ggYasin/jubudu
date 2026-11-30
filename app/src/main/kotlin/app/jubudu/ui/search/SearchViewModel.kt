package app.jubudu.ui.search

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.map
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.data.repository.MessageRepository
import app.jubudu.data.repository.SearchQueryFormat
import app.jubudu.data.repository.SenderMatchReason
import app.jubudu.data.repository.SenderQueryResolver
import app.jubudu.di.IoDispatcher
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.domain.categorizer.SenderIdLookup
import app.jubudu.domain.model.Category
import app.jubudu.sms.ContactsSource
import app.jubudu.ui.components.BrandGlyph
import app.jubudu.ui.components.SenderDisplay
import app.jubudu.ui.components.brandGlyphFor
import app.jubudu.ui.components.resolveSenderDisplay
import app.jubudu.ui.composemsg.ContactSuggestions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/** Date-range filter presets for search. */
enum class DateFilter {
    ANY,
    LAST_7_DAYS,
    LAST_30_DAYS,
    LAST_YEAR,
}

/** One search hit with its resolved sender display. */
data class SearchResultItem(
    val message: MessageEntity,
    val display: SenderDisplay,
    val glyph: BrandGlyph,
    /**
     * True when this row is here because its SENDER (contact name, resolved
     * sender name or raw ID) matched and the body says nothing about the
     * query - the UI labels these so they never look like a search bug.
     */
    val matchedOnSenderOnly: Boolean = false,
)

/**
 * Chrome state only - results stream separately through [SearchViewModel.pagedResults]
 * so a keystroke never waits on result mapping before echoing in the field.
 */
data class SearchUiState(
    val category: Category? = null,
    val dateFilter: DateFilter = DateFilter.ANY,
    /** True once the (debounced) query is long enough to run. */
    val searched: Boolean = false,
    /** True when there is input but it is below the minimum length. */
    val belowMinLength: Boolean = false,
    val richAvatars: Boolean = true,
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class SearchViewModel
    @Inject
    constructor(
        private val messageRepository: MessageRepository,
        private val senderIdLookup: SenderIdLookup,
        private val contactsSource: ContactsSource,
        private val contactSuggestions: ContactSuggestions,
        settings: SettingsRepository,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        /**
         * The text field binds to this directly and [onQueryChange] updates
         * it synchronously - the round trip through the debounced pipeline
         * below never delays the echo of a keystroke (the previous design
         * routed the field value through the result-mapping combine on the
         * IO dispatcher, which lagged far enough to reorder fast typing).
         */
        private val queryState = MutableStateFlow("")
        val query: StateFlow<String> = queryState.asStateFlow()

        private val category = MutableStateFlow<Category?>(null)
        private val dateFilter = MutableStateFlow(DateFilter.ANY)

        /** Sender → display cache so paged rows never repeat provider lookups. */
        private val displayCache = ConcurrentHashMap<String, SenderDisplay>()

        /**
         * Sender matches of the request currently streaming, consumed by row
         * mapping to label sender-only hits. Written before the pager starts;
         * flatMapLatest cancels the previous stream, so a stale read is at
         * worst one frame of a superseded page.
         */
        @Volatile
        private var senderMatchContext: SenderMatchContext = SenderMatchContext("", emptyMap())

        private data class SenderMatchContext(
            val query: String,
            val reasons: Map<String, SenderMatchReason>,
        )

        /**
         * Every distinct sender, read once per screen (perf): a `DISTINCT sender` over the whole table ran on every
         * debounced keystroke. Started at once so it is ready by the first query; a sender that first appears while
         * the screen is open is still found by its message text.
         */
        private val sendersOnce = viewModelScope.async(ioDispatcher) { messageRepository.distinctSenders() }

        /** Debug timing (no content): the last edit, and the edit whose results the screen is waiting for. */
        @Volatile
        private var lastEditMs = 0L

        @Volatile
        private var awaitedEditMs: Long? = null

        @Volatile
        private var resolveMs = 0L

        private data class Request(
            val query: String,
            val category: Category?,
            val cutoffMs: Long?,
        )

        /**
         * Paged results: keystrokes are debounced, gated on
         * [SearchQueryFormat.MIN_QUERY_LENGTH], and [flatMapLatest] cancels
         * the in-flight page load the moment a newer request arrives. Row
         * mapping (sender resolution, glyph) happens here on IO - never
         * during composition.
         */
        val pagedResults: Flow<PagingData<SearchResultItem>> =
            combine(
                queryState.map { it.trim() }.debounce(DEBOUNCE_MS).distinctUntilChanged(),
                category,
                dateFilter,
            ) { text, cat, date -> Request(text, cat, cutoffMs(date)) }
                .distinctUntilChanged()
                .flatMapLatest { request ->
                    if (!SearchQueryFormat.isSearchable(request.query)) {
                        flowOf(EMPTY_RESULTS)
                    } else {
                        // Names are not in the messages DB: resolve matching
                        // contacts (one provider query) and sender IDs to the
                        // addresses they denote FIRST, then the SQL merges
                        // `sender IN (...)` with the body FTS match. Runs on
                        // [ioDispatcher] via the flowOn below - the contacts
                        // cursor never touches the main thread.
                        val resolveStart = SystemClock.elapsedRealtime()
                        val matches =
                            SenderQueryResolver.resolve(
                                query = request.query,
                                senders = sendersOnce.await(),
                                contactNumbersMatching = { q ->
                                    contactSuggestions.search(q, limit = CONTACT_MATCH_LIMIT).map { it.number }
                                },
                                resolvedName = { sender -> senderIdLookup.lookup(sender)?.name },
                            )
                        senderMatchContext = SenderMatchContext(request.query, matches.reasons)
                        resolveMs = SystemClock.elapsedRealtime() - resolveStart
                        awaitedEditMs = lastEditMs
                        Pager(
                            config =
                                PagingConfig(
                                    pageSize = PAGE_SIZE,
                                    initialLoadSize = PAGE_SIZE * 2,
                                    // Full index space across Room's anchored
                                    // refreshes, so the list state restored on
                                    // return still points at the same result -
                                    // see InboxViewModel.pagedItems.
                                    enablePlaceholders = true,
                                ),
                            pagingSourceFactory = {
                                messageRepository.pagedSearch(
                                    request.query,
                                    request.category,
                                    request.cutoffMs,
                                    matches.addresses,
                                )
                            },
                        ).flow
                    }
                }.map { data -> data.map { it.toResultItem() } }
                .flowOn(ioDispatcher)
                .cachedIn(viewModelScope)

        val uiState: StateFlow<SearchUiState> =
            combine(queryState, category, dateFilter, settings.showRichAvatars) { text, cat, date, richAvatars ->
                val trimmed = text.trim()
                SearchUiState(
                    category = cat,
                    dateFilter = date,
                    searched = SearchQueryFormat.isSearchable(trimmed),
                    belowMinLength = trimmed.isNotEmpty() && !SearchQueryFormat.isSearchable(trimmed),
                    richAvatars = richAvatars,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState())

        fun onQueryChange(value: String) {
            queryState.value = value
            lastEditMs = SystemClock.elapsedRealtime()
        }

        /**
         * The screen's first settled result list for the current query: logs, once per query, how long it took from
         * the last keystroke to results on screen (debounce included) and how long the sender resolution took.
         * Durations and a count only, never the query text.
         */
        fun onResultsSettled(resultCount: Int) {
            val edit = awaitedEditMs ?: return
            awaitedEditMs = null
            if (edit == 0L) return
            Diag.d(
                TAG,
                "search timing",
                count("typedToShownMs", SystemClock.elapsedRealtime() - edit),
                count("resolveMs", resolveMs),
                count("results", resultCount),
            )
        }

        fun toggleCategory(value: Category) {
            category.value = if (category.value == value) null else value
        }

        fun setDateFilter(value: DateFilter) {
            dateFilter.value = value
        }

        private fun MessageEntity.toResultItem(): SearchResultItem {
            val display =
                displayCache.getOrPut(sender) {
                    resolveSenderDisplay(
                        sender = sender,
                        contactLookup = contactsSource::lookup,
                        directoryLookup = { senderIdLookup.lookup(it)?.name },
                    )
                }
            val context = senderMatchContext
            val matchedOnSenderOnly =
                context.reasons.containsKey(sender) &&
                    !SenderQueryResolver.textMatches(context.query, body)
            return SearchResultItem(
                message = this,
                display = display,
                glyph = brandGlyphFor(subCategory, display.name),
                matchedOnSenderOnly = matchedOnSenderOnly,
            )
        }

        private fun cutoffMs(filter: DateFilter): Long? {
            val day = 24L * 60 * 60 * 1000
            val now = System.currentTimeMillis()
            return when (filter) {
                DateFilter.ANY -> null
                DateFilter.LAST_7_DAYS -> now - 7 * day
                DateFilter.LAST_30_DAYS -> now - 30 * day
                DateFilter.LAST_YEAR -> now - 365 * day
            }
        }

        companion object {
            /** Was 300 ms; 150 ms still collapses a typing burst into one query (keystrokes are ~50-120 ms apart). */
            const val DEBOUNCE_MS = 150L
            private const val TAG = "Search"
            const val PAGE_SIZE = 30

            /** Contacts fetched per name query; generous for one household. */
            private const val CONTACT_MATCH_LIMIT = 50

            /** Empty results with settled load states (no eternal spinner). */
            private val EMPTY_RESULTS: PagingData<MessageEntity> =
                PagingData.empty(
                    sourceLoadStates =
                        LoadStates(
                            refresh = LoadState.NotLoading(endOfPaginationReached = true),
                            prepend = LoadState.NotLoading(endOfPaginationReached = true),
                            append = LoadState.NotLoading(endOfPaginationReached = true),
                        ),
                )
        }
    }
