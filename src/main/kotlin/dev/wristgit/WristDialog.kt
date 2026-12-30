package dev.wristgit

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

private val dialogMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

internal class WristButton(
    val label: String,
    val primary: Boolean = false,
    val danger: Boolean = false,
    val onClick: () -> Unit = {}
)

/**
 * MD3 dialog with the terminal-list layout of 哔哩终端: rounded tonal surface,
 * title and divider, scrollable body, fixed button bar and a dismiss hint.
 * Colors and shapes come from [Md3Theme]; the window is sized to fit watch screens.
 */
internal class WristDialog(
    context: Context,
    title: String? = null,
    private val buttons: List<WristButton> = emptyList(),
    private val hint: String? = str(R.string.dialog_dismiss_hint)
) : Dialog(context) {
    private val theme = md3Theme(context)
    private val animationScale = Preferences(context)[Options.animation] / 100f
    private val font = theme.font
    private val haptics = theme.haptics
    val round = theme.round
    private val buttonViews = mutableListOf<TextView>()
    private var maxBodyHeight = Int.MAX_VALUE
    private var maxPanelHeight = Int.MAX_VALUE

    private fun dp(n: Int) = (n * context.resources.displayMetrics.density).roundToInt()

    private fun shape(color: Int, radius: Int = theme.radiusExtraLarge, stroke: Int? = null) =
        theme.shape(context, color, radius, stroke)

    private fun tap(view: View, fill: Int, radius: Int, action: () -> Unit) {
        val layer = Md3Motion.stateLayer(theme.onSurface)
        view.background = if (Build.VERSION.SDK_INT >= 21) {
            RippleDrawable(ColorStateList.valueOf(layer), shape(fill, radius), null)
        } else StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed),
                shape(if (fill == Color.TRANSPARENT) layer else mixColor(fill, theme.onSurface, 0.12f), radius))
            addState(intArrayOf(), shape(fill, radius))
        }
        view.isFocusable = true
        view.setOnClickListener {
            if (haptics) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            action()
        }
    }

    private fun label(value: CharSequence, size: Int, color: Int, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size * font
            setTextColor(color)
            if (bold) typeface = dialogMedium
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
        }

    private val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = object : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val capped = MeasureSpec.makeMeasureSpec(maxBodyHeight, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, capped)
        }
    }
    private val messageView = label("", LayoutMetrics.bodyText, theme.onSurfaceVariant).apply {
        setPadding(dp(14), dp(8), dp(14), dp(10))
    }
    private val titleView = label("", 17, theme.onSurface, true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(16), dp(14), dp(16), dp(11))
    }
    private val dividerView = View(context).apply { setBackgroundColor(theme.outlineVariant) }
    private val buttonBar = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val hintView = label("", LayoutMetrics.minText, theme.onSurfaceVariant).apply {
        setPadding(dp(16), dp(6), dp(16), dp(10))
    }
    private val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    init {
        window?.requestFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.attributes = window?.attributes?.apply {
            gravity = Gravity.CENTER
            dimAmount = 0.64f
            flags = flags or WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            if (animationScale > 0f) windowAnimations = R.style.Md3DialogAnimation
        }
        if (Preferences(context)[Options.secure]) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        messageView.visibility = View.GONE
        root.background = shape(theme.surfaceContainerHigh, theme.radiusExtraLarge, theme.outlineVariant)
        if (title.isNullOrEmpty()) {
            titleView.visibility = View.GONE
            dividerView.visibility = View.GONE
        } else {
            titleView.text = title
        }
        root.addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        root.addView(dividerView, LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))

        body.addView(messageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        scroll.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        root.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        if (buttons.isNotEmpty()) {
            buttonBar.addView(View(context).apply { setBackgroundColor(theme.outlineVariant) },
                LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))
            buildButtons()
            root.addView(buttonBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        if (!hint.isNullOrEmpty()) {
            hintView.text = hint
            root.addView(hintView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        setContentView(root)
        setCanceledOnTouchOutside(true)
        val metrics = displayMetrics()
        val side = if (round) (metrics.widthPixels * 0.13f).roundToInt() else dp(14)
        val width = (metrics.widthPixels - side * 2).coerceAtLeast(dp(150))
        maxPanelHeight = (metrics.heightPixels * (if (round) 0.72f else 0.84f)).roundToInt()
        maxBodyHeight = (maxPanelHeight * 0.62f).roundToInt().coerceAtLeast(dp(60))
        window?.setLayout(width, LayoutParams.WRAP_CONTENT)
    }

    // Display.getMetrics is deprecated since API 30; WindowMetrics is only correct
    // from API 30+, so keep the original display metrics on older watches.
    @Suppress("DEPRECATION")
    private fun displayMetrics(): android.util.DisplayMetrics {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = android.util.DisplayMetrics()
        wm.defaultDisplay.getMetrics(metrics)
        return metrics
    }

    private fun buildButtons() {
        buttonViews.clear()
        val row = dialogButtonRows(buttons.size)
        if (row == 1) {
            val bar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            bar.addView(newButton(buttons[0]), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            bar.addView(View(context).apply { setBackgroundColor(theme.outlineVariant) },
                LayoutParams(dp(1), LayoutParams.MATCH_PARENT))
            bar.addView(newButton(buttons[1]), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            buttonBar.addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        } else {
            buttons.forEachIndexed { index, spec ->
                if (index > 0) buttonBar.addView(View(context).apply { setBackgroundColor(theme.outlineVariant) },
                    LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))
                buttonBar.addView(newButton(spec), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }
    }

    private fun newButton(spec: WristButton): TextView {
        val fill = if (spec.primary) theme.primary else Color.TRANSPARENT
        val color = when {
            spec.primary -> theme.onPrimary
            spec.danger -> theme.error
            else -> theme.onSurface
        }
        return label(spec.label, LayoutMetrics.titleText, color, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            tap(this, fill, 40) { spec.onClick() }
            buttonViews.add(this)
        }
    }

    /** 更新正文；确认过程里可反复调用（如提交中、失败原因）。 */
    fun message(value: CharSequence) {
        messageView.text = value
        messageView.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
    }

    /** 追加一条列表动作；先关闭再回调，避免回调里再弹确认框时两个弹窗叠加。 */
    fun item(text: String, selected: Boolean = false, danger: Boolean = false, onClick: () -> Unit): TextView {
        val color = when {
            danger -> theme.error
            selected -> theme.tertiary
            else -> theme.onSurface
        }
        return label(text, LayoutMetrics.bodyText, color, selected).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(16), dp(8), dp(16), dp(8))
            minimumHeight = dp(48)
            tap(this, Color.TRANSPARENT, theme.radiusMedium) {
                dismiss()
                onClick()
            }
            itemViews.add(this)
        }.also { body.addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
    }

    private val itemViews = mutableListOf<TextView>()

    fun button(index: Int): TextView = buttonViews[index]

    fun setButtonLabel(index: Int, value: String) {
        buttonViews[index].text = value
    }

    fun setButtonEnabled(index: Int, enabled: Boolean) {
        buttonViews[index].isEnabled = enabled
        buttonViews[index].alpha = if (enabled) 1f else 0.45f
    }

    override fun setCancelable(flag: Boolean) {
        super.setCancelable(flag)
        hintView.visibility = if (flag && !hint.isNullOrEmpty()) View.VISIBLE else View.GONE
    }

    override fun show() {
        super.show()
        // 按窗口预算收一次正文高度，保证标题与底部按钮始终留在表盘内。
        root.post {
            val reserved = titleView.measuredHeight + dividerView.measuredHeight +
                buttonBar.measuredHeight + hintView.measuredHeight
            maxBodyHeight = (maxPanelHeight - reserved).coerceAtLeast(dp(60))
            scroll.requestLayout()
        }
        scroll.scrollTo(0, 0)
        // M3 Expressive: alpha fades with an effect curve, spatial scale/offset uses a spring.
        val duration = Md3Motion.duration(Md3Motion.MEDIUM1, animationScale)
        if (duration > 0L) {
            ObjectAnimator.ofFloat(root, "alpha", 0f, 1f).apply {
                this.duration = duration
                interpolator = Md3Motion.enter
                start()
            }
            root.scaleX = 0.9f
            root.scaleY = 0.9f
            root.translationY = dp(8).toFloat()
            root.animate().scaleX(1f).scaleY(1f).translationY(0f)
                .setDuration(duration).setInterpolator(Md3Motion.spring).start()
            // Scrim fades in with the effect curve, matching Material dialogs.
            val attrs = window?.attributes
            if (attrs != null) {
                val target = attrs.dimAmount
                attrs.dimAmount = 0f
                window?.attributes = attrs
                ValueAnimator.ofFloat(0f, target).apply {
                    this.duration = Md3Motion.duration(Md3Motion.SHORT3, animationScale)
                    interpolator = Md3Motion.enter
                    addUpdateListener {
                        val current = window?.attributes ?: return@addUpdateListener
                        current.dimAmount = it.animatedValue as Float
                        window?.attributes = current
                    }
                    start()
                }
            }
        }
    }

    companion object {
        /** 按钮排布：恰好两个并排，其余纵向整行堆叠，零个隐藏按钮区。 */
        internal fun dialogButtonRows(count: Int): Int = if (count == 2) 1 else count

        /** 菜单型：一串点按即执行的条目，无按钮行，点空白处取消。 */
        internal fun menu(context: Context, title: String, items: List<String>,
                          danger: Set<Int> = emptySet(), onPick: (Int) -> Unit): WristDialog {
            val dialog = WristDialog(context, title)
            items.forEachIndexed { index, text ->
                dialog.item(text, danger = index in danger) { onPick(index) }
            }
            return dialog
        }

        /** 确认型：固定底栏双按钮，点确认先关闭再执行回调。 */
        internal fun confirm(context: Context, title: String, message: CharSequence,
                             confirmLabel: String, cancelLabel: String,
                             onConfirm: () -> Unit): WristDialog {
            lateinit var dialog: WristDialog
            dialog = WristDialog(context, title, listOf(
                WristButton(cancelLabel) { dialog.dismiss() },
                WristButton(confirmLabel, primary = true) { dialog.dismiss(); onConfirm() }
            ))
            dialog.message(message)
            return dialog
        }
    }
}
