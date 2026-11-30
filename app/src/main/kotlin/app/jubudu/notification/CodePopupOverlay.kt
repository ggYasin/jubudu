package app.jubudu.notification

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.net.toUri
import app.jubudu.R
import app.jubudu.domain.delivery.CodePopupCard
import app.jubudu.domain.delivery.CodePopupState
import kotlinx.coroutines.CoroutineScope

/** Shows the code card over other apps. A seam so the router's tests need no windows. */
interface CodePopupPresenter {
    /** True when a card can be shown now (the "display over other apps" permission is granted). */
    fun canShow(): Boolean

    fun show(card: CodePopupCard)
}

/** Whether the "display over other apps" permission is granted. */
fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

/** The system screen where the user grants the permission to this app. */
fun overlayPermissionIntent(context: Context): Intent =
    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/**
 * The overlay card (TYPE_APPLICATION_OVERLAY): sender, the code large, Copy, Open conversation, Dismiss.
 * Touches outside the card pass through (FLAG_NOT_TOUCH_MODAL / NOT_FOCUSABLE). One card at a time; a new
 * code replaces it. All view work runs on the main thread.
 */
class CodePopupOverlay(
    context: Context,
    private val scope: CoroutineScope,
) : CodePopupPresenter {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val state = CodePopupState()
    private var view: View? = null

    /** Called when no card is showing any more (dismissed, expired, or replaced by nothing). */
    var onClosed: (() -> Unit)? = null
    private val tick = Runnable { if (state.expireIfDue(System.currentTimeMillis())) removeView() }

    override fun canShow(): Boolean = canDrawOverlays(appContext)

    override fun show(card: CodePopupCard) {
        handler.post { showOnMain(card) }
    }

    private fun showOnMain(card: CodePopupCard) {
        val wm = appContext.getSystemService(WindowManager::class.java) ?: return
        removeView(notify = false)
        state.show(card, System.currentTimeMillis())
        val newView = buildView(card)
        val params =
            WindowManager
                .LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = dp(48)
                }
        try {
            wm.addView(newView, params)
        } catch (_: RuntimeException) {
            // Permission revoked meanwhile or no window available: the heads-up notification already stands in.
            state.dismiss()
            onClosed?.invoke()
            return
        }
        view = newView
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, CodePopupState.AUTO_DISMISS_MS)
    }

    private fun removeView(notify: Boolean = true) {
        handler.removeCallbacks(tick)
        val v = view ?: return
        view = null
        state.dismiss()
        runCatching { appContext.getSystemService(WindowManager::class.java)?.removeView(v) }
        if (notify) onClosed?.invoke()
    }

    private fun dp(value: Int): Int = (value * appContext.resources.displayMetrics.density).toInt()

    private fun buildView(card: CodePopupCard): View {
        val root =
            LinearLayout(appContext).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(16), dp(20), dp(12))
                background =
                    GradientDrawable().apply {
                        setColor(0xFFFFFFFF.toInt())
                        cornerRadius = dp(16).toFloat()
                    }
                elevation = dp(8).toFloat()
            }
        val lp =
            LinearLayout
                .LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        root.addView(
            TextView(appContext).apply {
                text = card.sender
                setTextColor(0xFF444444.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            },
            lp,
        )
        root.addView(
            TextView(appContext).apply {
                text = card.code
                setTextColor(0xFF000000.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, dp(8))
            },
            lp,
        )
        val buttons = LinearLayout(appContext).apply { orientation = LinearLayout.HORIZONTAL }
        val weight = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        buttons.addView(
            button(R.string.code_popup_copy) {
                OtpClipboard.copy(appContext, card.code, scope)
                removeView()
            },
            weight,
        )
        buttons.addView(
            button(R.string.code_popup_open) {
                openConversation(card)
                removeView()
            },
            weight,
        )
        buttons.addView(button(R.string.code_popup_dismiss) { removeView() }, weight)
        root.addView(buttons, lp)
        return root
    }

    private fun button(
        textRes: Int,
        onClick: () -> Unit,
    ) = Button(appContext).apply {
        setText(textRes)
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun openConversation(card: CodePopupCard) {
        val uri = "jubudu://conversation/${card.threadId}?messageId=${card.messageId}".toUri()
        val intent =
            Intent(Intent.ACTION_VIEW, uri)
                .setClassName(appContext, "app.jubudu.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching { appContext.startActivity(intent) }
    }
}
