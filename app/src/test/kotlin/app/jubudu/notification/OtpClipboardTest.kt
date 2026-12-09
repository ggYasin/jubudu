package app.jubudu.notification

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import app.jubudu.R
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Clipboard hygiene for OTP copies (plain text, never flagged sensitive + guarded timed clear).
 *
 * API-level branches are exercised by injecting the sdk level into
 * [OtpClipboard] instead of pinning `@Config(sdk = ...)` - sdk pins split
 * the Robolectric sandbox and re-trigger the native-runtime extraction
 * race (see RobolectricSandboxConventionTest).
 */
@RunWith(RobolectricTestRunner::class)
class OtpClipboardTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val clipboard get() = context.getSystemService(ClipboardManager::class.java)!!
    private val label get() = context.getString(R.string.otp_clip_label)

    @Test
    fun `app confirms its own copy below api 33`() {
        assertThat(OtpClipboard.appShouldConfirm(Build.VERSION_CODES.S)).isTrue()
    }

    @Test
    fun `app confirmation is suppressed from api 33 where the system shows its own`() {
        assertThat(OtpClipboard.appShouldConfirm(Build.VERSION_CODES.TIRAMISU)).isFalse()
        assertThat(OtpClipboard.appShouldConfirm(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)).isFalse()
    }

    @Test
    fun `copy on api 33 places plain text, not flagged sensitive like a password`() {
        OtpClipboard.copy(
            context,
            "123456",
            CoroutineScope(Dispatchers.Unconfined),
            sdkInt = Build.VERSION_CODES.TIRAMISU,
        )
        val description = clipboard.primaryClipDescription!!
        assertThat(description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) ?: false).isFalse()
        assertThat(
            clipboard.primaryClip!!
                .getItemAt(0)
                .text
                .toString(),
        ).isEqualTo("123456")
    }

    @Test
    fun `copy on api 28 places the otp without the sensitive flag and without crashing`() {
        OtpClipboard.copy(
            context,
            "654321",
            CoroutineScope(Dispatchers.Unconfined),
            sdkInt = Build.VERSION_CODES.P,
        )
        assertThat(
            clipboard.primaryClip!!
                .getItemAt(0)
                .text
                .toString(),
        ).isEqualTo("654321")
        val extras = clipboard.primaryClipDescription?.extras
        assertThat(extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) ?: false).isFalse()
    }

    @Test
    fun `clear only fires while the clipboard still holds our otp clip`() {
        clipboard.setPrimaryClip(ClipData.newPlainText(label, "123456"))
        OtpClipboard.clearIfStillOurs(clipboard, label, sdkInt = Build.VERSION_CODES.S)
        val remaining =
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString()
                .orEmpty()
        assertThat(remaining).isNotEqualTo("123456")
    }

    @Test
    fun `clear never wipes a clip the user copied afterwards`() {
        clipboard.setPrimaryClip(ClipData.newPlainText("user label", "user data"))
        OtpClipboard.clearIfStillOurs(clipboard, label, sdkInt = Build.VERSION_CODES.S)
        assertThat(
            clipboard.primaryClip!!
                .getItemAt(0)
                .text
                .toString(),
        ).isEqualTo("user data")
    }

    @Test
    fun `clear is a no-op below api 28`() {
        clipboard.setPrimaryClip(ClipData.newPlainText(label, "123456"))
        OtpClipboard.clearIfStillOurs(clipboard, label, sdkInt = Build.VERSION_CODES.O)
        assertThat(
            clipboard.primaryClip!!
                .getItemAt(0)
                .text
                .toString(),
        ).isEqualTo("123456")
    }

    @Test
    fun `shouldClear is a strict label match`() {
        assertThat(OtpClipboard.shouldClear("OTP", "OTP")).isTrue()
        assertThat(OtpClipboard.shouldClear("other", "OTP")).isFalse()
        assertThat(OtpClipboard.shouldClear(null, "OTP")).isFalse()
    }

    @Test
    fun `the delayed clear is only attempted on android 9 to 12 with the app in the foreground`() {
        assertThat(OtpClipboard.canClearAfterDelay(Build.VERSION_CODES.O, appInForeground = true)).isFalse()
        assertThat(OtpClipboard.canClearAfterDelay(Build.VERSION_CODES.P, appInForeground = true)).isTrue()
        assertThat(OtpClipboard.canClearAfterDelay(Build.VERSION_CODES.S_V2, appInForeground = true)).isTrue()
        assertThat(OtpClipboard.canClearAfterDelay(Build.VERSION_CODES.S, appInForeground = false)).isFalse()
        // 13+: the system expires the clip itself; no dead clear.
        assertThat(OtpClipboard.canClearAfterDelay(Build.VERSION_CODES.TIRAMISU, appInForeground = true)).isFalse()
        assertThat(OtpClipboard.canClearAfterDelay(36, appInForeground = true)).isFalse()
    }

    @Test
    fun `no clear is scheduled from the background or on android 13 plus`() {
        val testScope = kotlinx.coroutines.test.TestScope()
        OtpClipboard.copy(context, "111111", testScope, sdkInt = Build.VERSION_CODES.S, appInForeground = { false })
        OtpClipboard.copy(context, "222222", testScope, sdkInt = Build.VERSION_CODES.TIRAMISU, appInForeground = { true })
        testScope.testScheduler.advanceTimeBy(120_000)
        testScope.testScheduler.runCurrent()
        // Nothing was scheduled, so the clip is still ours after the delay.
        assertThat(
            clipboard.primaryClip!!
                .getItemAt(0)
                .text
                .toString(),
        ).isEqualTo("222222")
    }

    @Test
    fun `a clear is scheduled and runs on android 9 to 12 in the foreground`() {
        val testScope = kotlinx.coroutines.test.TestScope()
        OtpClipboard.copy(context, "333333", testScope, sdkInt = Build.VERSION_CODES.S, appInForeground = { true })
        testScope.testScheduler.advanceTimeBy(120_000)
        testScope.testScheduler.runCurrent()
        val remaining =
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString()
                .orEmpty()
        assertThat(remaining).isNotEqualTo("333333")
    }
}
