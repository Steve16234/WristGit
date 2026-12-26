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
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.Switch
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import kotlin.math.roundToInt

private val ink = 0xff161116.toInt()
private val white = 0xfff6edf1.toInt()
private val muted = 0xffc0b5bb.toInt()
private val surface = 0xff262626.toInt()
private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

internal class TerminalPage(context: Context) : LinearLayout(context) {
    private val prefs = Preferences(context)
    private val palette = prefs[Options.palette]
    private val accent = palette.accent
    private val light = palette.light
    private val tone = Color.rgb(Color.red(accent) / 5, Color.green(accent) / 5, Color.blue(accent) / 5)
    private val font = prefs[Options.font] / 100f
    private val compact = prefs[Options.compact]
    private val clock = prefs[Options.clock]
    private val rotaryStep = prefs[Options.rotary]
    private val haptics = prefs[Options.haptics]
    val round = Build.VERSION.SDK_INT >= 23 && resources.configuration.isScreenRound
    private val curve = round && prefs[Options.curve]
    val navigation = LinearLayout(context).apply { orientation = VERTICAL }
    // Only the discovery page enables these callbacks. Keep other documents and
    // the horizontal pager's gesture behaviour unchanged.
    var onRefresh: (() -> Unit)? = null
    var onNearEnd: (() -> Unit)? = null
    val body = object : ScrollView(context) {
        private var pullStartX = 0f
        private var pullStartY = 0f
        private var pullAtTop = false

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pullStartX = event.x
                    pullStartY = event.y
                    pullAtTop = onRefresh != null && !canScrollVertically(-1)
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> pullAtTop = false
                MotionEvent.ACTION_UP -> {
                    val refresh = onRefresh
                    val dy = event.y - pullStartY
                    val dx = kotlin.math.abs(event.x - pullStartX)
                    if (pullAtTop && refresh != null && dy >= dp(48) && dy > dx * 1.4f &&
                        !canScrollVertically(-1)) {
                        pullAtTop = false
                        // Cancel the pressed child before refreshing; never open
                        // a repository accidentally at the end of a pull.
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        refresh()
                        return true
                    }
                    pullAtTop = false
                }
            }
            val handled = super.dispatchTouchEvent(event)
            // Even an empty/short list must receive the rest of the pull gesture.
            return handled || onRefresh != null
        }

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            if (curve) updateCurve()
            if (t > oldt && getChildAt(0)?.bottom?.let { it - (t + height) <= dp(32) } == true) {
                onNearEnd?.invoke()
            }
        }
    }
    var strip: TabStrip? = null
        private set

    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()

    init {
        orientation = VERTICAL
        body.isVerticalScrollBarEnabled = !round
        body.overScrollMode = OVER_SCROLL_NEVER
        descendantFocusability = FOCUS_BEFORE_DESCENDANTS
        isFocusableInTouchMode = true
        addView(navigation, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        body.addView(rows)
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        if (curve) {
            rows.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateCurve() }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val side = if (round) w / 11 else dp(6)
        val available = MeasureSpec.getSize(heightMeasureSpec)
        // Leave room for the editor when the on-screen keyboard resizes the window.
        navigation.visibility = if (available < dp(120) && findFocus() is EditText) GONE else VISIBLE
        navigation.setPadding(side, if (round) w / 9 else dp(2), side, dp(2))
        rows.setPadding(side, 0, side, if (round) w / 5 else dp(10))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun updateCurve() {
        if (height == 0) return
        val center = body.scrollY + height / 2f - body.top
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
            body.scrollBy(0, (-event.getAxisValue(MotionEvent.AXIS_SCROLL) * dp(rotaryStep)).roundToInt())
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    private fun shape(color: Int, radius: Int = 18) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun View.tap(fill: Int, radius: Int, action: () -> Unit) {
        background = RippleDrawable(ColorStateList.valueOf((light and 0xffffff) or 0x44000000), shape(fill, radius), null)
        isFocusable = true
        setOnClickListener {
            if (haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            action()
        }
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size * font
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
            minimumHeight = dp(if (round) 28 else 32)
            if (back != null) tap(Color.TRANSPARENT, 18, back)
        }
        val label = text(if (back == null) title else "‹  $title", 14, white, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, 0, dp(4), 0)
        }
        bar.addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (clock != "off") bar.addView(TextClock(context).apply {
            format12Hour = if (clock == "24") "HH:mm" else "h:mm"
            format24Hour = if (clock == "12") "h:mm" else "HH:mm"
            textSize = 12f * font.coerceAtMost(1.1f)
            typeface = medium
            setTextColor(light)
        })
        navigation.addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun tabs(labels: List<String>, current: Int, select: (Int) -> Unit) {
        val track = TabStrip(context).apply {
            background = shape(0xff1d1b1c.toInt(), 40).apply { setStroke(dp(1), 0x33ebe0e2) }
            val pad = dp(3)
            setPadding(pad, pad, pad, pad)
        }
        labels.forEachIndexed { index, name ->
            val item = text(name, 12, muted, true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                isSelected = index == current
                tap(Color.TRANSPARENT, 40) { select(index) }
            }
            track.addView(item, LayoutParams(0, dp(if (round) 30 else 34), 1f))
        }
        track.bind(labels, current, accent, light, ink)
        strip = track
        navigation.addView(track, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun section(title: String) {
        append(text(title, 12, light, true).apply { setPadding(dp(10), dp(4), 0, 0) })
    }

    fun message(value: String, size: Int = 13, highlight: Boolean = false): View {
        val line = text(value, size, if (highlight) white else muted, highlight).apply {
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(5), dp(3), dp(5))
        }
        append(line)
        return line
    }

    fun resetBody() {
        rows.removeAllViews()
        body.scrollTo(0, 0)
    }

    fun document(source: Boolean): TextView {
        val view = text("", 14, white).apply {
            textSize = if (source) (12f * font) else prefs[Options.readerSize].toFloat()
            if (source) typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.14f)
            setTextColor(white)
            setLinkTextColor(light)
            setPadding(dp(9), dp(10), dp(9), dp(10))
            background = shape(0xff171719.toInt(), 14)
        }
        append(view)
        return view
    }

    fun reader(value: String, size: Int) {
        append(text(value, size, white).apply {
            textSize = size.toFloat()
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = shape(surface)
        })
    }

    fun code(value: String) {
        append(text(value, 21, light, true).apply {
            gravity = Gravity.CENTER
            textSize = 21f
            typeface = Typeface.MONOSPACE
            background = shape(tone)
            setPadding(0, dp(9), 0, dp(9))
        })
    }

    fun loading(title: String): View {
        val line = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(58)
            addView(ProgressBar(context).apply {
                indeterminateTintList = ColorStateList.valueOf(accent)
            }, LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(7) })
            addView(text(title, 12, muted))
        }
        append(line)
        return line
    }

    fun removeStatus(status: View) = rows.removeView(status)

    fun input(field: EditText) {
        field.apply {
            background = shape(0xff201c1e.toInt(), 24).apply { setStroke(dp(1), (light and 0xffffff) or 0x77000000) }
            setPadding(dp(14), dp(8), dp(14), dp(8))
            minimumHeight = dp(44)
            setTextColor(white)
            setHintTextColor(muted)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, textSize * font)
        }
        append(field, 8)
    }

    fun button(title: String, primary: Boolean = false, action: () -> Unit): View {
        val row = text(title, 14, if (primary) ink else light, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            tap(if (primary) accent else tone, 40, action)
        }
        append(row)
        return row
    }

    fun setting(
        title: String,
        value: String = "",
        icon: Int? = null,
        checked: Boolean? = null,
        selected: Boolean? = null,
        swatch: Int? = null,
        action: () -> Unit
    ) {
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(46)
            setPadding(dp(11), dp(7), dp(11), dp(7))
            tap(if (selected == true) tone else surface, 18, action)
            isSelected = selected == true
        }
        if (icon != null || swatch != null) {
            row.addView(ImageView(context).apply {
                if (icon != null) {
                    setImageResource(icon)
                    setColorFilter(light)
                }
                if (swatch != null) background = shape(swatch, 20)
            }, LayoutParams(dp(19), dp(19)).apply { marginEnd = dp(8) })
        }
        row.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 14, white, true))
            if (value.isNotEmpty()) addView(text(value, 12, light).apply {
                setPadding(0, dp(3), 0, 0)
            })
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (checked != null) {
            row.contentDescription = title + if (checked) "，开启" else "，关闭"
            row.addView(Switch(context).apply {
                isChecked = checked
                isClickable = false
                isFocusable = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                if (Build.VERSION.SDK_INT >= 23) {
                    thumbTintList = ColorStateList.valueOf(if (checked) accent else muted)
                    trackTintList = ColorStateList.valueOf(if (checked) tone else 0xff555555.toInt())
                }
            })
        } else if (selected != false) {
            row.addView(text(if (selected == true) "✓" else "›", 18, light, true).apply {
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        }
        append(row, if (compact) 3 else 5)
    }

    fun card(
        title: String, caption: String = "", meta: String = "",
        icon: Int? = null, action: (() -> Unit)? = null
    ) {
        val card = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(46)
            val pad = dp(if (compact) 5 else 9)
            setPadding(dp(12), pad, dp(12), pad)
            if (action == null) background = shape(surface) else tap(surface, 18, action)
        }
        if (icon != null) {
            card.addView(ImageView(context).apply {
                setImageResource(icon)
                if (icon != R.drawable.ic_watch) setColorFilter(light)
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
                    maxLines = if (compact) 1 else 3
                    ellipsize = TextUtils.TruncateAt.END
                }
            })
            if (meta.isNotBlank()) addView(text(meta, 11, light, true).apply {
                setPadding(0, dp(6), 0, 0)
            })
        }
        card.addView(body, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        append(card, if (compact) 3 else 5)
    }
}
