package app.jubudu.notification

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.ChecksSdkIntAtLeast
import app.jubudu.R
import app.jubudu.domain.text.PersianText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Single place OTP codes are written to the system clipboard.
 *
 * - On API 33+ every clip is flagged [ClipDescription.EXTRA_IS_SENSITIVE] so
 *   the system preview masks the code and clipboard-history keyboards can
 *   honor it.
 * - The delayed clear must READ the clipboard first (to leave a clip the user copied
 *   meanwhile alone), and since Android 10 only the focused app or the default keyboard
 *   may read it, so a clear from the background silently does nothing. Android 13+ also
 *   expires the clip itself (about an hour, and the sensitive flag keeps it out of
 *   previews). So the app clears only on Android 9-12 and only while its own UI is in the
 *   foreground; everywhere else it does not schedule a clear that cannot work
 *   ([canClearAfterDelay]). The user-facing text never promises a clear.
 *
 * Logging convention (applies to the whole codebase): message bodies, OTP
 * codes, amounts, account numbers and phone numbers must NEVER be logged -
 * diagnostics may reference ids, counts and categories only.
 */
object OtpClipboard {
    private const val CLEAR_AFTER_MS = 60_000L

    /**
     * Copies [otp] to the clipboard, flagged sensitive, with a timed clear.
     *
     * [sdkInt] is injectable (defaulting to the device's real level) so both
     * API branches are unit-testable in the default Robolectric sandbox -
     * `@Config(sdk = ...)` pins would split the sandbox and re-trigger the
     * native-runtime extraction race (see RobolectricSandboxConventionTest).
     */
    fun copy(
        context: Context,
        otp: String,
        clearScope: CoroutineScope,
        sdkInt: Int = Build.VERSION.SDK_INT,
        appInForeground: () -> Boolean = { isAppInForeground() },
    ) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val label = context.getString(R.string.otp_clip_label)
        val clip = ClipData.newPlainText(label, PersianText.normalizeText(otp))
        if (atLeast(sdkInt, Build.VERSION_CODES.TIRAMISU)) {
            clip.description.extras =
                PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
        }
        clipboard.setPrimaryClip(clip)
        if (canClearAfterDelay(sdkInt, appInForeground())) {
            clearScope.launch {
                delay(CLEAR_AFTER_MS)
                // Re-check: the user may have left the app meanwhile, and then the read below cannot work.
                if (canClearAfterDelay(sdkInt, appInForeground())) clearIfStillOurs(clipboard, label, sdkInt)
            }
        }
    }

    /** Clears the primary clip only if it is still this app's OTP clip. */
    internal fun clearIfStillOurs(
        clipboard: ClipboardManager,
        label: String,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ) {
        // The direct check is what lint's NewApi follows for clearPrimaryClip (API 28).
        if (!atLeast(sdkInt, Build.VERSION_CODES.P)) return
        if (!canClearAfterDelay(sdkInt, appInForeground = true)) return
        if (!shouldClear(clipboard.primaryClipDescription?.label?.toString(), label)) return
        runCatching { clipboard.clearPrimaryClip() }
    }

    /**
     * Whether a delayed clear can work: Android 9-12 (13+ expires the clip itself and the
     * background read is not allowed from 10) and the app in the foreground (it may read the clipboard then).
     */
    internal fun canClearAfterDelay(
        sdkInt: Int,
        appInForeground: Boolean,
    ): Boolean = appInForeground && atLeast(sdkInt, Build.VERSION_CODES.P) && !atLeast(sdkInt, Build.VERSION_CODES.TIRAMISU)

    /** True while this process shows UI the user can see (the clipboard may be read then). */
    private fun isAppInForeground(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }

    /**
     * The `sdkInt >= level` check, shaped so lint's NewApi analysis follows
     * the injectable [sdkInt] the same way it follows `Build.VERSION.SDK_INT`.
     */
    @ChecksSdkIntAtLeast(parameter = 1)
    private fun atLeast(
        sdkInt: Int,
        level: Int,
    ): Boolean = sdkInt >= level

    /** Pure decision: clear only when the current clip label is our OTP label. */
    internal fun shouldClear(
        currentLabel: String?,
        ourLabel: String,
    ): Boolean = currentLabel == ourLabel

    /**
     * Whether the app should show its OWN "OTP copied" confirmation after a
     * [copy]. From Android 13 the system overlays its own confirmation UI on
     * every `setPrimaryClip`, so an app toast/snackbar on top of it would be
     * a double confirmation - the platform guidance is to show copy feedback
     * only below 13. One rule for every copy surface (notification action,
     * in-app button) so they can never diverge.
     */
    fun appShouldConfirm(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt < Build.VERSION_CODES.TIRAMISU
}
