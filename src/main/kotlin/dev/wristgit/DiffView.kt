package dev.wristgit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.ceil

/**
 * 自绘的 GitHub 风格 unified diff 面板：顶部新增/删除统计，hunk 头，
 * 旧/新两列行号，+/- 符号，整行绿/红底；整块代码被移动时整行蓝底并标注来源与去向；
 * hunk 之间被折叠的代码显示为蓝色“展开 N 行”条，点一下拉取完整文件并展开。
 * 用单个 View 绘制，避免为几百行 diff 创建几百个子 View。
 */
internal class DiffView(
    context: Context,
    theme: Md3Theme,
    doc: DiffDocument,
    private val noteText: (DiffRow) -> String
) : View(context) {
    private var doc = doc
    private val density = resources.displayMetrics.density
    private val day = theme.day
    private val textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
        LayoutMetrics.minText * theme.font, resources.displayMetrics)

    private val onSurface = theme.onSurface
    private val muted = theme.onSurfaceVariant
    private val addBg = if (day) 0xffdafbe1.toInt() else 0xff12261e.toInt()
    private val delBg = if (day) 0xffffebe9.toInt() else 0xff3c1618.toInt()
    private val addInk = if (day) 0xff116329.toInt() else 0xff3fb950.toInt()
    private val delInk = if (day) 0xff82071e.toInt() else 0xfff85149.toInt()
    // GitHub moved-lines 配色：整块移动用蓝色，区别于新增绿与删除红。
    private val moveBg = if (day) 0xffddf4ff.toInt() else 0xff122a3e.toInt()
    private val moveInk = if (day) 0xff0969da.toInt() else 0xff58a6ff.toInt()
    private val hunkBg = if (day) 0xfff6f8fa.toInt() else 0xff161b22.toInt()
    private val summaryBg = hunkBg

    private val codePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = this@DiffView.textSize
    }
    private val numPaint = TextPaint(codePaint)
    private val signPaint = TextPaint(codePaint)
    private val propPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = this@DiffView.textSize
    }
    private val sumPaint = TextPaint(propPaint)
    private val fill = Paint()
    private val fm = codePaint.fontMetrics
    private val ascentSpan = fm.descent - fm.ascent

    private val addText = "+${doc.added}"
    private val delText = "-${doc.removed}"
    private val movedText = if (doc.movedBlocks > 0) str(R.string.s_0820, doc.movedBlocks) else ""

    private var laidWidth = -1
    private var lines: List<VisualLine> = emptyList()
    private var totalHeight = 0
    private var numWidth = 0
    private var signWidth = 0
    private var codeX = 0f

    /** 点击蓝色展开条时回调（在 UI 线程）。 */
    var onGapClick: (DiffRow) -> Unit = {}
    private var pendingGap = 0
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    private val gapHits = ArrayList<GapHit>()

    init {
        background = theme.shape(context, theme.surfaceContainerLowest, theme.radiusLarge, theme.outlineVariant)
        setPadding(dp(8), dp(6), dp(8), dp(6))
    }

    /** 展开后替换文档并重新排版。 */
    fun setDocument(updated: DiffDocument) {
        doc = updated
        laidWidth = -1
        requestLayout()
        invalidate()
    }

    /** 正在加载的那一段展开条显示“正在展开…”，0 表示无。 */
    fun setPendingGap(gapStart: Int) {
        if (pendingGap == gapStart) return
        pendingGap = gapStart
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                tracking = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (tracking && (abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop)) {
                    tracking = false
                }
            }
            MotionEvent.ACTION_UP -> {
                val tapped = tracking
                tracking = false
                if (tapped && abs(event.x - downX) <= touchSlop && abs(event.y - downY) <= touchSlop) {
                    gapAt(event.y)?.let { gap ->
                        performClick()
                        onGapClick(gap)
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> tracking = false
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun gapAt(y: Float): DiffRow? =
        gapHits.firstOrNull { y >= it.top && y <= it.bottom }?.gap

    private fun dp(value: Int) = ceil(value * density).toInt()
    private fun dpf(value: Int) = value * density

    private fun wrap(text: String, paint: TextPaint, width: Float): List<String> {
        if (text.isEmpty()) return listOf("")
        val chars: CharSequence = text
        val out = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            val count = paint.breakText(chars, start, text.length, true, width, null).toInt()
            val step = if (count <= 0) 1 else count
            out.add(text.substring(start, start + step))
            start += step
        }
        return out
    }

    private fun ensureLayout(viewWidth: Int) {
        if (viewWidth == laidWidth) return
        laidWidth = viewWidth
        val content = (viewWidth - paddingLeft - paddingRight).toFloat().coerceAtLeast(48f * density)
        val lineHeight = ceil(ascentSpan).toInt() + dp(4)
        val summaryHeight = lineHeight + dp(6)

        var maxNo = 1
        for (row in doc.rows) maxNo = maxOf(maxNo, row.oldNo, row.newNo)
        val digits = maxNo.toString().length.coerceIn(2, 5)
        numWidth = ceil(numPaint.measureText("0".repeat(digits))).toInt() + dp(5)
        signWidth = ceil(signPaint.measureText("-")).toInt() + dp(3)
        codeX = (paddingLeft + numWidth * 2 + signWidth).toFloat()
        val codeWidth = (viewWidth - paddingRight - codeX).toFloat().coerceAtLeast(48f * density)

        val out = ArrayList<VisualLine>(doc.rows.size)
        out.add(VisualLine(DiffKind.HUNK, summaryBg, summary = true, height = summaryHeight))
        for (row in doc.rows) {
            when (row.kind) {
                DiffKind.HUNK -> {
                    val segments = wrap(row.text, codePaint, content)
                    segments.forEachIndexed { index, text ->
                        out.add(VisualLine(DiffKind.HUNK, hunkBg, text = text, color = muted,
                            height = lineHeight))
                    }
                }
                DiffKind.MOVE_SOURCE, DiffKind.MOVE_TARGET -> {
                    val segments = wrap(noteText(row), propPaint, content)
                    segments.forEachIndexed { index, text ->
                        out.add(VisualLine(row.kind, moveBg, text = text, color = moveInk,
                            height = lineHeight))
                    }
                }
                DiffKind.GAP -> {
                    out.add(VisualLine(DiffKind.GAP, moveBg, height = maxOf(lineHeight, dp(LayoutMetrics.chipTap)),
                        gap = row))
                }
                else -> {
                    val code = row.text.replace("\t", "    ")
                    val bg = when {
                        row.moved -> moveBg
                        row.kind == DiffKind.ADDED -> addBg
                        row.kind == DiffKind.REMOVED -> delBg
                        else -> 0
                    }
                    val segments = wrap(code, codePaint, codeWidth)
                    segments.forEachIndexed { index, text ->
                        out.add(VisualLine(
                            row.kind, bg,
                            oldLabel = if (index == 0 && row.oldNo > 0) row.oldNo.toString() else "",
                            newLabel = if (index == 0 && row.newNo > 0) row.newNo.toString() else "",
                            sign = if (index == 0) when (row.kind) {
                                DiffKind.ADDED -> "+"
                                DiffKind.REMOVED -> "-"
                                else -> ""
                            } else "",
                            text = text, color = onSurface, height = lineHeight,
                            moved = row.moved
                        ))
                    }
                }
            }
        }
        lines = out
        gapHits.clear()
        var top = paddingTop
        for (line in out) {
            line.gap?.let { gapHits.add(GapHit(it, top, top + line.height)) }
            top += line.height
        }
        totalHeight = paddingTop + out.sumOf { it.height } + paddingBottom
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        ensureLayout(w)
        setMeasuredDimension(w, totalHeight)
    }

    override fun onDraw(canvas: Canvas) {
        val width = this.width.toFloat()
        var top = paddingTop.toFloat()
        for (line in lines) {
            if (line.bg != 0) {
                fill.color = line.bg
                canvas.drawRect(0f, top, width, top + line.height, fill)
            }
            val baseline = top + (line.height - ascentSpan) / 2f - fm.ascent
            if (line.summary) {
                drawSummary(canvas, baseline)
            } else {
                when (line.kind) {
                    DiffKind.HUNK -> {
                        codePaint.color = line.color
                        canvas.drawText(line.text, paddingLeft.toFloat(), baseline, codePaint)
                    }
                    DiffKind.MOVE_SOURCE, DiffKind.MOVE_TARGET -> {
                        propPaint.color = line.color
                        canvas.drawText(line.text, paddingLeft.toFloat(), baseline, propPaint)
                    }
                    DiffKind.GAP -> drawGap(canvas, line, baseline)
                    else -> drawCode(canvas, line, baseline)
                }
            }
            top += line.height
        }
    }

    private fun drawSummary(canvas: Canvas, baseline: Float) {
        var x = paddingLeft.toFloat()
        sumPaint.color = addInk
        canvas.drawText(addText, x, baseline, sumPaint)
        x += sumPaint.measureText(addText) + dpf(10)
        sumPaint.color = delInk
        canvas.drawText(delText, x, baseline, sumPaint)
        if (movedText.isNotEmpty()) {
            x += sumPaint.measureText(delText) + dpf(10)
            sumPaint.color = moveInk
            canvas.drawText(movedText, x, baseline, sumPaint)
        }
    }

    private fun drawGap(canvas: Canvas, line: VisualLine, baseline: Float) {
        val gap = line.gap ?: return
        propPaint.color = moveInk
        canvas.drawText("↑↓", paddingLeft + dpf(4), baseline, propPaint)
        val label = if (gap.gapStart == pendingGap) str(R.string.s_0822)
        else str(R.string.s_0821, gap.gapCount)
        canvas.drawText(label, paddingLeft + dpf(28), baseline, propPaint)
    }

    private fun drawCode(canvas: Canvas, line: VisualLine, baseline: Float) {
        numPaint.color = muted
        if (line.oldLabel.isNotEmpty()) {
            canvas.drawText(line.oldLabel,
                paddingLeft + numWidth - numPaint.measureText(line.oldLabel), baseline, numPaint)
        }
        if (line.newLabel.isNotEmpty()) {
            canvas.drawText(line.newLabel,
                paddingLeft + numWidth * 2 - numPaint.measureText(line.newLabel), baseline, numPaint)
        }
        if (line.sign.isNotEmpty()) {
            signPaint.color = when {
                line.moved -> moveInk
                line.kind == DiffKind.ADDED -> addInk
                else -> delInk
            }
            canvas.drawText(line.sign, paddingLeft + numWidth * 2 + dpf(2), baseline, signPaint)
        }
        codePaint.color = line.color
        canvas.drawText(line.text, codeX, baseline, codePaint)
    }

    private class VisualLine(
        val kind: DiffKind,
        val bg: Int,
        val oldLabel: String = "",
        val newLabel: String = "",
        val sign: String = "",
        val text: String = "",
        val color: Int = 0,
        val height: Int = 0,
        val summary: Boolean = false,
        val moved: Boolean = false,
        val gap: DiffRow? = null
    )

    private class GapHit(val gap: DiffRow, val top: Int, val bottom: Int)
}
