package app.jubudu.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.di.ApplicationScope
import app.jubudu.diagnostics.Diag
import app.jubudu.domain.model.CodeArrivalMode
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Debug builds only. `adb shell am broadcast -n app.jubudu.debug/app.jubudu.debug.CodeSettingsReceiver
 * -a app.jubudu.debug.SET_CODE_SETTINGS --es mode COPY_SILENT --ez never_contacts true --ez mark_read false`
 * sets the code-delivery settings (any extra may be left out) and logs `code settings set` (tag CodeSettings).
 * The emulator scenario uses it to run each mode. Guarded by the DUMP permission in the debug manifest.
 */
class CodeSettingsReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entry {
        fun settings(): SettingsRepository

        @ApplicationScope
        fun scope(): CoroutineScope
    }

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != ACTION) return
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, Entry::class.java)
        val pending = goAsync()
        entry.scope().launch {
            try {
                val settings = entry.settings()
                intent.getStringExtra("mode")?.let { settings.setCodeArrivalMode(CodeArrivalMode.fromStored(it)) }
                if (intent.hasExtra("never_contacts")) settings.setNeverCodesFromContacts(intent.getBooleanExtra("never_contacts", true))
                if (intent.hasExtra("mark_read")) settings.setMarkCodeMessagesRead(intent.getBooleanExtra("mark_read", false))
                Diag.i(TAG, "code settings set")
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val ACTION = "app.jubudu.debug.SET_CODE_SETTINGS"
        const val TAG = "CodeSettings"
    }
}
