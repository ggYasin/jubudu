package app.jubudu.data.iranrules

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.jubudu.domain.iranrules.RulesScreenModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The user's values of the Persian pack settings (state broadcasts, political/rally, charity, opt-out footer), one DataStore key
 * each (`iran_setting_<key>`). Only keys of [RulesScreenModel.SETTING_OPTIONS] with an offered value are kept. Readers build
 * `IranSettings.of(pack, overrides)` from [overrides].
 */
@Singleton
class IranSettingsStore
    @Inject
    constructor(
        private val dataStore: DataStore<Preferences>,
    ) {
        val overrides: Flow<Map<String, String>> =
            dataStore.data.map { prefs ->
                buildMap {
                    for (key in RulesScreenModel.SETTING_OPTIONS.keys) prefs[keyOf(key)]?.let { put(key, it) }
                }
            }

        /** Stores [value] for [key]; an unknown key or a value the row does not offer is ignored. Returns whether it was stored. */
        suspend fun set(
            key: String,
            value: String,
        ): Boolean {
            if (RulesScreenModel.SETTING_OPTIONS[key]?.contains(value) != true) return false
            dataStore.edit { it[keyOf(key)] = value }
            return true
        }

        suspend fun reset() {
            dataStore.edit { prefs -> for (key in RulesScreenModel.SETTING_OPTIONS.keys) prefs.remove(keyOf(key)) }
        }

        private fun keyOf(key: String) = stringPreferencesKey("iran_setting_$key")
    }
