package app.jubudu.ui.finance

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.jubudu.data.db.AccountEntity
import app.jubudu.data.db.TransactionEntity
import app.jubudu.data.db.TransactionFlags
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.data.repository.FinanceCorrection
import app.jubudu.data.repository.FinanceRepository
import app.jubudu.di.IoDispatcher
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.model.CurrencyCatalog
import app.jubudu.domain.model.TransactionType
import app.jubudu.ui.common.AppCalendar
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject

/** Transaction direction filter for the detail view. */
enum class TxFilter {
    ALL,
    DEBITED,
    CREDITED,
}

/** One month group: header totals plus the month's transactions. */
data class MonthGroup(
    val month: YearMonth,
    /** Totals in [currency] only; rows in other currencies are listed but counted, never summed. */
    val credits: Double,
    val debits: Double,
    val transactions: List<TransactionEntity>,
    val currency: String = CurrencyCatalog.INR_CODE,
    val otherCurrencyCount: Int = 0,
)

data class AccountDetailUiState(
    val accountNumber: String = "",
    val bankName: String = "",
    val filter: TxFilter = TxFilter.ALL,
    val chart: List<MonthlyTotals> = emptyList(),
    /** The calendar the chart and month groups were bucketed in (F13). */
    val calendarStyle: CalendarStyle = CalendarStyle(),
    val groups: List<MonthGroup> = emptyList(),
    /** True while more transactions exist beyond the current page. */
    val hasMoreTransactions: Boolean = false,
    /**
     * UNFILTERED rows currently loaded (the page size the limit governs).
     * The load-more spinner must stop against THIS, not the filtered
     * on-screen count: under a Credit/Debit filter the visible count can
     * never reach the unfiltered limit, which kept the spinner alive
     * forever (the reported infinite Load more).
     */
    val loadedCount: Int = 0,
    /** True while the next requested page is still resolving. */
    val isLoadingMore: Boolean = false,
    /** Mirrors Settings → Appearance → Show logos and contact photos. */
    val showRichAvatars: Boolean = true,
    /** True when Settings → Privacy → Show balance is OFF (masking active). */
    val balanceGated: Boolean = false,
    /** True when balances may render: setting ON, or unlocked this session. */
    val balancesRevealed: Boolean = true,
    val loaded: Boolean = false,
    /** The account row (id and nickname), once it is known. */
    val account: AccountEntity? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AccountDetailViewModel
    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        private val financeRepository: FinanceRepository,
        settingsRepository: SettingsRepository,
        private val messageLookup: MessageLookup,
        private val balanceVisibility: BalanceVisibility,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        private val accountNumber: String = checkNotNull(savedStateHandle["accountNumber"])
        private val bankName: String = savedStateHandle.get<String>("bank").orEmpty()

        private val filter = MutableStateFlow(TxFilter.ALL)

        /** Growing LIMIT for the transaction list (the chart always sees all months). */
        private val txLimit = MutableStateFlow(TransactionPaging.PAGE_SIZE)
        private val loadingMore = MutableStateFlow(false)

        val uiState: StateFlow<AccountDetailUiState> =
            combine(
                txLimit
                    .flatMapLatest { limit ->
                        combine(
                            financeRepository.observeTransactionsByAccount(accountNumber, bankName),
                            financeRepository.observeTransactionsByAccount(accountNumber, bankName, limit),
                            filter,
                            settingsRepository.calendarStyle,
                            financeRepository.observeAccounts(),
                        ) { allTransactions, page, currentFilter, calendar, accounts ->
                            buildState(allTransactions, page, currentFilter, calendar).copy(
                                account = accounts.firstOrNull { it.accountNumber == accountNumber && it.bankName == bankName },
                            )
                        }
                    }.onEach { state ->
                        if (state.loadedCount >= txLimit.value || !state.hasMoreTransactions) loadingMore.value = false
                    },
                loadingMore,
                settingsRepository.showRichAvatars,
                settingsRepository.showBalance,
                balanceVisibility.revealed,
            ) { state, pending, richAvatars, showBalance, revealed ->
                state.copy(
                    isLoadingMore = pending && state.hasMoreTransactions,
                    showRichAvatars = richAvatars,
                    balanceGated = !showBalance,
                    balancesRevealed = showBalance || revealed,
                )
            }.flowOn(ioDispatcher)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AccountDetailUiState())

        /** Called only after a successful device-lock authentication. */
        fun revealBalances() = balanceVisibility.reveal()

        /** Re-masks immediately (eye tap while revealed); no auth needed to hide. */
        fun concealBalances() = balanceVisibility.conceal()

        private fun buildState(
            allTransactions: List<TransactionEntity>,
            page: List<TransactionEntity>,
            currentFilter: TxFilter,
            calendar: CalendarStyle,
        ): AccountDetailUiState {
            val filtered =
                when (currentFilter) {
                    TxFilter.ALL -> page
                    TxFilter.DEBITED -> page.filter { it.type == TransactionType.DEBIT }
                    TxFilter.CREDITED -> page.filter { it.type == TransactionType.CREDIT }
                }
            return AccountDetailUiState(
                accountNumber = accountNumber,
                bankName = bankName,
                filter = currentFilter,
                calendarStyle = calendar,
                chart =
                    MonthlyAggregation.lastMonths(
                        allTransactions,
                        months = 6,
                        endMonth = AppCalendar.monthOf(LocalDate.now(), calendar),
                        calendar = calendar,
                    ),
                groups =
                    MonthlyAggregation.groupByMonth(filtered, calendar = calendar).map { (month, txs) ->
                        // One currency per header - the account's dominant one;
                        // a foreign-currency spend on the card is listed in its
                        // own currency and counted, never added into the header.
                        val currency = MonthSummary.dominantCurrency(allTransactions)
                        val (inCurrency, other) =
                            txs.filter { it.flags and TransactionFlags.OUT_OF_TOTALS == 0 }.partition { it.currency == currency }
                        MonthGroup(
                            month = month,
                            credits = inCurrency.filter { it.type == TransactionType.CREDIT }.sumOf { it.amount },
                            debits = inCurrency.filter { it.type == TransactionType.DEBIT }.sumOf { it.amount },
                            transactions = txs,
                            currency = currency,
                            otherCurrencyCount = other.size,
                        )
                    },
                hasMoreTransactions = TransactionPaging.hasMore(shown = page.size, total = allTransactions.size),
                loadedCount = page.size,
                loaded = true,
            )
        }

        /** Appends the next page of transactions to the list. */
        fun loadMore() {
            loadingMore.value = true
            txLimit.value = TransactionPaging.nextLimit(txLimit.value)
        }

        fun setFilter(value: TxFilter) {
            filter.value = value
        }

        /** Applies a user correction to an Iranian finance row (spec 4.4). */
        fun correct(
            transactionId: Long,
            correction: FinanceCorrection,
        ) {
            viewModelScope.launch(ioDispatcher) { financeRepository.correctTransaction(transactionId, correction) }
        }

        /** Names an account; blank clears the name. */
        fun setNickname(
            accountId: Long,
            nickname: String?,
        ) {
            viewModelScope.launch(ioDispatcher) { financeRepository.setAccountNickname(accountId, nickname) }
        }

        fun addNote(
            transactionId: Long,
            note: String,
        ) {
            viewModelScope.launch(ioDispatcher) {
                financeRepository.addNote(transactionId, note.ifBlank { null })
            }
        }

        /** Loads the full SMS body behind a transaction for the expanded row. */
        suspend fun smsBodyFor(rawSmsId: Long): String? =
            withContext(ioDispatcher) {
                messageLookup.byId(rawSmsId)?.body
            }

        /** Conversation target for the SMS behind [rawSmsId]; null when it was deleted. */
        suspend fun sourceMessageFor(rawSmsId: Long): MessageRef? =
            withContext(ioDispatcher) {
                SourceMessageResolver.resolve(messageLookup.byId(rawSmsId))
            }
    }
