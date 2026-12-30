package com.javierrb35.bibliotecaia.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/**
 * Lets the owner resize the book viewport on the first vertical drag, in either
 * direction. Showing or hiding sibling controls changes our window origin. Finish the old touch
 * stream before that layout, then resume the same finger at its new local
 * coordinates. Never feed the header's height into RecyclerView's scroll delta
 * or velocity tracker. Taps, long presses and horizontal gestures are untouched.
 */
class LibraryGestureRecyclerView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : RecyclerView(context, attrs, defStyleAttr) {
    /** Receives true when the finger moves down, towards the first book; returns true if the viewport changed. */
    internal var onVerticalDragStart: ((towardsStart: Boolean) -> Boolean)? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var detect = false
    private var rebasing = false
    private var waitingForLayout = false
    private var resumed = false
    private var multiTouch = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            resetGesture()
            startX = event.rawX
            startY = event.rawY
            detect = true
            return super.dispatchTouchEvent(event)
        }
        if (rebasing) {
            if (action == MotionEvent.ACTION_POINTER_DOWN) multiTouch = true
            if (!resumed && !waitingForLayout && !multiTouch &&
                action == MotionEvent.ACTION_MOVE && event.pointerCount == 1) {
                // New coordinate/velocity origin. Deliver to RecyclerView itself,
                // not to a book card (no synthetic item tap or long press).
                val down = MotionEvent.obtain(event)
                try {
                    down.action = MotionEvent.ACTION_DOWN
                    super.onTouchEvent(down)
                } finally { down.recycle() }
                resumed = true
            } else if (resumed) {
                super.onTouchEvent(event)
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) resetGesture()
            return true
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) detect = false
        if (detect && action == MotionEvent.ACTION_MOVE) {
            val dx = abs(event.rawX - startX)
            val dy = abs(event.rawY - startY)
            if (dx > slop || dy > slop) {
                detect = false
                if (dy > slop && dy > dx && onVerticalDragStart?.invoke(event.rawY > startY) == true) {
                    val cancel = MotionEvent.obtain(event)
                    try {
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                    } finally { cancel.recycle() }
                    rebasing = true
                    waitingForLayout = true
                    requestLayout()
                    return true
                }
            }
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) detect = false
        return super.dispatchTouchEvent(event)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (rebasing) waitingForLayout = false
    }

    override fun onDetachedFromWindow() {
        resetGesture()
        super.onDetachedFromWindow()
    }

    private fun resetGesture() {
        detect = false
        rebasing = false
        waitingForLayout = false
        resumed = false
        multiTouch = false
    }
}
