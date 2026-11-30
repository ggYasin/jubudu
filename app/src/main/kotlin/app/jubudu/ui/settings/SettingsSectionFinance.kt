package app.jubudu.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.jubudu.R
import app.jubudu.domain.model.CurrencyCatalog
import app.jubudu.domain.model.FinanceTab
import app.jubudu.domain.model.IranUnit
import app.jubudu.domain.model.StartDestination
import app.jubudu.ui.alerts.displayName
import app.jubudu.ui.components.displayName
import app.jubudu.ui.finance.displayName

/** Rows of the Finance section (see [SettingsContext.settingsRowEntries]). */
@Composable
internal fun SettingsContext.financeRow(
    item: SettingsItem,
    section: SettingsSection,
    title: String,
): SettingsRowEntry =
    when (item) {
        SettingsItem.SHOW_FINANCE_TAB -> {
            toggle(
                section = section,
                title = title,
                summary =
                    stringResource(
                        if (state.sections.finance) {
                            R.string.settings_show_tab_on
                        } else {
                            R.string.settings_show_finance_tab_off
                        },
                    ),
                checked = state.sections.finance,
                onToggle = { viewModel.setSectionEnabled(StartDestination.FINANCE, it) },
            )
        }

        SettingsItem.FINANCE_PILL_ORDER -> {
            row(section, title, stringResource(R.string.settings_pill_order_summary)) {
                openDialog(SettingsDialog.FINANCE_PILL_ORDER)
            }
        }

        SettingsItem.FINANCE_VISIBLE_PILLS -> {
            val pills by viewModel.financePills.collectAsStateWithLifecycle()
            row(section, title, visiblePillsSummary(pills)) {
                openDialog(SettingsDialog.FINANCE_VISIBLE_PILLS)
            }
        }

        // Privacy, not Appearance: hiding balances behind the device lock is
        // a confidentiality control, not a cosmetic one - living under
        // Finance also keeps it visually distinct from the extracted-details
        // verbosity toggle, which users previously conflated with it.
        SettingsItem.SHOW_BALANCE -> {
            toggle(
                section = section,
                title = title,
                summary =
                    stringResource(
                        if (state.showBalance) {
                            R.string.settings_show_balance_on
                        } else {
                            R.string.settings_show_balance_off
                        },
                    ),
                checked = state.showBalance,
                onToggle = viewModel::setShowBalance,
            )
        }

        SettingsItem.DEFAULT_FINANCE_FILTER -> {
            row(section, title, state.defaultFinanceFilter.displayName()) {
                openDialog(SettingsDialog.DEFAULT_FINANCE_FILTER)
            }
        }

        SettingsItem.FINANCE_CURRENCY -> {
            row(
                section,
                title,
                state.financeCurrency?.let { code ->
                    stringResource(R.string.settings_finance_currency_forced_summary, currencyOptionLabel(code))
                } ?: stringResource(R.string.settings_finance_currency_auto_summary),
            ) { openDialog(SettingsDialog.FINANCE_CURRENCY) }
        }

        SettingsItem.FINANCE_DISPLAY_UNIT -> {
            row(section, title, iranUnitLabel(state.financeDisplayUnit)) { openDialog(SettingsDialog.FINANCE_DISPLAY_UNIT) }
        }

        else -> {
            error("Not a Finance row: $item")
        }
    }

/** Dialogs opened from the Finance section's rows. */
@Composable
internal fun SettingsContext.financeDialogs(which: SettingsDialog) {
    when (which) {
        SettingsDialog.FINANCE_VISIBLE_PILLS -> {
            val pills by viewModel.financePills.collectAsStateWithLifecycle()
            VisiblePillsDialog(
                pills = pills,
                hint = stringResource(R.string.settings_finance_visible_pills_hint),
                label = { it.displayName() },
                onConfirm = {
                    viewModel.setFinanceHiddenPills(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.FINANCE_PILL_ORDER -> {
            // Hidden pills are reordered too (order and visibility are
            // independent preferences), exactly like the Inbox.
            val pills by viewModel.financePills.collectAsStateWithLifecycle()
            PillOrderDialog(
                title = stringResource(R.string.settings_pill_order),
                order = pills.ordered,
                label = { it.displayName() },
                onOrderChange = viewModel::setFinancePillOrder,
                onReset = {
                    viewModel.resetFinancePillOrder()
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.DEFAULT_FINANCE_FILTER -> {
            RadioDialog(
                title = stringResource(R.string.settings_default_finance_filter),
                options = FinanceTab.entries.map { it to it.displayName() },
                selected = state.defaultFinanceFilter,
                onSelect = {
                    viewModel.setDefaultFinanceFilter(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.FINANCE_DISPLAY_UNIT -> {
            RadioDialog(
                title = stringResource(R.string.settings_finance_display_unit),
                options = IranUnit.entries.map { it to iranUnitLabel(it) },
                selected = state.financeDisplayUnit,
                onSelect = {
                    viewModel.setFinanceDisplayUnit(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        SettingsDialog.FINANCE_CURRENCY -> {
            RadioDialog(
                title = stringResource(R.string.settings_finance_currency),
                options =
                    listOf<Pair<String?, String>>(null to stringResource(R.string.settings_finance_currency_auto)) +
                        CurrencyCatalog.codes.sorted().map { code -> code to currencyOptionLabel(code) },
                selected = state.financeCurrency,
                onSelect = {
                    viewModel.setFinanceCurrency(it)
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        }

        else -> {
            Unit
        }
    }
}

@Composable
private fun iranUnitLabel(unit: IranUnit): String =
    stringResource(if (unit == IranUnit.TOMAN) R.string.settings_finance_unit_toman else R.string.settings_finance_unit_rial)

/** "INR (₹)" - the ISO code first (what a bank SMS prints), its display symbol after. */
private fun currencyOptionLabel(code: String): String = "$code (${CurrencyCatalog.of(code).symbol.trim()})"
