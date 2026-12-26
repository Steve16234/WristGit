package dev.wristgit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import kotlin.math.roundToInt

private val pink = 0xffff6699.toInt()
private val blush = 0xffffb3ca.toInt()
private val ink = 0xff260912.toInt()
private val white = 0xfff6edf1.toInt()
private val muted = 0xffc0b5bb.toInt()
private val surface = 0xff262626.toInt()
private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

internal class TerminalPage(context: Context) : ScrollView(context) {
    val round = Build.VERSION.SDK_INT >= 23 && resources.configuration.isScreenRound
    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()

    init {
        isVerticalScrollBarEnabled = !round
        overScrollMode = OVER_SCROLL_NEVER
        descendantFocusability = FOCUS_BEFORE_DESCENDANTS
        isFocusableInTouchMode = true
        addView(rows)
        if (round) {
            rows.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateCurve() }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val side = if (round) w / 11 else dp(6)
        rows.setPadding(side, if (round) w / 8 else dp(2), side, if (round) w / 5 else dp(10))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (round) updateCurve()
    }

    private fun updateCurve() {
        if (height == 0) return
        val center = scrollY + height / 2f
        for (i in 0 until rows.childCount) {
            val row = rows.getChildAt(i)
            val scale = rowScale(row.top, row.bottom, center, height)
            row.scaleX = scale
            row.scaleY = scale
            row.alpha = (2 * scale - 1).coerceIn(.45f, 1f)
        }
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && event.action == MotionEvent.ACTION_SCROLL &&
            event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)
        ) {
            scrollBy(0, (-event.getAxisValue(MotionEvent.AXIS_SCROLL) * dp(42)).roundToInt())
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    private fun shape(color: Int, radius: Int = 18) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun View.tap(fill: Int, radius: Int, action: () -> Unit) {
        background = RippleDrawable(ColorStateList.valueOf(0x44ffb3ca), shape(fill, radius), null)
        isFocusable = true
        setOnClickListener { action() }
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) typeface = medium
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
        }

    private fun append(view: View, gap: Int = 5) {
        rows.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(gap)
        })
    }

    fun header(title: String, back: (() -> Unit)? = null) {
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            val inset = if (round) dp(13) else dp(4)
            setPadding(inset, 0, inset, 0)
            minimumHeight = dp(32)
            if (back != null) tap(Color.TRANSPARENT, 18, back)
        }
        val label = text(if (back == null) title else "‹  $title", 14, white, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, 0, dp(4), 0)
        }
        bar.addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(TextClock(context).apply {
            format12Hour = "h:mm"
            format24Hour = "HH:mm"
            textSize = 12f
            typeface = medium
            setTextColor(blush)
        })
        append(bar, 0)
    }

    fun tabs(labels: List<String>, current: Int, select: (Int) -> Unit) {
        val track = LinearLayout(context).apply {
            background = shape(0xff1d1b1c.toInt(), 40).apply { setStroke(dp(1), 0x33ebe0e2) }
            val pad = dp(3)
            setPadding(pad, pad, pad, pad)
        }
        labels.forEachIndexed { index, name ->
            val active = index == current
            val item = text(name, 12, if (active) ink else muted, active).apply {
                gravity = Gravity.CENTER
                isSelected = active
                tap(Color.TRANSPARENT, 40) { select(index) }
                if (active) {
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TL_BR, intArrayOf(pink, blush)
                    ).apply { cornerRadius = dp(40).toFloat() }
                }
            }
            track.addView(item, LayoutParams(0, dp(34), 1f))
        }
        append(track, 1)
    }

    fun section(title: String) {
        append(text(title, 12, blush, true).apply { setPadding(dp(10), dp(4), 0, 0) })
    }

    fun message(value: String, size: Int = 13, highlight: Boolean = false) {
        append(text(value, size, if (highlight) white else muted, highlight).apply {
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(5), dp(3), dp(5))
        })
    }

    fun code(value: String) {
        append(text(value, 21, blush, true).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.MONOSPACE
            background = shape(0xff381d28.toInt())
            setPadding(0, dp(9), 0, dp(9))
        })
    }

    fun loading(title: String): View {
        val line = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(58)
            addView(ProgressBar(context).apply {
                indeterminateTintList = ColorStateList.valueOf(pink)
            }, LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(7) })
            addView(text(title, 12, muted))
        }
        append(line)
        return line
    }

    fun removeStatus(status: View) = rows.removeView(status)

    fun input(field: EditText) {
        field.apply {
            background = shape(0xff201c1e.toInt(), 24).apply { setStroke(dp(1), 0x77ffb3ca) }
            setPadding(dp(14), dp(8), dp(14), dp(8))
            minimumHeight = dp(44)
            setTextColor(white)
            setHintTextColor(muted)
        }
        append(field, 8)
    }

    fun button(title: String, primary: Boolean = false, action: () -> Unit) {
        append(text(title, 14, if (primary) ink else blush, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            tap(if (primary) pink else 0xff36232b.toInt(), 40, action)
        })
    }

    fun card(
        title: String, caption: String = "", meta: String = "",
        icon: Int? = null, action: (() -> Unit)? = null
    ) {
        val card = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(46)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            if (action == null) background = shape(surface) else tap(surface, 18, action)
        }
        if (icon != null) {
            card.addView(android.widget.ImageView(context).apply {
                setImageResource(icon)
            }, LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(9) })
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 14, white, true).apply {
                if (action != null) {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
            })
            if (caption.isNotBlank()) addView(text(caption, 12, muted).apply {
                setPadding(0, dp(4), 0, 0)
                if (action != null) {
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                }
            })
            if (meta.isNotBlank()) addView(text(meta, 11, blush, true).apply {
                setPadding(0, dp(6), 0, 0)
            })
        }
        card.addView(body, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        append(card)
    }
}
