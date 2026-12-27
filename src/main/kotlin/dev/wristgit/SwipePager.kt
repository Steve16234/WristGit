package dev.wristgit

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.Interpolator
import android.widget.FrameLayout
import kotlin.math.abs

/** A destination can be drawn during a drag without starting its network requests. */
internal class Slide(val view: TerminalPage, val activate: () -> Unit)

internal class SwipePager(context: Context) :
    FrameLayout(context) {
    var neighbor: (Int) -> Slide? = { null }

    var swipeEnabled = true
    var animationScale = 1f

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val flingSpeed = 500 * resources.displayMetrics.density
    private var velocity: VelocityTracker? = null
    private var startX = 0f
    private var startY = 0f
    private var dragging = false
    private var direction = 0
    private var preview: Slide? = null
    private var animator: ValueAnimator? = null
    private val current get() = getChildAt(0) as TerminalPage
    private var sharedHeader = false
    private var offset = 0f
    private var horizontalChild = false

    fun show(view: TerminalPage) {
        stop()
        removeAllViews()
        addView(view)
    }

    private fun stop() {
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
        releaseTouch()
        preview = null
        direction = 0
        sharedHeader = false
        offset = 0f
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    fun slideTo(step: Int, destination: Slide) {
        if (animator != null || dragging) return
        if (width == 0 || animationScale == 0f) {
            show(destination.view)
            destination.activate()
            return
        }
        prepare(step, destination)
        settle(true)
    }

    private fun prepare(step: Int, destination: Slide?) {
        move(0f)
        preview?.let { removeView(it.view) }
        direction = step
        preview = destination
        val strip = current.strip
        sharedHeader = strip != null &&
            (destination == null || strip.labels == destination.view.strip?.labels)
        destination?.view?.let {
            if (sharedHeader) it.navigation.alpha = 0f
            it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(it)
        }
        move(0f)
    }

    private fun move(x: Float) {
        offset = x
        val next = preview?.view
        if (sharedHeader) {
            current.body.translationX = x
            if (next != null) {
                next.body.translationX = x + direction * width
                val strip = current.strip ?: return
                val target = next.strip ?: return
                strip.position = tabPosition(strip.index, target.index, x, width)
            }
        } else {
            current.translationX = x
            next?.translationX = x + direction * width
        }
    }

    private fun settle(commit: Boolean, velocityX: Float = 0f) {
        val destination = if (commit) preview else null
        val end = if (destination == null) 0f else -direction * width.toFloat()
        val motion = PageMotion(end - offset, width, velocityX, animationScale)
        val animation = ValueAnimator.ofFloat(offset, end)
        animator = animation
        animation.duration = motion.duration
        animation.interpolator = Interpolator(motion::progress)
        animation.addUpdateListener { move(it.animatedValue as Float) }
        animation.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (destination == null) {
                    preview?.let { removeView(it.view) }
                } else {
                    removeViewAt(0)
                    destination.view.navigation.alpha = 1f
                    destination.view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
                }
                preview = null
                direction = 0
                animator = null
                sharedHeader = false
                offset = 0f
                current.translationX = 0f
                current.body.translationX = 0f
                current.strip?.let { it.position = it.index.toFloat() }
                destination?.activate?.invoke()
            }
        })
        animation.start()
    }

    private fun releaseTouch() {
        velocity?.recycle()
        velocity = null
        dragging = false
        horizontalChild = false
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (animator != null) return true
        if (!swipeEnabled) return super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            releaseTouch()
            startX = event.x
            startY = event.y
            velocity = VelocityTracker.obtain()
            horizontalChild = horizontalScrollerAt(this, event.x, event.y)
        }
        val tracker = velocity ?: return super.dispatchTouchEvent(event)
        tracker.addMovement(event)
        val dx = event.x - startX
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (horizontalChild) return super.dispatchTouchEvent(event)
                if (!dragging) {
                    val dy = abs(event.y - startY)
                    if (dy > slop && dy >= abs(dx)) {
                        releaseTouch()
                        return super.dispatchTouchEvent(event)
                    }
                    if (abs(dx) <= slop || abs(dx) < dy * 1.4f) return super.dispatchTouchEvent(event)
                    dragging = true
                    // Cancel the pressed card or ScrollView once the horizontal axis wins.
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                }
                val step = if (dx < 0) 1 else -1
                if (direction != step) prepare(step, neighbor(step))
                val offset = dx.coerceIn(-width.toFloat(), width.toFloat())
                move(if (preview == null) offset * .14f else offset)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                if (dragging) {
                    tracker.computeCurrentVelocity(1000)
                    val velocityX = tracker.xVelocity
                    val speed = -direction * velocityX
                    val distance = -direction * dx
                    val accept = event.actionMasked == MotionEvent.ACTION_UP &&
                        speed > -flingSpeed && (distance > width * .25f ||
                        (distance > slop && speed > flingSpeed))
                    releaseTouch()
                    settle(accept, velocityX)
                    return true
                }
                releaseTouch()
            }
        }
        return super.dispatchTouchEvent(event)
    }

    /** True when the touch point sits inside a child that scrolls horizontally on its own. */
    private fun horizontalScrollerAt(view: View, x: Float, y: Float): Boolean {
        if (view !is ViewGroup) return false
        for (i in view.childCount - 1 downTo 0) {
            val child = view.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            val cx = x + view.scrollX - child.left
            val cy = y + view.scrollY - child.top
            if (cx < 0 || cy < 0 || cx >= child.width || cy >= child.height) continue
            if (child.canScrollHorizontally(1) || child.canScrollHorizontally(-1)) return true
            if (horizontalScrollerAt(child, cx, cy)) return true
        }
        return false
    }
}
