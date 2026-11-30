package app.jubudu.data.prefs

import app.jubudu.di.ApplicationScope
import app.jubudu.domain.calendar.ShamsiDigits
import app.jubudu.domain.model.IranDisplay
import app.jubudu.domain.model.MoneyFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps [MoneyFormat.iranDisplay] equal to the user's settings (Toman or Rial; Persian digits follow the Shamsi digits
 * setting), so every `MoneyFormat.format` call site shows Iranian amounts the way the user chose.
 */
@Singleton
class IranMoneyDisplayBinder
    @Inject
    constructor(
        private val settings: SettingsRepository,
        @ApplicationScope private val scope: CoroutineScope,
    ) {
        /** Starts the observer; call once from the application's `onCreate`. */
        fun start() {
            scope.launch {
                combine(settings.financeDisplayUnit, settings.shamsiDigits) { unit, digits ->
                    IranDisplay(unit, digits == ShamsiDigits.PERSIAN)
                }.collect { MoneyFormat.iranDisplay = it }
            }
        }
    }
