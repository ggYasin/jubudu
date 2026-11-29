package app.jubudu.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.withTransaction
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.ThreadRekeyer
import app.jubudu.di.ApplicationScope
import app.jubudu.di.UiSettingsDataStore
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the stored sender keys and the live key rule under one region.
 *
 * Sender keys depend on [SenderNormalizer.defaultRegion] (the SIM). The v24->v25 migration
 * re-keys under whatever region is known when the database first opens; with no SIM then,
 * nothing is re-keyed and later rows (keyed once a region is known) would split one number
 * into two threads. This guard remembers the region the keys were last built under (in the
 * UI settings store, which the settings backup does not cover - it is device state) and, at
 * app start, re-runs the idempotent [ThreadRekeyer] off the main thread, in one transaction,
 * whenever the current region is known and differs from the remembered one. The very first run
 * (nothing remembered) re-keys once, which is cheap and a no-op when the keys are already right.
 */
@Singleton
class SenderKeyRegionGuard
    @Inject
    constructor(
        private val database: JubuduDatabase,
        @UiSettingsDataStore private val store: DataStore<Preferences>,
        @ApplicationScope private val scope: CoroutineScope,
    ) {
        fun onAppStart() {
            scope.launch(Dispatchers.IO) {
                try {
                    reconcile(SenderNormalizer.defaultRegion)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Diag.w(TAG, "region re-key failed", e)
                }
            }
        }

        /** Returns true when a re-key ran. */
        internal suspend fun reconcile(region: String?): Boolean {
            if (region == null) return false
            if (store.data.first()[KEY_REGION] == region) return false
            val result = database.withTransaction { ThreadRekeyer.rekey(database.openHelper.writableDatabase, region) }
            store.edit { it[KEY_REGION] = region }
            Diag.i(
                TAG,
                "threads re-keyed for region change",
                count("rekeyedSenders", result.rekeyedSenders),
                count("mergedThreads", result.mergedThreads),
            )
            return true
        }

        internal companion object {
            private const val TAG = "SenderKeyRegionGuard"
            val KEY_REGION = stringPreferencesKey("sender_key_region")
        }
    }
