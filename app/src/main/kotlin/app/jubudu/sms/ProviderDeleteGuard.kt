package app.jubudu.sms

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * The delete guard (setting `keep_provider_messages`): when it is on,
 * [TelephonyWriter] never deletes from the phone's SMS store.
 *
 * Read synchronously on the delete path, so it is a warm cache - one eager
 * collector for the app's lifetime, the same reasoning as `hotGate` in
 * `DataModule` (a cold DataStore read per delete can hang behind a
 * concurrent write). Until the first real value arrives the cache holds
 * `true`: the SAFE answer, because a delete that is wrongly skipped loses
 * nothing, while a delete that wrongly goes through is irreversible.
 */
fun interface ProviderDeleteGuard {
    /** True when the phone's SMS store must not be deleted from. */
    fun keepProviderMessages(): Boolean

    companion object {
        /** Guard that is always on; the default for code with no settings at hand. */
        val ALWAYS_KEEP = ProviderDeleteGuard { true }

        /** Warm-cache guard over the setting's flow. */
        fun warm(
            scope: CoroutineScope,
            source: Flow<Boolean>,
        ): ProviderDeleteGuard {
            val state: StateFlow<Boolean> = source.stateIn(scope, SharingStarted.Eagerly, true)
            return ProviderDeleteGuard { state.value }
        }
    }
}
