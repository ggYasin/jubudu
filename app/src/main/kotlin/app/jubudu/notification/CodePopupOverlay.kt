package app.jubudu.notification

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.net.toUri
import app.jubudu.R
import app.jubudu.domain.delivery.CodePopupCard
import app.jubudu.domain.delivery.CodePopupState
import kotlinx.coroutines.CoroutineScope
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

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
 * The overlay card (TYPE_APPLICATION_OVERLAY), styled after ZenSMS's code popup (v0.2.0): a compact rounded
 * card near the top of the screen - a header with a lock, "Code from <sender>" and a close X; the code large,
 * monospaced and spaced out (tap it to copy); one filled Copy code button beside Open. Follows the system's
 * light/dark mode, can be dragged out of the way by its header, and never takes focus: touches outside pass
 * through (FLAG_NOT_TOUCH_MODAL / NOT_FOCUSABLE) and the app below keeps its keyboard, so the code can be
 * pasted straight away. One card at a time; a new code replaces it. All view work runs on the main thread.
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
        val metrics = appContext.resources.displayMetrics
        val params =
            WindowManager
                .LayoutParams(
                    // Compact: the screen less a 16dp gutter each side, at most 360dp (+ the shadow margin).
                    min(metrics.widthPixels - dp(16), dp(CARD_MAX_WIDTH_DP + 2 * SHADOW_DP)),
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = dp(48)
                }
        val newView = buildView(card, wm, params)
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

    private fun copy(card: CodePopupCard) {
        OtpClipboard.copy(appContext, card.code, scope)
        // Android 13+ confirms a copy itself; below it the app does.
        if (OtpClipboard.appShouldConfirm()) Toast.makeText(appContext, R.string.otp_copied, Toast.LENGTH_SHORT).show()
        removeView()
    }

    private fun buildView(
        card: CodePopupCard,
        wm: WindowManager,
        params: WindowManager.LayoutParams,
    ): View {
        val palette = CodePopupPalette.of(appContext)
        val cardView =
            LinearLayout(appContext).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(16))
                background =
                    GradientDrawable().apply {
                        setColor(palette.surface)
                        setStroke(1, palette.outline)
                        cornerRadius = dp(16).toFloat()
                    }
                elevation = dp(SHADOW_DP).toFloat()
            }
        val header =
            LinearLayout(appContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
        header.addView(
            ImageView(appContext).apply {
                setImageResource(android.R.drawable.ic_lock_idle_lock)
                imageTintList = ColorStateList.valueOf(palette.accent)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(8) },
        )
        header.addView(
            TextView(appContext).apply {
                text = appContext.getString(R.string.code_popup_from, card.sender)
                setTextColor(palette.secondaryText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        header.addView(
            ImageView(appContext).apply {
                setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
                imageTintList = ColorStateList.valueOf(palette.secondaryText)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                contentDescription = appContext.getString(R.string.code_popup_dismiss)
                background = ripple(palette, null)
                setOnClickListener { removeView() }
            },
            // A 44dp touch target around the glyph, pulled into the card's padding so the header stays compact.
            LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                marginEnd = -dp(10)
                topMargin = -dp(6)
                bottomMargin = -dp(6)
            },
        )
        // The header is the drag handle: the card moves out of the way of what is under it.
        header.setOnTouchListener(DragToMove(wm, params, { cardView.rootView }, dp(8)))
        cardView.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        cardView.addView(
            TextView(appContext).apply {
                text = card.code
                setTextColor(palette.strongText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
                typeface = Typeface.MONOSPACE
                letterSpacing = 0.15f
                gravity = Gravity.CENTER
                // A code reads left to right in every locale.
                textDirection = View.TEXT_DIRECTION_LTR
                setPadding(0, dp(4), 0, dp(12))
                contentDescription = appContext.getString(R.string.code_popup_copy_code)
                setOnClickListener { copy(card) }
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        val actions = LinearLayout(appContext).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(
            actionButton(R.string.code_popup_open, palette.accent, fill = null, palette) {
                openConversation(card)
                removeView()
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginEnd = dp(8) },
        )
        actions.addView(
            actionButton(R.string.code_popup_copy_code, palette.onAccent, fill = palette.accent, palette) { copy(card) },
            LinearLayout.LayoutParams(0, dp(44), 1f),
        )
        cardView.addView(actions, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // The margin lets the card's shadow draw inside the window.
        return FrameLayout(appContext).apply {
            setPadding(dp(SHADOW_DP), dp(SHADOW_DP), dp(SHADOW_DP), dp(SHADOW_DP))
            clipToPadding = false
            addView(cardView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun ripple(
        palette: CodePopupPalette,
        fill: Int?,
    ): RippleDrawable {
        val shape = GradientDrawable().apply { cornerRadius = dp(8).toFloat() }
        val content =
            fill?.let { color ->
                GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(color)
                }
            }
        return RippleDrawable(ColorStateList.valueOf(palette.ripple), content, shape)
    }

    private fun actionButton(
        textRes: Int,
        textColor: Int,
        fill: Int?,
        palette: CodePopupPalette,
        onClick: () -> Unit,
    ) = Button(appContext).apply {
        setText(textRes)
        isAllCaps = false
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, Typeface.BOLD)
        stateListAnimator = null
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(16), 0, dp(16), 0)
        background = ripple(palette, fill)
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

    private companion object {
        const val CARD_MAX_WIDTH_DP = 360
        const val SHADOW_DP = 8
    }
}

/** The card's colours for the system's current light or dark mode (the overlay has no app theme). */
internal data class CodePopupPalette(
    val surface: Int,
    val outline: Int,
    val strongText: Int,
    val secondaryText: Int,
    val accent: Int,
    val onAccent: Int,
    val ripple: Int,
) {
    companion object {
        val LIGHT =
            CodePopupPalette(
                surface = 0xFFFAFAFA.toInt(),
                outline = 0xFFE0E0E0.toInt(),
                strongText = 0xFF1A1A1A.toInt(),
                secondaryText = 0xFF616161.toInt(),
                accent = 0xFF0B57D0.toInt(),
                onAccent = 0xFFFFFFFF.toInt(),
                ripple = 0x33000000,
            )
        val DARK =
            CodePopupPalette(
                surface = 0xFF2B2B2F.toInt(),
                outline = 0xFF44474E.toInt(),
                strongText = 0xFFF2F2F2.toInt(),
                secondaryText = 0xFFB0B0B8.toInt(),
                accent = 0xFFA8C7FA.toInt(),
                onAccent = 0xFF062E6F.toInt(),
                ripple = 0x33FFFFFF,
            )

        fun of(context: Context): CodePopupPalette {
            val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            return if (night == Configuration.UI_MODE_NIGHT_YES) DARK else LIGHT
        }
    }
}

/**
 * Moves the overlay window with the finger; a touch that never travels past [slop] is a tap and
 * reaches the view's click listener (performClick) as usual.
 */
private class DragToMove(
    private val wm: WindowManager,
    private val params: WindowManager.LayoutParams,
    private val window: () -> View,
    private val slop: Int,
) : View.OnTouchListener {
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false

    override fun onTouch(
        v: View,
        event: MotionEvent,
    ): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                startX = params.x
                startY = params.y
                dragging = false
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (!dragging && abs(dx) + abs(dy) > slop) dragging = true
                if (dragging) {
                    params.x = startX + dx.roundToInt()
                    params.y = (startY + dy.roundToInt()).coerceAtLeast(0)
                    runCatching { wm.updateViewLayout(window(), params) }
                }
            }

            MotionEvent.ACTION_UP -> {
                if (!dragging) v.performClick()
            }
        }
        return true
    }
}
