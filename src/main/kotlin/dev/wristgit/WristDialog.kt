package dev.wristgit

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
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
 * 自绘对话框，参考哔哩终端的「终端列表」弹窗：圆角描边面板、顶部标题与分割线、
 * 可滚动正文、固定底栏按钮、底部「点空白处取消」提示；小表盘上按窗口预算封顶高度。
 * 配色、字号、圆角与触感全部取自当前 WristGit 主题，不使用系统 AlertDialog 外观。
 */
internal class WristDialog(
    context: Context,
    title: String? = null,
    private val buttons: List<WristButton> = emptyList(),
    private val hint: String? = str(R.string.dialog_dismiss_hint)
) : Dialog(context) {
    private val prefs = Preferences(context)
    private val day = prefs[Options.palette] == Palette.GITHUB_LIGHT
    private val accent = prefs[Options.palette].accent
    private val light = prefs[Options.palette].light
    private val ink = if (day) Color.WHITE else 0xff07150b.toInt()
    private val primaryText = if (day) 0xff1f2328.toInt() else 0xffe6edf3.toInt()
    private val muted = if (day) 0xff59636e.toInt() else 0xffa0acb8.toInt()
    private val panel = if (day) Color.WHITE else 0xff1c2128.toInt()
    private val divider = if (day) 0xffe1e7ed.toInt() else 0xff30363d.toInt()
    private val outline = (primaryText and 0xffffff) or 0x52000000
    private val dangerColor = if (day) 0xffcf222e.toInt() else 0xfff85149.toInt()
    private val font = prefs[Options.font] / 100f
    private val haptics = prefs[Options.haptics]
    val round = Build.VERSION.SDK_INT >= 23 && context.resources.configuration.isScreenRound
    private val buttonViews = mutableListOf<TextView>()
    private val itemViews = mutableListOf<TextView>()
    private var maxBodyHeight = Int.MAX_VALUE
    private var maxPanelHeight = Int.MAX_VALUE

    private fun dp(n: Int) = (n * context.resources.displayMetrics.density).roundToInt()

    private fun shape(color: Int, radius: Int = 20, stroke: Int? = null) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(if (day) minOf(radius, 14) else radius).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun tap(view: View, fill: Int, radius: Int, action: () -> Unit) {
        view.background = if (Build.VERSION.SDK_INT >= 21) {
            RippleDrawable(ColorStateList.valueOf((light and 0xffffff) or 0x44000000), shape(fill, radius), null)
        } else shape(fill, radius)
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
    private val messageView = label("", 13, primaryText).apply {
        setPadding(dp(12), dp(6), dp(12), dp(9))
        isVerticalScrollBarEnabled = false
    }
    private val titleView = label("", 14, primaryText, true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(14), dp(12), dp(14), dp(10))
    }
    private val dividerView = View(context)
    private val buttonBar = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val hintView = label("", 11, muted).apply {
        setPadding(dp(14), dp(5), dp(14), dp(9))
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
        }
        if (prefs[Options.secure]) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        messageView.visibility = View.GONE
        root.background = shape(panel, 22, outline)
        root.setPadding(0, 0, 0, 0)
        dividerView.setBackgroundColor(divider)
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
            buttonBar.addView(View(context).apply { setBackgroundColor(divider) },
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
        val display = (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        display.getMetrics(metrics)
        val side = if (round) (metrics.widthPixels * 0.13f).roundToInt() else dp(14)
        val width = (metrics.widthPixels - side * 2).coerceAtLeast(dp(150))
        maxPanelHeight = (metrics.heightPixels * (if (round) 0.72f else 0.84f)).roundToInt()
        maxBodyHeight = (maxPanelHeight * 0.62f).roundToInt().coerceAtLeast(dp(60))
        window?.setLayout(width, LayoutParams.WRAP_CONTENT)
    }

    private fun buildButtons() {
        buttonViews.clear()
        val row = dialogButtonRows(buttons.size)
        if (row == 1) {
            val bar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            bar.addView(newButton(buttons[0]), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            bar.addView(View(context).apply { setBackgroundColor(divider) },
                LayoutParams(dp(1), LayoutParams.MATCH_PARENT))
            bar.addView(newButton(buttons[1]), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            buttonBar.addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        } else {
            buttons.forEachIndexed { index, spec ->
                if (index > 0) buttonBar.addView(View(context).apply { setBackgroundColor(divider) },
                    LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))
                buttonBar.addView(newButton(spec), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }
    }

    private fun newButton(spec: WristButton): TextView {
        val fill = when {
            spec.primary -> accent
            spec.danger -> dangerColor
            else -> Color.TRANSPARENT
        }
        val color = when {
            spec.primary -> ink
            spec.danger -> Color.WHITE
            else -> if (day) primaryText else light
        }
        return label(spec.label, 13, color, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            tap(this, fill, 18) { spec.onClick() }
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
            danger -> dangerColor
            selected -> light
            else -> primaryText
        }
        return label(text, 13, color, selected).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14), dp(7), dp(14), dp(7))
            minimumHeight = dp(44)
            tap(this, Color.TRANSPARENT, 14) {
                dismiss()
                onClick()
            }
            itemViews.add(this)
        }.also { body.addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
    }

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

        /** 确认型：固定底栏双按钮，点确认执行回调，由调用方决定是否关闭。 */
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
