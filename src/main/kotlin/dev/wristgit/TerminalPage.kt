package dev.wristgit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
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
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

internal class TerminalPage(context: Context) : LinearLayout(context) {
    private val prefs = Preferences(context)
    private val theme = md3Theme(context)
    private val day = theme.day
    private val selectedFill = theme.secondaryContainer
    private val selectedInk = theme.onSecondaryContainer
    private val font = theme.font
    private val compact = theme.compact
    private val clock = prefs[Options.clock]
    private val rotaryStep = prefs[Options.rotary]
    private val animationScale = prefs[Options.animation] / 100f
    private val haptics = theme.haptics
    val round = theme.round
    private val curve = round && prefs[Options.curve]
    val navigation = LinearLayout(context).apply { orientation = VERTICAL }
    private var footerView: View? = null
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
        body.setBackgroundColor(theme.surface)
        navigation.setBackgroundColor(theme.surfaceContainer)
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
        navigation.setPadding(side, if (round) w / 9 else dp(3), side, dp(3))
        rows.setPadding(side, 0, side, if (round) w / 5 else dp(14))
        footerView?.setPadding(side, dp(2), side, dp(2))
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
            row.alpha = (2 * scale - 1).coerceIn(LayoutMetrics.curveAlphaFloor, 1f)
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

    private fun shape(color: Int, radius: Int = theme.radiusLarge, stroke: Int? = theme.outlineVariant) =
        theme.shape(context, color, radius, stroke)

    // Clicks are handled by OnClickListener (which calls performClick);
    // the touch listener only animates the MD3 pressed state.
    @Suppress("ClickableViewAccessibility")
    private fun View.tap(fill: Int, radius: Int, action: () -> Unit) {
        // RippleDrawable needs API 21; Android 4.4 keeps the plain rounded shape.
        val layer = Md3Motion.stateLayer(theme.onSurface)
        background = if (Build.VERSION.SDK_INT >= 21) {
            RippleDrawable(ColorStateList.valueOf(layer), shape(fill, radius, null), null)
        } else StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed),
                shape(if (fill == Color.TRANSPARENT) layer else mixColor(fill, theme.onSurface, 0.12f), radius, null))
            addState(intArrayOf(), shape(fill, radius, null))
        }
        isFocusable = true
        // 方向键/表冠聚焦时显示主色描边，让用户看清当前落点；API 19 无 RippleDrawable 时跳过。
        if (Build.VERSION.SDK_INT >= 21) {
            setOnFocusChangeListener { v, focused ->
                val layer = (v.background as? RippleDrawable)?.getDrawable(0) ?: v.background
                (layer as? GradientDrawable)?.setStroke(
                    dp(if (focused) 3 else 0), if (focused) theme.primary else Color.TRANSPARENT)
            }
        }
        // M3 tactile press: shrink on touch, spring back on release. Skip rows
        // when curve mode already owns their scale/alpha.
        if (!curve && animationScale > 0f && !inRows()) {
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.96f).scaleY(0.96f)
                        .setDuration(Md3Motion.duration(Md3Motion.SHORT3, animationScale))
                        .setInterpolator(Md3Motion.exit).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate()
                        .scaleX(1f).scaleY(1f)
                        .setDuration(Md3Motion.duration(Md3Motion.MEDIUM1, animationScale))
                        .setInterpolator(Md3Motion.spring).start()
                }
                false
            }
        }
        setOnClickListener {
            if (haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            action()
        }
    }

    private fun View.inRows(): Boolean {
        var ancestor = parent
        while (ancestor != null) {
            if (ancestor === rows) return true
            ancestor = ancestor.parent
        }
        return false
    }

    // Resources.getDrawable(int) and setColorFilter are deprecated since API 21/29;
    // they remain the API 19 path while newer systems use the non-deprecated equivalents.
    @Suppress("DEPRECATION")
    private fun tintedIcon(resId: Int, tint: Int) = (if (Build.VERSION.SDK_INT >= 21)
        context.getDrawable(resId) else context.resources.getDrawable(resId))!!.mutate().apply {
        if (Build.VERSION.SDK_INT >= 21) setTint(tint)
        else setColorFilter(tint, android.graphics.PorterDuff.Mode.SRC_IN)
        setBounds(0, 0, dp(20), dp(20))
    }

    @Suppress("DEPRECATION")
    private fun tintProgress(bar: ProgressBar) {
        if (Build.VERSION.SDK_INT >= 21) {
            bar.indeterminateTintList = ColorStateList.valueOf(theme.primary)
        } else {
            bar.indeterminateDrawable?.setColorFilter(theme.primary, android.graphics.PorterDuff.Mode.SRC_IN)
        }
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = maxOf(size, LayoutMetrics.minText) * font
            setTextColor(color)
            if (bold) typeface = medium
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
        }

    fun append(view: View, gap: Int = LayoutMetrics.rowGap) {
        rows.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(gap)
        })
    }

    // Recheck the actual label widths when the screen, system font or app text size changes.
    private fun pair(left: TextView, right: TextView): View {
        val gap = dp(if (compact) 4 else 6)
        return object : LinearLayout(context) {
            private var paired: Boolean? = null

            init {
                addView(left)
                addView(right)
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val required = maxOf(dp(70), left.paint.measureText(left.text.toString()).roundToInt() + dp(12),
                    right.paint.measureText(right.text.toString()).roundToInt() + dp(12))
                val sideBySide = fitsPair(MeasureSpec.getSize(widthMeasureSpec), gap, required)
                if (paired != sideBySide) {
                    paired = sideBySide
                    orientation = if (sideBySide) HORIZONTAL else VERTICAL
                    for (i in 0..1) {
                        getChildAt(i).layoutParams = if (sideBySide) {
                            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { if (i == 1) marginStart = gap }
                        } else LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            if (i == 1) topMargin = gap
                        }
                    }
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
    }

    /** 两个操作上下堆叠，主操作置顶；小表盘不再并排挤在一起导致误触。 */
    private fun actionsRow(first: String, second: String, emphasize: Boolean, top: Boolean,
                           primary: () -> Unit, secondary: () -> Unit): View {
        val container = LinearLayout(context).apply { orientation = VERTICAL }
        fun item(label: String, main: Boolean, run: () -> Unit) =
            text(label, LayoutMetrics.titleText, if (main) theme.onPrimary else theme.onSecondaryContainer, true).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(52)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                tap(if (main) theme.primary else theme.secondaryContainer, 40, run)
            }
        container.addView(item(first, emphasize || !day, primary))
        container.addView(item(second, false, secondary),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(LayoutMetrics.rowGap)
            })
        if (top) rows.addView(container, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        else append(container)
        return container
    }

    fun actions(first: String, second: String, emphasize: Boolean = true, primary: () -> Unit, secondary: () -> Unit): View =
        actionsRow(first, second, emphasize, false, primary, secondary)

    /** Same two-button row as [actions], inserted above the existing body (under a banner added later). */
    fun topActions(first: String, second: String, emphasize: Boolean = true, primary: () -> Unit, secondary: () -> Unit): View =
        actionsRow(first, second, emphasize, true, primary, secondary)

    fun shortcuts(group: String, vararg entries: Shortcut) {
        val storage = context.getSharedPreferences("shortcuts", Context.MODE_PRIVATE)
        val byId = entries.associateBy { it.id }
        val start = rows.childCount
        val gap = if (compact) LayoutMetrics.rowGapCompact else LayoutMetrics.rowGap
        var pins = storage.getString(group, "").orEmpty().split(',').filter { it in byId }.distinct().take(2)
        var count = 0
        fun refresh() {
            if (count > 0) rows.removeViews(start, count)
            count = 0
            fun tile(item: Shortcut, highlighted: Boolean): TextView {
                val pinned = item.id in pins
                val iconTint = if (highlighted) theme.onPrimaryContainer else theme.onSurfaceVariant
                val icon = tintedIcon(item.icon, iconTint)
                return text(item.label, LayoutMetrics.bodyText, if (highlighted) theme.onPrimaryContainer else theme.onSurface, true).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(6), dp(8), dp(6), dp(8))
                    minimumHeight = dp(if (compact) LayoutMetrics.tileHeightCompact else LayoutMetrics.tileHeight)
                    setCompoundDrawables(null, icon, null, null)
                    compoundDrawablePadding = dp(3)
                    contentDescription = item.label + if (pinned) str(R.string.s_0724) else str(R.string.s_0725)
                    tap(if (highlighted) theme.primaryContainer else theme.surfaceContainerLowest, theme.radiusLarge, item.action)
                    setOnLongClickListener {
                        pins = togglePin(pins, item.id)
                        storage.edit().putString(group, pins.joinToString(",")).apply()
                        android.widget.Toast.makeText(context,
                            if (pinned) str(R.string.s_0726) else str(R.string.s_0727) + item.label,
                            android.widget.Toast.LENGTH_SHORT).show()
                        post {
                            refresh()
                            body.smoothScrollTo(0, rows.getChildAt(start).top)
                        }
                        true
                    }
                }
            }
            val order = shortcutOrder(byId.keys.toList(), pins)
            order.chunked(2).forEach { ids ->
                val tiles = ids.map { id -> tile(byId.getValue(id), id in pins || (!day && pins.isEmpty() && id == order.first())) }
                val row = if (tiles.size == 2) pair(tiles[0], tiles[1]) else tiles.first()
                rows.addView(row, start + count, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(gap)
                })
                count++
            }
        }
        refresh()
    }


    fun header(title: String, back: (() -> Unit)? = null) {
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            val inset = if (round) dp(13) else dp(4)
            setPadding(inset, 0, inset, 0)
            minimumHeight = dp(if (round) 32 else LayoutMetrics.tabHeight)
        }
        if (back != null) {
            val arrow = text("‹", 20, theme.onSurface, true).apply {
                gravity = Gravity.CENTER
                minimumWidth = dp(LayoutMetrics.headerBackTap)
                tap(Color.TRANSPARENT, theme.radiusMedium, back)
                contentDescription = str(R.string.s_0728, title)
            }
            bar.addView(arrow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        val label = text(title, 16, theme.onSurface, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(dp(2), 0, dp(4), 0)
            if (back != null) tap(Color.TRANSPARENT, theme.radiusMedium, back)
        }
        bar.addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (clock != "off") bar.addView(TextClock(context).apply {
            format12Hour = if (clock == "24") "HH:mm" else "h:mm"
            format24Hour = if (clock == "12") "h:mm" else "HH:mm"
            textSize = 12f * font.coerceAtMost(1.1f)
            typeface = medium
            setTextColor(theme.onSurfaceVariant)
        })
        navigation.addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun tabs(labels: List<String>, current: Int, select: (Int) -> Unit) {
        val track = TabStrip(context).apply {
            background = shape(theme.surfaceContainerLow, theme.radiusLarge, null)
            val pad = dp(3)
            setPadding(pad, pad, pad, pad)
        }
        labels.forEachIndexed { index, name ->
            val item = text(name, LayoutMetrics.minText + 1, theme.onSurfaceVariant, true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                tap(Color.TRANSPARENT, theme.radiusMedium) {
                    if (index == current) scrollToTop() else select(index)
                }
            }
            track.addView(item, LayoutParams(0, dp(if (round) LayoutMetrics.tabHeightRound else LayoutMetrics.tabHeight), 1f))
        }
        track.bind(labels, current, theme.primary, theme.tertiary, theme.onSurfaceVariant)
        strip = track
        navigation.addView(track, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** MD3 emphasized decelerate scroll back to the top when the active tab is tapped. */
    private fun scrollToTop() {
        if (body.scrollY == 0) return
        val duration = Md3Motion.duration(Md3Motion.MEDIUM1, animationScale)
        if (duration == 0L) {
            body.scrollY = 0
            return
        }
        ValueAnimator.ofInt(body.scrollY, 0).apply {
            interpolator = Md3Motion.enter
            this.duration = duration
            addUpdateListener { body.scrollY = it.animatedValue as Int }
            start()
        }
    }

    fun section(title: String) {
        append(text(title, LayoutMetrics.minText + 1, if (day) theme.onSurfaceVariant else theme.tertiary, true)
            .apply { setPadding(dp(10), dp(6), 0, dp(2)) })
    }

    fun message(value: String, size: Int = LayoutMetrics.bodyText, highlight: Boolean = false): View {
        val line = text(value, size, if (highlight) theme.onSurface else theme.onSurfaceVariant, highlight).apply {
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        append(line)
        return line
    }

    /** A top-of-page notice that stays until the body is rebuilt. */
    fun banner(value: String, label: String = str(R.string.s_0121), action: (() -> Unit)? = null): View {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(10), dp(8))
            background = shape(theme.secondaryContainer, theme.radiusLarge, null)
            if (action != null) tap(theme.secondaryContainer, theme.radiusLarge, action)
        }
        row.addView(text(value, LayoutMetrics.minText + 1, theme.onSecondaryContainer).apply { setPadding(0, 0, dp(6), 0) },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (action != null) row.addView(text(label, LayoutMetrics.minText + 1, theme.tertiary, true))
        rows.addView(row, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(5)
        })
        return row
    }

    /** A read-only legend row for language shares: color dot, name, percentage. */
    fun legend(color: Int, title: String, value: String) {
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), dp(4), dp(11), dp(4))
        }
        row.addView(View(context).apply { background = shape(color, 20, null) },
            LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(8) })
        row.addView(text(title, LayoutMetrics.bodyText, theme.onSurface, true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(text(value, LayoutMetrics.minText + 1, theme.onSurfaceVariant))
        append(row, 2)
    }

    fun resetBody() {
        rows.removeAllViews()
        body.scrollTo(0, 0)
        // M3 Expressive entrance: effect fade, spatial spring; curve mode owns rows itself.
        val fade = Md3Motion.duration(Md3Motion.SHORT3, animationScale)
        val spring = Md3Motion.duration(Md3Motion.MEDIUM1, animationScale)
        if (spring > 0L && !curve) {
            rows.alpha = 0f
            rows.translationY = dp(12).toFloat()
            ObjectAnimator.ofFloat(rows, "alpha", 0f, 1f).apply {
                duration = fade
                interpolator = Md3Motion.enter
                start()
            }
            rows.animate().translationY(0f).setDuration(spring)
                .setInterpolator(Md3Motion.spring).start()
        } else {
            rows.alpha = 1f
            rows.translationY = 0f
        }
    }

    fun document(source: Boolean): TextView {
        val view = text("", 14, theme.onSurface).apply {
            textSize = if (source) (LayoutMetrics.minText + 1).toFloat() * font else prefs[Options.readerSize].toFloat()
            if (source) typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.18f)
            setTextColor(theme.onSurface)
            setLinkTextColor(theme.tertiary)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = shape(theme.surfaceContainerLowest, theme.radiusLarge)
        }
        append(view)
        return view
    }

    /** 以 GitHub unified diff 样式渲染 patch，返回是否因过长被截断。 */
    /**
     * GitHub 风格差异面板。传入 [load] 时，hunk 之间被折叠的代码显示为蓝色“展开 N 行”条，
     * 点击后通过 [load] 取得完整新文件内容并展开；未传则只显示 patch 自带的内容。
     */
    fun diff(patch: String, load: (((List<String>?) -> Unit) -> Unit)? = null): Boolean {
        val base = parseDiff(patch, gaps = load != null)
        val expanded = mutableSetOf<Int>()
        var fileLines: List<String>? = null
        var loading = false
        val view = DiffView(context, theme, base) { row ->
            if (row.kind == DiffKind.MOVE_SOURCE) str(R.string.s_0818, row.movedLines, row.targetLine)
            else str(R.string.s_0819, row.movedLines, row.targetLine)
        }
        if (load != null) {
            val loader = load
            view.onGapClick = click@{ gap ->
                if (gap.gapStart in expanded || loading) return@click
                val cached = fileLines
                if (cached != null) {
                    expanded.add(gap.gapStart)
                    view.setDocument(expandDiff(base, cached, expanded))
                    return@click
                }
                loading = true
                view.setPendingGap(gap.gapStart)
                loader { lines ->
                    loading = false
                    view.setPendingGap(0)
                    if (lines != null) {
                        fileLines = lines
                        expanded.add(gap.gapStart)
                        view.setDocument(expandDiff(base, lines, expanded))
                    } else {
                        Toast.makeText(context, str(R.string.s_0823), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        append(view)
        return base.truncated
    }

    fun reader(value: String, size: Int) {
        append(text(value, size, theme.onSurface).apply {
            textSize = size.toFloat()
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = shape(theme.surfaceContainerLow, theme.radiusLarge, null)
        })
    }

    /** A centered circular avatar; it shows [letter] until a bitmap is set. */
    fun avatar(letter: String, size: Int = 64): ImageView {
        val view = AvatarView(context, letter, theme.primaryContainer, theme.onPrimaryContainer)
        val holder = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            addView(view, LayoutParams(dp(size), dp(size)))
        }
        append(holder, 4)
        return view
    }

    fun code(value: String) {
        append(text(value, 21, theme.onPrimaryContainer, true).apply {
            gravity = Gravity.CENTER
            textSize = 21f
            typeface = Typeface.MONOSPACE
            background = shape(theme.secondaryContainer, theme.radiusLarge, null)
            setPadding(0, dp(10), 0, dp(10))
        })
    }

    fun loading(title: String): View {
        val line = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(62)
            addView(ProgressBar(context).apply { tintProgress(this) },
                LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
            addView(text(title, LayoutMetrics.minText + 1, theme.onSurfaceVariant))
        }
        append(line)
        return line
    }

    fun removeStatus(status: View) = rows.removeView(status)

    /** Pin a toolbar below the scrolling body, above the on-screen keyboard. */
    fun footer(view: View) {
        footerView?.let { removeView(it) }
        footerView = view
        view.setBackgroundColor(theme.surfaceContainer)
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun input(field: EditText) {
        field.apply {
            background = shape(theme.surfaceContainerLowest, theme.radiusMedium, theme.outline).apply {
                if (day) setOnFocusChangeListener { _, focused ->
                    (background as GradientDrawable).setStroke(
                        dp(if (focused) 2 else 1), if (focused) theme.tertiary else theme.outline)
                }
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            minimumHeight = dp(52)
            setTextColor(theme.onSurface)
            setHintTextColor(theme.onSurfaceVariant)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, textSize * font)
        }
        append(field, 8)
    }

    fun button(title: String, primary: Boolean = false, action: () -> Unit): TextView {
        val row = text(title, LayoutMetrics.titleText, if (primary) theme.onPrimary else theme.onSecondaryContainer, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(52)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            tap(if (primary) theme.primary else theme.secondaryContainer, 40, action)
        }
        append(row)
        return row
    }

    /** A compact chip for symbol or tool rows inside page content. */
    fun chip(label: String, description: String, action: () -> Unit): TextView {
        return text(label, LayoutMetrics.minText + 1, theme.onSurface, true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            minimumHeight = dp(LayoutMetrics.chipTap)
            minimumWidth = dp(LayoutMetrics.chipTap)
            setPadding(dp(6), dp(4), dp(6), dp(4))
            contentDescription = description
            tap(theme.surfaceContainerHigh, 17, action)
        }
    }

    fun darkModeSwitch(onChanged: () -> Unit) {
        setting(str(R.string.s_0729), checked = !day) {
            prefs.toggleDarkMode()
            onChanged()
        }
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
        val active = selected == true
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(LayoutMetrics.minTap + 8)
            setPadding(dp(12), dp(10), dp(11), dp(10))
            tap(if (active) selectedFill else theme.surfaceContainerLowest, theme.radiusMedium, action)
            isSelected = active
        }
        if (icon != null || swatch != null) {
            row.addView(ImageView(context).apply {
                if (icon != null) {
                    setImageResource(icon)
                    setColorFilter(if (active) selectedInk else theme.onSurfaceVariant)
                }
                if (swatch != null) background = shape(swatch, 20, null)
            }, LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(9) })
        }
        row.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, LayoutMetrics.titleText, if (active) selectedInk else theme.onSurface, true))
            if (value.isNotEmpty()) addView(text(value, LayoutMetrics.minText + 1, if (active) selectedInk else theme.onSurfaceVariant).apply {
                setPadding(0, dp(3), 0, 0)
            })
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (checked != null) {
            row.contentDescription = title + if (checked) str(R.string.s_0730) else str(R.string.s_0731)
            row.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.isCheckable = true
                    info.isChecked = checked
                }
            }
            row.addView(Switch(context).apply {
                isChecked = checked
                isClickable = false
                isFocusable = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                if (Build.VERSION.SDK_INT >= 23) {
                    thumbTintList = ColorStateList.valueOf(if (checked) theme.primary else theme.outline)
                    trackTintList = ColorStateList.valueOf(if (checked) theme.primaryContainer else theme.outlineVariant)
                }
            })
        } else if (selected != false) {
            row.addView(text(if (selected == true) "✓" else "›", 20,
                if (selected == true) selectedInk else theme.onSurfaceVariant, true).apply {
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        }
        append(row, if (compact) LayoutMetrics.rowGapCompact else LayoutMetrics.rowGap)
    }

    /** GitHub Actions run graph: grouped job cards, status icons, durations and dot connectors. */
    fun jobDiagram(
        graph: RunGraph,
        workflow: String = "",
        event: String = "",
        select: (org.json.JSONObject) -> Unit
    ) {
        val glyph = theme.surfaceContainerLowest
        val panel = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(7), dp(7), dp(7), dp(8))
            background = shape(theme.surfaceContainerLow, theme.radiusExtraLarge)
        }
        if (workflow.isNotBlank()) {
            val head = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(3), dp(1), dp(3), dp(7))
            }
            head.addView(text(workflow, LayoutMetrics.bodyText, theme.onSurface, true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (event.isNotBlank()) head.addView(text(str(R.string.diagram_event, event), LayoutMetrics.minText, theme.onSurfaceVariant).apply {
                setPadding(0, dp(2), 0, 0)
            })
            panel.addView(head, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val groups = jobGroups(graph)
        val laneGap = dp(13)
        val graphView = object : LinearLayout(context) {
            private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = dp(1).coerceAtLeast(1).toFloat()
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = theme.outlineVariant
            }
            private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = theme.onSurfaceVariant
            }
            private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = theme.surfaceContainerLowest
            }
            private val edges = groups.flatMapIndexed { child, group ->
                group.parents.map { parent -> parent to child }
            }

            override fun dispatchDraw(canvas: Canvas) {
                val center = (width - laneGap) / 2f
                fun top(i: Int) = getChildAt(i).top.toFloat()
                fun bottom(i: Int) = getChildAt(i).bottom.toFloat()
                for ((index, edge) in edges.withIndex()) {
                    val (parent, child) = edge
                    if (child == parent + 1) {
                        canvas.drawLine(center, bottom(parent), center, top(child), line)
                    } else {
                        // Non-adjacent dependencies detour down a lane at the right edge.
                        val lane = (width - dp(3) - index % 3 * dp(4)).toFloat()
                        val out = bottom(parent) + dp(4)
                        val into = top(child) - dp(4)
                        canvas.drawLine(center, bottom(parent), center, out, line)
                        canvas.drawLine(center, out, lane, out, line)
                        canvas.drawLine(lane, out, lane, into, line)
                        canvas.drawLine(lane, into, center, into, line)
                        canvas.drawLine(center, into, center, top(child), line)
                    }
                }
                super.dispatchDraw(canvas)
                val marks = mutableSetOf<Pair<Int, Boolean>>()
                for ((parent, child) in edges) {
                    marks.add(parent to true)
                    marks.add(child to false)
                }
                for ((group, outgoing) in marks) {
                    val y = if (outgoing) bottom(group) else top(group)
                    canvas.drawCircle(center, y, dp(5).toFloat(), halo)
                    canvas.drawCircle(center, y, dp(3).toFloat(), dot)
                }
            }
        }.apply { orientation = VERTICAL }
        groups.forEachIndexed { order, group ->
            val card = LinearLayout(context).apply {
                orientation = VERTICAL
                background = shape(theme.surfaceContainerLowest, theme.radiusLarge)
            }
            for (index in group.jobs) {
                val job = graph.nodes[index].job
                val outcome = jobOutcome(job)
                val color = when (outcome) {
                    JobOutcome.SUCCESS -> if (day) 0xff1a7f37.toInt() else 0xff3fb950.toInt()
                    JobOutcome.FAILURE -> theme.error
                    JobOutcome.RUNNING, JobOutcome.WAITING -> if (day) 0xff9a6700.toInt() else 0xffd29922.toInt()
                    else -> theme.onSurfaceVariant
                }
                val duration = jobDuration(job, System.currentTimeMillis())
                val name = job.text("name")
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(LayoutMetrics.minTap)
                    setPadding(dp(9), dp(6), dp(9), dp(6))
                    contentDescription = if (duration.isNotEmpty()) str(R.string.job_desc_duration, name, runState(job), duration)
                        else str(R.string.job_desc_short, name, runState(job))
                    if (Build.VERSION.SDK_INT >= 21) {
                        background = RippleDrawable(
                            ColorStateList.valueOf((theme.primary and 0xffffff) or 0x33000000), null, null
                        )
                    }
                    isFocusable = true
                    setOnClickListener {
                        if (haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        select(job)
                    }
                }
                row.addView(JobStatusView(context, outcome, color, glyph),
                    LayoutParams(dp(17), dp(17)).apply { marginEnd = dp(7) })
                row.addView(text(name, LayoutMetrics.bodyText, theme.onSurface, true).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                if (duration.isNotEmpty()) row.addView(text(duration, LayoutMetrics.minText, theme.onSurfaceVariant).apply {
                    maxLines = 1
                    setPadding(dp(6), 0, 0, 0)
                })
                card.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
            graphView.addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                rightMargin = laneGap
                topMargin = if (order == 0) 0 else dp(14)
            })
        }
        panel.addView(graphView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        append(panel, 0)
    }


    fun card(
        title: String, caption: String = "", meta: String = "",
        icon: Int? = null, owner: String = "", saved: Boolean = false, action: (() -> Unit)? = null
    ) {
        val card = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(LayoutMetrics.minTap + 8)
            val pad = dp(if (compact) 8 else 12)
            setPadding(dp(12), pad, dp(12), pad)
            if (action == null) background = shape(theme.surfaceContainerLowest, theme.radiusLarge)
            else tap(theme.surfaceContainerLowest, theme.radiusLarge, action)
        }
        if (icon != null) {
            card.addView(ImageView(context).apply {
                setImageResource(icon)
                if (icon != R.drawable.ic_watch) {
                    val status = icon == R.drawable.ic_issue || icon == R.drawable.ic_pull
                    setColorFilter(if (day && status && meta.contains(str(R.string.s_0173))) 0xff1a7f37.toInt()
                    else theme.onSurfaceVariant)
                }
            }, LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(9) })
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            if (owner.isNotBlank()) {
                addView(text(if (saved) str(R.string.s_0732, owner) else owner, LayoutMetrics.minText,
                    if (saved) theme.primary else theme.onSurfaceVariant, saved).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, 0, 0, dp(2))
                })
            }
            addView(text(title, LayoutMetrics.titleText, if (day && owner.isNotBlank()) theme.tertiary else theme.onSurface, true).apply {
                if (action != null) {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
            })
            if (caption.isNotBlank()) addView(text(caption, LayoutMetrics.minText + 1, theme.onSurfaceVariant).apply {
                setPadding(0, dp(4), 0, 0)
                if (action != null) {
                    maxLines = if (compact) 1 else 3
                    ellipsize = TextUtils.TruncateAt.END
                }
            })
            if (meta.isNotBlank()) addView(text(meta, LayoutMetrics.minText, theme.onSurfaceVariant).apply {
                setPadding(0, dp(6), 0, 0)
            })
        }
        card.addView(body, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        append(card, if (compact) LayoutMetrics.rowGapCompact else LayoutMetrics.rowGap)
    }
}

/** Draws a circular avatar; without a bitmap it falls back to a letter on a filled circle. */
private class AvatarView(
    context: Context,
    private val letter: String,
    private val fillColor: Int,
    private val inkColor: Int
) : ImageView(context) {
    private val clip = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = medium
        textAlign = Paint.Align.CENTER
        color = inkColor
    }

    init {
        scaleType = ScaleType.CENTER_CROP
    }

    override fun onDraw(canvas: Canvas) {
        val radius = minOf(width, height) / 2f
        val save = canvas.save()
        clip.rewind()
        clip.addCircle(width / 2f, height / 2f, radius, Path.Direction.CW)
        canvas.clipPath(clip)
        if (drawable == null) {
            fill.color = fillColor
            canvas.drawCircle(width / 2f, height / 2f, radius, fill)
            label.textSize = height * 0.42f
            val baseline = height / 2f - (label.descent() + label.ascent()) / 2f
            canvas.drawText(letter.trim().take(1).uppercase().ifEmpty { "?" }, width / 2f, baseline, label)
        } else {
            super.onDraw(canvas)
        }
        canvas.restoreToCount(save)
    }
}

/** Draws GitHub's Actions job status glyphs: check, cross, ring with dot, clock or empty ring. */
private class JobStatusView(
    context: Context,
    private val outcome: JobOutcome,
    private val color: Int,
    private val glyph: Int
) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f
        fill.color = color
        stroke.color = color
        when (outcome) {
            JobOutcome.SUCCESS, JobOutcome.FAILURE, JobOutcome.CANCELLED,
            JobOutcome.SKIPPED, JobOutcome.NEUTRAL -> {
                canvas.drawCircle(cx, cy, r, fill)
                stroke.color = glyph
                stroke.strokeWidth = r * 0.26f
                when (outcome) {
                    JobOutcome.SUCCESS -> {
                        canvas.drawLine(cx - r * 0.44f, cy + r * 0.02f, cx - r * 0.12f, cy + r * 0.34f, stroke)
                        canvas.drawLine(cx - r * 0.12f, cy + r * 0.34f, cx + r * 0.44f, cy - r * 0.30f, stroke)
                    }
                    JobOutcome.FAILURE -> {
                        canvas.drawLine(cx - r * 0.34f, cy - r * 0.34f, cx + r * 0.34f, cy + r * 0.34f, stroke)
                        canvas.drawLine(cx + r * 0.34f, cy - r * 0.34f, cx - r * 0.34f, cy + r * 0.34f, stroke)
                    }
                    JobOutcome.CANCELLED, JobOutcome.NEUTRAL ->
                        canvas.drawLine(cx - r * 0.36f, cy, cx + r * 0.36f, cy, stroke)
                    else -> canvas.drawLine(cx - r * 0.34f, cy + r * 0.34f, cx + r * 0.34f, cy - r * 0.34f, stroke)
                }
            }
            JobOutcome.RUNNING -> {
                stroke.strokeWidth = r * 0.26f
                canvas.drawCircle(cx, cy, r - stroke.strokeWidth / 2f, stroke)
                canvas.drawCircle(cx, cy, r * 0.32f, fill)
            }
            JobOutcome.WAITING -> {
                stroke.strokeWidth = r * 0.22f
                canvas.drawCircle(cx, cy, r - stroke.strokeWidth / 2f, stroke)
                canvas.drawLine(cx, cy, cx, cy - r * 0.42f, stroke)
                canvas.drawLine(cx, cy, cx + r * 0.32f, cy + r * 0.14f, stroke)
            }
            JobOutcome.QUEUED -> {
                stroke.strokeWidth = r * 0.26f
                canvas.drawCircle(cx, cy, r - stroke.strokeWidth / 2f, stroke)
            }
        }
    }
}
