package dev.wristgit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** One continuous indicator, including when two labels are partly covered. */
internal class TabStrip(context: Context) : LinearLayout(context) {
    private val pill = GradientDrawable()
    private val bounds = RectF()
    private val underlineBar = RectF()
    private val clip = Path()
    private val selectedPaint = Paint()
    private var ink = 0
    private var underline = false
    private val indicator = Paint(Paint.ANTI_ALIAS_FLAG)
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

    fun bind(names: List<String>, current: Int, accent: Int, light: Int, foreground: Int, day: Boolean) {
        labels = names
        index = current
        position = current.toFloat()
        ink = foreground
        underline = day
        indicator.color = light
        pill.orientation = GradientDrawable.Orientation.TL_BR
        pill.colors = intArrayOf(accent, light)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (childCount == 0) return
        val left = getChildAt(0)
        val right = getChildAt(childCount - 1)
        val step = (right.right - left.left).toFloat() / childCount
        val x = left.left + position * step
        val radius = if (underline) 6f * resources.displayMetrics.density else left.height / 2f
        bounds.set(x, left.top.toFloat(), x + step, left.bottom.toFloat())
        pill.cornerRadius = radius
        pill.setBounds(x.roundToInt(), left.top, bounds.right.roundToInt(), left.bottom)
        if (underline) {
            indicator.color = 0xffeaeef2.toInt()
            canvas.drawRoundRect(bounds, radius, radius, indicator)
            indicator.color = 0xff0969da.toInt()
            val unit = resources.displayMetrics.density
            underlineBar.set(x + step * .18f, bounds.bottom - 2 * unit, x + step * .82f, bounds.bottom)
            canvas.drawRoundRect(underlineBar, unit, unit, indicator)
        } else pill.draw(canvas)

        // Clip the high-contrast text to the pill instead of changing colors at halfway.
        clip.rewind()
        clip.addRoundRect(bounds, radius, radius, Path.Direction.CW)
        val save = canvas.save()
        canvas.clipPath(clip)
        for (i in 0 until childCount) {
            val item = getChildAt(i) as TextView
            if (item.right <= bounds.left || item.left >= bounds.right) continue
            selectedPaint.set(item.paint)
            selectedPaint.color = ink
            selectedPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(labels[i], item.left + item.width / 2f,
                (item.top + item.baseline).toFloat(), selectedPaint)
        }
        canvas.restoreToCount(save)
    }
}
