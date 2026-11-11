package com.muyuchat.core.dsh.a11y.android

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The floating status capsule shown while an agent task drives the phone.
 *
 * ## Why this cannot live in the app UI
 *
 * The agent's whole job is to leave MCA: it presses Home, launches QQ, taps in another app. During
 * exactly that window the transcript is off-screen, so an in-chat card is invisible precisely when
 * the user wants to know whether anything is happening. A notification is only read after pulling
 * the shade down. IRIDIS solves this the same way: a capsule floating **over other apps**.
 *
 * ## Why the accessibility overlay window type
 *
 * `TYPE_ACCESSIBILITY_OVERLAY` is granted by the accessibility service we already run, so this needs
 * no `SYSTEM_ALERT_WINDOW` permission and no extra user prompt. It is also the only window type that
 * is safe here: it cannot receive focus, so it never steals input from the app the agent is driving.
 *
 * ## Why it must hide during a screenshot
 *
 * `device.screen`'s screenshot action captures the whole display. If the capsule were visible it
 * would appear inside the model's own observation — the agent would see a bar describing itself,
 * and could be confused by text it never put on screen. [setHiddenForCapture] is driven by the
 * screenshot command so the model only ever sees the app beneath.
 *
 * Deliberately built from plain views: this module has no Compose dependency, and an overlay must
 * inflate cheaply on whatever process is already running.
 */
internal class A11yAgentOverlay(private val service: DshA11yService) {

    private val main = Handler(Looper.getMainLooper())
    private var root: FrameLayout? = null
    private var titleView: TextView? = null
    private var statusView: TextView? = null
    private var dotView: View? = null
    private var onStop: (() -> Unit)? = null

    fun isShowing(): Boolean = root != null

    /** True when the window is attached but hidden for a capture. */
    fun isHiddenForCapture(): Boolean = root?.visibility == View.INVISIBLE

    /**
     * Shows or updates the capsule.
     *
     * [headline] is the human title ("读取或操作屏幕"), [detail] the progress line
     * ("第 2 步已完成"). [stop] is the one control that matters once the agent has left the app.
     */
    fun show(headline: String, detail: String = "", stop: () -> Unit) {
        onStop = stop
        // Run inline when already on the main thread.
        //
        // `main.post` never ran the body on device: `show requested` was logged and neither the
        // success nor the rejected branch ever followed, which means the message was queued on a
        // handler whose looper was not pumping. Window changes are main-thread work, and every
        // caller here is already on the main thread, so the post added a hop and lost the call.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showNow(headline, detail)
        } else {
            main.post { showNow(headline, detail) }
        }
    }

    private fun showNow(headline: String, detail: String) {
        val existing = root
        if (existing != null) {
            applyText(headline, detail)
            return
        }
        val wm = service.getSystemService(WindowManager::class.java)
        if (wm == null) {
            android.util.Log.w(OVERLAY_TAG, "no WindowManager on the a11y service")
            return
        }
        val card = buildCard()
        val container = FrameLayout(service).apply {
            clipToPadding = false
            setPadding(dp(10), dp(10), dp(10), dp(14))
        }
        container.addView(
            card,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, dp(42))
        )
        applyText(headline, detail)
        runCatching {
            wm.addView(container, windowParams())
        }.onSuccess {
            android.util.Log.w(OVERLAY_TAG, "overlay attached")
            root = container
            card.alpha = 0f
            card.animate().alpha(1f).setDuration(220L).start()
        }.onFailure { error ->
            android.util.Log.w(
                OVERLAY_TAG,
                "addView rejected: " + (error.message ?: error.javaClass.simpleName)
            )
            titleView = null
            statusView = null
            dotView = null
        }
    }

    /** Updates text only; a no-op when nothing is showing. */
    fun update(headline: String, detail: String = "") = onMainThread { applyText(headline, detail) }

    fun hide() = onMainThread { hideNow() }

    private fun hideNow() {
        val view = root ?: return
        val wm = service.getSystemService(WindowManager::class.java)
        runCatching { wm?.removeView(view) }
        android.util.Log.w(OVERLAY_TAG, "overlay hidden")
        root = null
        titleView = null
        statusView = null
        dotView = null
        onStop = null
    }

    /**
     * Runs [block] on the main thread, inline when already there.
     *
     * Same reason as [show]: a queued handler hop lost the call entirely on device.
     */
    private inline fun onMainThread(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            main.post { block() }
        }
    }

    /**
     * Hides the capsule around a screenshot so the model never observes its own status bar.
     *
     * `INVISIBLE` rather than removal: tearing the window down and rebuilding it on every screenshot
     * would flicker, and the capsule's position must stay stable across the agent's turn.
     */
    fun setHiddenForCapture(hidden: Boolean) {
        // Must be synchronous: the screenshot is taken immediately after this returns, so a queued
        // visibility change would capture the capsule at its old state.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            root?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        } else {
            main.post { root?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE }
        }
    }

    private fun applyText(headline: String, detail: String) {
        titleView?.let { view ->
            if (view.text.toString() != headline) {
                view.text = headline
                view.alpha = 0.35f
                view.animate().alpha(1f).setDuration(180L).start()
            }
        }
        statusView?.let { view ->
            val wasGone = view.visibility == View.GONE
            view.text = detail
            view.visibility = if (detail.isBlank()) View.GONE else View.VISIBLE
            if (wasGone && detail.isNotBlank()) {
                view.alpha = 0f
                view.animate().alpha(1f).setDuration(180L).start()
            }
        }
    }

    private fun buildCard(): LinearLayout {
        val accent = ACCENT
        val card = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(SURFACE)
                cornerRadius = dp(21).toFloat()
                setStroke(maxOf(1, dp(1) / 2), HAIRLINE)
            }
            elevation = dp(8).toFloat()
            outlineProvider = ViewOutlineProvider.BACKGROUND
            setPadding(dp(13), 0, dp(4), 0)
        }

        val dot = View(service).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accent)
            }
        }
        dotView = dot

        val texts = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(service).apply {
            setTextColor(TITLE_INK)
            textSize = 12.5f
            maxLines = 1
            includeFontPadding = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val status = TextView(service).apply {
            setTextColor(SUB_INK)
            textSize = 10.5f
            maxLines = 1
            includeFontPadding = false
            setPadding(0, dp(1), 0, 0)
        }
        titleView = title
        statusView = status
        texts.addView(title)
        texts.addView(status)

        val stopButton = TextView(service).apply {
            text = STOP_LABEL
            setTextColor(STOP_INK)
            textSize = 12.5f
            gravity = Gravity.CENTER
            includeFontPadding = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = GradientDrawable().apply {
                setColor(STOP_BACKGROUND)
                cornerRadius = dp(17).toFloat()
            }
            setPadding(dp(13), 0, dp(13), 0)
            setOnClickListener { onStop?.invoke() }
        }

        card.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)))
        card.addView(
            texts,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(9) }
        )
        card.addView(
            stopButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply {
                marginStart = dp(11)
            }
        )
        return card
    }

    private fun windowParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        // NOT_FOCUSABLE: the agent is driving another app, and a focusable window would steal its
        // input. NOT_TOUCH_MODAL keeps taps outside the capsule going where the user aimed them.
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        // Anchored to the top-right corner, not centred.
        //
        // The capsule is WRAP_CONTENT, so a centred window moves its own left edge whenever the
        // line lengths change ("正在执行" vs "已达上限"). That made the stop button's x position
        // unpredictable from outside: on device a tap at a coordinate measured from one frame
        // produced no CancelAgentRun command at all (the command ledger stayed empty), because the
        // chip had shifted between the measurement and the tap. With END gravity plus a fixed
        // margin, the chip's centre is a function of screen width only.
        gravity = Gravity.TOP or Gravity.END
        y = dp(22)
        // WindowManager.LayoutParams has no margin fields; with END gravity a negative x moves the
        // window inboard by that many pixels.
        x = -dp(12)
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        service.resources.displayMetrics
    ).toInt()

    private companion object {
        const val OVERLAY_TAG = "A11yAgentOverlay"
        const val STOP_LABEL = "停止"

        /**
         * One palette for both themes.
         *
         * The capsule floats over apps that do not share MCA's theme, so it cannot borrow either
         * side's colours: a dark surface with white ink stays legible over any background, which is
         * the same reason IRIDIS keeps its frosted surface slightly more opaque than an in-app card.
         */
        val SURFACE: Int = Color.argb(0xEE, 0x1C, 0x1C, 0x1E)
        val HAIRLINE: Int = 0x22FFFFFF
        val TITLE_INK: Int = 0xFFF2F2F4.toInt()
        val SUB_INK: Int = 0xFFB9B9BE.toInt()
        val ACCENT: Int = 0xFF7FB2FF.toInt()
        val STOP_BACKGROUND: Int = 0xFF3A2A2C.toInt()
        val STOP_INK: Int = 0xFFFF8F8F.toInt()
    }
}
