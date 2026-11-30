package app.jubudu.ui.finance

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.jubudu.R
import app.jubudu.data.db.TransactionEntity
import app.jubudu.data.repository.FinanceCorrection
import app.jubudu.domain.model.CurrencyCatalog
import app.jubudu.domain.model.MoneyFormat
import app.jubudu.ui.common.AppCalendar
import app.jubudu.ui.common.RelativeTime
import app.jubudu.ui.common.rememberDisplayLocale
import app.jubudu.ui.common.rememberRelativeTimeStrings
import app.jubudu.ui.components.AmountText
import app.jubudu.ui.components.BrandGlyph
import app.jubudu.ui.components.EmptyState
import app.jubudu.ui.components.SwipeDismissSnackbarHost
import app.jubudu.ui.theme.LocalSemanticAmountColors
import kotlinx.coroutines.launch

/** Account detail: chart, direction filter, monthly groups and expandable rows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountDetailScreen(
    onBack: () -> Unit,
    onOpenMessage: (threadId: Long, messageId: Long) -> Unit,
    viewModel: AccountDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var noteDialogFor by remember { mutableStateOf<TransactionEntity?>(null) }
    var nameDialog by remember { mutableStateOf(false) }
    // Single-expansion contract shared with the Finance tab's lists:
    // at most one row shows its inline details at a time.
    var expandedTxId by rememberSaveable { mutableStateOf<Long?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val sourceDeletedMessage = stringResource(R.string.source_message_deleted)

    val openTransaction: (TransactionEntity) -> Unit = { tx ->
        scope.launch {
            val ref = viewModel.sourceMessageFor(tx.rawSmsId)
            if (ref != null) {
                onOpenMessage(ref.threadId, ref.messageId)
            } else {
                snackbarHostState.showSnackbar(sourceDeletedMessage)
            }
        }
    }

    Scaffold(
        snackbarHost = { SwipeDismissSnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AccountAvatar(
                            bankName = state.bankName.ifBlank { stringResource(R.string.finance_unknown_bank) },
                            storedNickname = state.account?.nickname,
                            richAvatars = state.showRichAvatars,
                            glyph = BrandGlyph.BANK,
                        )
                        Spacer(Modifier.padding(horizontal = 6.dp))
                        Column {
                            Text(
                                text = state.bankName.ifBlank { stringResource(R.string.finance_unknown_bank) },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            maskedAccountLabel(state.accountNumber, state.account?.nickname)?.let { label ->
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                actions = {
                    if (state.account?.currency == CurrencyCatalog.IRR_CODE) {
                        TextButton(onClick = { nameDialog = true }) { Text(stringResource(R.string.finance_edit_account)) }
                    }
                },
                // No per-screen reveal eye here: the transaction list (individual
                // amounts) is never masked, and the few gated figures follow the
                // app-wide reveal set on the Finance dashboard (shared session
                // state), so a toggle on this screen was redundant and confusing.
            )
        },
    ) { padding ->
        if (state.loaded && state.groups.isEmpty() && state.filter == TxFilter.ALL) {
            EmptyState(
                icon = Icons.AutoMirrored.Outlined.ReceiptLong,
                title = stringResource(R.string.account_empty_title),
                subtitle = stringResource(R.string.account_empty_subtitle),
                modifier = Modifier.padding(padding),
            )
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding =
                androidx.compose.foundation.layout
                    .PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "chart") {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(vertical = 12.dp)) {
                        Text(
                            text = stringResource(R.string.account_monthly_chart),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        MonthlyBarChart(data = state.chart, calendar = state.calendarStyle)
                    }
                }
            }
            item(key = "filter") {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    TxFilter.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = state.filter == option,
                            onClick = { viewModel.setFilter(option) },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = TxFilter.entries.size),
                        ) {
                            Text(
                                text =
                                    when (option) {
                                        TxFilter.ALL -> stringResource(R.string.account_filter_all)
                                        TxFilter.DEBITED -> stringResource(R.string.account_filter_debited)
                                        TxFilter.CREDITED -> stringResource(R.string.account_filter_credited)
                                    },
                            )
                        }
                    }
                }
            }
            state.groups.forEach { group ->
                item(key = "month_${group.month}") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = AppCalendar.monthYear(group.month, state.calendarStyle, rememberDisplayLocale()),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        val amountColors = LocalSemanticAmountColors.current
                        Text(
                            text = MoneyFormat.signed(group.credits, positive = true, currencyCode = group.currency),
                            style = MaterialTheme.typography.labelMedium,
                            color = amountColors.credit,
                        )
                        Text(
                            text = "  " + MoneyFormat.signed(group.debits, positive = false, currencyCode = group.currency),
                            style = MaterialTheme.typography.labelMedium,
                            color = amountColors.debit,
                        )
                    }
                    if (group.otherCurrencyCount > 0) {
                        Text(
                            text =
                                pluralStringResource(
                                    R.plurals.account_month_other_currency,
                                    group.otherCurrencyCount,
                                    group.otherCurrencyCount,
                                ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(group.transactions, key = { "tx_${it.id}" }) { tx ->
                    TransactionRow(
                        tx = tx,
                        expanded = expandedTxId == tx.id,
                        onToggleExpanded = { expandedTxId = TransactionExpansion.toggle(expandedTxId, tx.id) },
                        loadSms = { viewModel.smsBodyFor(tx.rawSmsId) },
                        balanceGated = state.balanceGated,
                        balancesRevealed = state.balancesRevealed,
                        onAddNote = { noteDialogFor = tx },
                        onOpenMessage = { openTransaction(tx) },
                        onCorrect = { viewModel.correct(tx.id, it) },
                    )
                }
            }
            item(key = "tx_load_more") {
                LoadMoreRow(
                    hasMore = state.hasMoreTransactions,
                    loading = state.isLoadingMore,
                    onLoadMore = viewModel::loadMore,
                )
            }
        }
    }

    if (nameDialog) {
        val account = state.account
        AccountEditDialog(
            stored = account?.nickname,
            bankName = state.bankName,
            onDismiss = { nameDialog = false },
            onConfirm = {
                nameDialog = false
                account?.let { a -> viewModel.setNickname(a.id, it) }
            },
        )
    }
    noteDialogFor?.let { tx ->
        AddNoteDialog(
            initial = tx.note.orEmpty(),
            onDismiss = { noteDialogFor = null },
            onConfirm = { note ->
                viewModel.addNote(tx.id, note)
                noteDialogFor = null
            },
        )
    }
}

@Composable
private fun TransactionRow(
    tx: TransactionEntity,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    loadSms: suspend () -> String?,
    balanceGated: Boolean,
    balancesRevealed: Boolean,
    onAddNote: () -> Unit,
    onOpenMessage: () -> Unit,
    onCorrect: (FinanceCorrection) -> Unit,
) {
    Card(
        modifier =
            Modifier.fillMaxWidth().clickable(
                onClickLabel =
                    if (expanded) {
                        stringResource(R.string.finance_collapse_section)
                    } else {
                        stringResource(R.string.finance_expand_section)
                    },
                onClick = onToggleExpanded,
            ),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    TransactionTitleText(tx, style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = RelativeTime.format(tx.timestamp, rememberRelativeTimeStrings()),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AmountText(amount = tx.amount, currency = tx.currency, type = tx.type)
            }
            tx.note?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            AnimatedVisibility(visible = expanded) {
                TransactionExpansionDetails(
                    tx = tx,
                    loadSms = loadSms,
                    balanceGated = balanceGated,
                    balancesRevealed = balancesRevealed,
                    onOpenMessage = onOpenMessage,
                    onAddNote = onAddNote,
                    onCorrect = onCorrect,
                )
            }
        }
    }
}

@Composable
private fun AddNoteDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.account_add_note)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.account_note_label)) },
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountEditDialog(
    stored: String?,
    bankName: String,
    onDismiss: () -> Unit,
    onConfirm: (String?) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(AccountLooks.name(stored).orEmpty()) }
    val initial = remember(stored) { AccountLooks.look(stored) }
    var icon by rememberSaveable { mutableStateOf(initial.icon) }
    var color by rememberSaveable { mutableStateOf(initial.colorIndex) }
    val bank = IranBankIcons.byKey(IranBankIcons.keyFor(bankName))
    val tint = color?.let { Color(AccountLooks.palette[it]) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.finance_edit_account)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.finance_edit_account_name_label)) },
                )
                Text(stringResource(R.string.finance_edit_account_icon), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (bank != null) {
                        ChoiceBox(selected = icon == null || icon == AccountLooks.BANK_ICON, onClick = { icon = null }) {
                            BankKeyTile(bank, colorOverride = tint, size = 40.dp)
                        }
                    }
                    for ((id, vector) in AccountLooks.icons) {
                        ChoiceBox(selected = icon == id, onClick = { icon = id }) {
                            BankIconTile(tint ?: MaterialTheme.colorScheme.primary, icon = vector, size = 40.dp)
                        }
                    }
                }
                Text(stringResource(R.string.finance_edit_account_color), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceBox(selected = color == null, onClick = { color = null }) {
                        BankIconTile(
                            MaterialTheme.colorScheme.outline,
                            label = stringResource(R.string.finance_edit_account_auto),
                            size = 32.dp,
                        )
                    }
                    AccountLooks.palette.forEachIndexed { index, argb ->
                        ChoiceBox(selected = color == index, onClick = { color = index }) {
                            Box(Modifier.size(32.dp).clip(CircleShape).background(Color(argb)))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(AccountLooks.encode(text, AccountLook(icon, color))) }) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun ChoiceBox(
    selected: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .border(2.dp, if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(3.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}
