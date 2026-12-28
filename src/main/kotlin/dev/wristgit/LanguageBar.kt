package dev.wristgit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.roundToInt

/** A rounded horizontal bar whose colored segments show language proportions. */
internal class LanguageBar(
    context: Context,
    private val colors: List<Int>,
    private val weights: List<Float>
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val bounds = RectF()
    private val barHeight = (7 * resources.displayMetrics.density).roundToInt()

    init {
        minimumHeight = barHeight
        // Render in software so rounded Path clipping works on older devices too.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), barHeight)
    }

    override fun onDraw(canvas: Canvas) {
        val width = width.toFloat()
        val height = height.toFloat()
        val total = weights.sum()
        if (width <= 0f || height <= 0f || total <= 0f || colors.size != weights.size) return
        bounds.set(0f, 0f, width, height)
        clip.reset()
        // clipPath is hardware supported from API 18, above the app's minSdk.
        clip.addRoundRect(bounds, height / 2f, height / 2f, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        var x = 0f
        for (index in colors.indices) {
            val next = if (index == colors.lastIndex) width else x + width * weights[index] / total
            paint.color = colors[index]
            canvas.drawRect(x, 0f, next, height, paint)
            x = next
        }
        canvas.restore()
    }
}
