package dev.wristgit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** MD3 primary tabs: one sliding rounded indicator and color-interpolated labels. */
internal class TabStrip(context: Context) : LinearLayout(context) {
    private val indicator = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = RectF()
    private var activeColor = 0
    private var inactiveColor = 0
    private val painted = HashMap<TextView, Int>()
    var labels = emptyList<String>()
        private set
    var index = 0
        private set
    var position = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    fun bind(names: List<String>, current: Int, indicatorColor: Int, active: Int, inactive: Int) {
        labels = names
        index = current
        position = current.toFloat()
        activeColor = active
        inactiveColor = inactive
        indicator.color = indicatorColor
        painted.clear()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (childCount == 0) return
        val first = getChildAt(0)
        val last = getChildAt(childCount - 1)
        val step = (last.right - first.left).toFloat() / childCount
        val unit = resources.displayMetrics.density
        val center = first.left + (position + 0.5f) * step
        val barWidth = (step - 7f * unit).coerceAtLeast(0f)
        val barHeight = first.height.toFloat() - 7f * unit
        bar.set(center - barWidth / 2f, first.bottom - barHeight - 3.5f * unit,
            center + barWidth / 2f, first.bottom - 3.5f * unit)
        canvas.drawRoundRect(bar, barHeight / 2f, barHeight / 2f, indicator)
        for (i in 0 until childCount) {
            val item = getChildAt(i) as TextView
            val amount = (1f - kotlin.math.abs(i - position)).coerceIn(0f, 1f)
            val color = mixColor(inactiveColor, activeColor, amount)
            if (painted[item] != color) {
                painted[item] = color
                item.setTextColor(color)
            }
        }
        super.dispatchDraw(canvas)
    }
}
