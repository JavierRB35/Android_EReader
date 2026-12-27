package com.javierrb35.bibliotecaia.reader.annotations

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.os.SystemClock
import com.javierrb35.bibliotecaia.reader.gestures.ColumnLines
import com.javierrb35.bibliotecaia.reader.gestures.HorizontalSwipeGesture
import com.javierrb35.bibliotecaia.reader.gestures.ReaderPaging
import android.widget.ScrollView
import android.widget.TextView
import com.javierrb35.bibliotecaia.data.AnnotationEntity
import kotlin.math.abs

/**
 * Receives the entire gesture at the scrolling parent's dispatch boundary.
 *
 * Samsung/Android's selectable TextView may consume, cancel or replace a child
 * touch sequence while initiating selection. Listening only on TextView's
 * OnTouchListener therefore makes an already-painted saved note untappable.
 * The parent always sees the dispatched gesture, even if its child consumes it.
 *
 * This is deliberately independent of transient CharacterStyle spans. The
 * supplied marksAt lambda MUST use the exact verified ranges used for painting.
 * It never searches for a similar quote at another position.
 */
class SavedMarkScrollView(context: Context) : ScrollView(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    // A deliberate fingertip tap on Samsung may last 250-450ms; the old
    // half-long-press cutoff silently discarded those taps. A long-press
    // remains Android's own selection gesture at its configured timeout.
    private val shortTapMs = ViewConfiguration.getLongPressTimeout()
    private val horizontalTolerance = 5f * resources.displayMetrics.density
    /** One text of the column with its own marks and its own selection handles. */
    private class Attached(val text: TextView, val marksAt: (Int) -> List<AnnotationEntity>,
                           val edge: EdgeSelectionController)
    private val texts = ArrayList<Attached>()
    private var selectionGesture = false
    internal fun selectionGripCenterOnScreen(leading: Boolean): Pair<Float, Float>? =
        texts.firstNotNullOfOrNull { it.edge.gripCenterOnScreen(leading) }
    private var onMarkTap: ((List<AnnotationEntity>) -> Unit)? = null
    private var onUnmarkedTap: (() -> Unit)? = null
    private var onMarkedLongPress: ((List<AnnotationEntity>) -> Unit)? = null
    private var onHorizontalSwipe: ((Int) -> Unit)? = null
    private var maySwipe: (() -> Boolean)? = null
    private var onNavigationGesture: ((Boolean) -> Unit)? = null
    private val swipe = HorizontalSwipeGesture(
        touchSlop.toFloat(), maxOf(72f * resources.displayMetrics.density,
            resources.displayMetrics.widthPixels * .17f))
    private var horizontalCaptured = false
    private var longPressTriggered = false
    private var longPressTask: Runnable? = null
    private var startX = 0f
    private var startY = 0f
    private var startScrollY = 0
    private var possibleTap = false
    private var downMarks: List<AnnotationEntity> = emptyList()

    /** Where the last short tap fell: -1 left edge, 1 right edge, 0 centre. Edges turn the page. */
    internal fun tapZone(): Int = when {
        width <= 0 -> 0
        startX < width * EDGE_ZONE -> -1
        startX > width * (1f - EDGE_ZONE) -> 1
        else -> 0
    }

    /** Whether the last short tap fell on [view], which may be any descendant. */
    internal fun tappedOn(view: View): Boolean {
        if (!view.isShown) return false
        val here = IntArray(2)
        val there = IntArray(2)
        getLocationOnScreen(here)
        view.getLocationOnScreen(there)
        return startY + here[1] >= there[1] && startY + here[1] < there[1] + view.height
    }

    /** Separators between chapters: a page turn never cuts one nor passes over it. */
    internal var separators: () -> List<View> = { emptyList() }

    /** Where [view], any descendant, starts in the scrolled content. */
    internal fun topInContent(view: View): Int {
        var top = 0
        var at: View = view
        while (at !== this) {
            top += at.top
            at = at.parent as? View ?: return top
        }
        return top
    }

    internal val maxScroll: Int
        get() = ((getChildAt(0)?.height ?: 0) - (height - paddingTop - paddingBottom)).coerceAtLeast(0)

    // A chapter added or removed above the reader must not move what is on screen.
    private var steady: View? = null
    private var steadyTop = 0

    /** True while a layout corrects the scroll: nobody has moved, the content above has changed. */
    internal var adjusting = false
        private set

    /** Until the next layout is done, [view] stays exactly where it is seen now. */
    internal fun keepInPlace(view: View) {
        if (steady != null) return
        steady = view
        steadyTop = topInContent(view)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val anchor = steady
        steady = null
        if (anchor == null) {
            super.onLayout(changed, l, t, r, b)
            return
        }
        // The layout itself may first clamp the scroll to the new height: start from the old value.
        val before = scrollY
        adjusting = true
        try {
            super.onLayout(changed, l, t, r, b)
            if (anchor.isAttachedToWindow) scrollTo(0, before + topInContent(anchor) - steadyTop)
            // Under a resting finger the text has not moved either: it is still a tap.
            startScrollY += scrollY - before
        } finally { adjusting = false }
    }

    /** A chapter may have just joined: what is asked now must not wait for the next frame. */
    private fun layoutNow() {
        if (!isLayoutRequested || isInLayout || width <= 0 || height <= 0) return
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        layout(left, top, right, bottom)
    }

    private var touching = false
    private var lastMove = 0L

    /** Neither a finger nor a fling is moving the text. */
    internal val still: Boolean
        get() = !touching && SystemClock.uptimeMillis() - lastMove >= SETTLE_MS

    /** Called on the main thread a moment after the text stops moving. */
    internal var onSettled: (() -> Unit)? = null
    private val settle = object : Runnable {
        override fun run() {
            if (touching) return // The release asks again.
            if (still) onSettled?.invoke() else postDelayed(this, SETTLE_MS)
        }
    }

    internal fun settleSoon() {
        removeCallbacks(settle)
        postDelayed(settle, SETTLE_MS)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (adjusting) return
        lastMove = SystemClock.uptimeMillis()
        settleSoon()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(settle)
        super.onDetachedFromWindow()
    }

    /** A cursor left by a tap is scrolled back into view by TextView's next pre-draw. Ranges stay. */
    internal fun clearCursors() = texts.forEach { entry ->
        val shown = entry.text.text as? android.text.Spannable ?: return@forEach
        if (entry.text.selectionStart >= 0 && entry.text.selectionStart == entry.text.selectionEnd)
            android.text.Selection.removeSelection(shown)
    }

    /**
     * Moves one screen forwards (1) or backwards (-1) on a line boundary, across the chapters
     * of the column. Returns false at its end or start, where the caller loads more.
     */
    fun pageBy(direction: Int): Boolean {
        layoutNow()
        val parts = ArrayList<ColumnLines.Part>()
        for (entry in texts.sortedBy { topInContent(it.text) }) {
            val text = entry.text
            val layout = text.layout ?: continue
            parts += ColumnLines.Part(topInContent(text) + text.totalPaddingTop, layout.lineCount,
                layout::getLineTop, layout::getLineBottom, layout::getLineForVertical)
        }
        if (parts.isEmpty()) return false
        val start = parts.first().top
        for (line in separators()) {
            val top = topInContent(line) + line.paddingTop
            // The one above the first text opens nothing that could be read before it.
            if (line.visibility == View.VISIBLE && line.height > 0 && top > start)
                parts += ColumnLines.Part.single(top, line.height - line.paddingTop - line.paddingBottom)
        }
        val lines = ColumnLines(parts.sortedBy { it.top })
        val viewport = height - paddingTop - paddingBottom
        val target = if (direction > 0) ReaderPaging.next(
                scrollY, viewport, lines.origin, maxScroll, lines.lineCount,
                lines::lineTop, lines::lineBottom, lines::lineForVertical)
            else ReaderPaging.previous(
                scrollY, viewport, lines.origin, lines.lineCount,
                lines::lineTop, lines::lineForVertical)
        target ?: return false
        // An edge tap leaves TextView's cursor on the tapped line, and its next pre-draw
        // scrolls that line back into view, undoing most of the turn. No range is selected here.
        texts.forEach { (it.text.text as? android.text.Spannable)?.let(android.text.Selection::removeSelection) }
        scrollTo(0, target)
        return true
    }

    fun attach(
        text: TextView,
        marksAt: (Int) -> List<AnnotationEntity>,
        onMarks: (List<AnnotationEntity>) -> Unit,
        onUnmarkedTap: (() -> Unit)? = null,
        onMarkedLongPress: ((List<AnnotationEntity>) -> Unit)? = null,
        onHorizontalSwipe: ((Int) -> Unit)? = null,
        maySwipe: (() -> Boolean)? = null,
        onNavigationGesture: ((Boolean) -> Unit)? = null
    ) {
        texts.forEach { it.edge.dispose() }
        texts.clear()
        add(text, marksAt)
        onMarkTap = onMarks
        this.onUnmarkedTap = onUnmarkedTap
        this.onMarkedLongPress = onMarkedLongPress
        this.onHorizontalSwipe = onHorizontalSwipe
        this.maySwipe = maySwipe
        this.onNavigationGesture = onNavigationGesture
    }

    /** One more text in the same column; the gestures given to [attach] serve all of them. */
    fun add(text: TextView, marksAt: (Int) -> List<AnnotationEntity>) {
        remove(text)
        texts += Attached(text, marksAt, EdgeSelectionController(this, text))
    }

    fun remove(text: TextView) {
        texts.filter { it.text === text }.forEach { it.edge.dispose() }
        texts.removeAll { it.text === text }
    }

    private fun at(x: Float, y: Float): List<AnnotationEntity> =
        texts.firstNotNullOfOrNull { marksIn(it, x, y) } ?: emptyList()

    /** Null when the point is outside this text, so that another one of the column may own it. */
    private fun marksIn(entry: Attached, x: Float, y: Float): List<AnnotationEntity>? {
        val text = entry.text
        val resolve = entry.marksAt
        if (!text.isShown || text.width <= 0 || text.height <= 0) return null
        // Convert through ALL nested descendants, not just a direct child.
        // PDF OCR uses ScrollView > padded LinearLayout > TextView; subtracting
        // only text.left/top used to hit a different word after scrolling.
        // Screen coordinates include the parent's current scroll and every
        // intermediate translation. Content coordinates alone do not.
        val parentPosition = IntArray(2)
        val textPosition = IntArray(2)
        getLocationOnScreen(parentPosition)
        text.getLocationOnScreen(textPosition)
        val localX = x + parentPosition[0] - textPosition[0]
        val localY = y + parentPosition[1] - textPosition[1]
        if (localX < 0f || localY < 0f || localX >= text.width || localY >= text.height)
            return null
        // getOffsetForPosition() clamps taps in blank margins to a character.
        // Require a real line hit, so only a painted passage itself is clickable.
        val layout = text.layout ?: return emptyList()
        val textX = localX - text.totalPaddingLeft + text.scrollX
        val line = layout.getLineForVertical(
            (localY - text.totalPaddingTop + text.scrollY).toInt().coerceAtLeast(0))
        if (textX < layout.getLineLeft(line) - horizontalTolerance ||
            textX > layout.getLineRight(line) + horizontalTolerance)
            return emptyList()
        // A real finger may land slightly before a glyph/underline. Only
        // probe within the system's touchSlop; never search similar quotes.
        fun verified(px: Float, py: Float): List<AnnotationEntity> =
            resolve(text.getOffsetForPosition(px, py)).filter {
                it.deletedAt == null && it.kind in setOf("NOTE", "HIGHLIGHT")
            }.distinctBy { it.id }
        val exact = verified(localX, localY)
        if (exact.isNotEmpty()) return exact
        val delta = minOf(touchSlop.toFloat(), 10f * resources.displayMetrics.density) * .8f
        val probes = arrayOf(
            localX - delta to localY, localX + delta to localY,
            localX to localY - delta, localX to localY + delta,
            localX - delta to localY - delta, localX + delta to localY - delta,
            localX - delta to localY + delta, localX + delta to localY + delta
        )
        return probes.asSequence().filter { (px, py) ->
            px in 0f..text.width.toFloat() && py in 0f..text.height.toFloat()
        }.flatMap { (px, py) -> verified(px, py).asSequence() }
            .distinctBy { it.id }.toList()
    }

    private fun cancelMarkedHold() {
        longPressTask?.let { removeCallbacks(it) }
        longPressTask = null
    }

    /**
     * Recognize a marked-note hold before the selectable TextView's own long
     * press, cancelling its touch sequence so a selection toolbar cannot
     * appear on top of the saved-note modal.
     */
    private fun scheduleMarkedHold() {
        val callback = onMarkedLongPress ?: return
        if (downMarks.isEmpty()) return
        val captured = downMarks
        val pending = Runnable {
            if (possibleTap && !horizontalCaptured && !longPressTriggered &&
                scrollY == startScrollY) {
                longPressTriggered = true
                possibleTap = false
                val now = SystemClock.uptimeMillis()
                val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL,
                    startX, startY, 0)
                try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                callback(captured)
            }
        }
        longPressTask = pending
        // Enqueue before the TextView sees ACTION_DOWN, so this runs first
        // at the platform's own long-press threshold.
        postDelayed(pending, shortTapMs.toLong())
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // Selection handles live in their own windows; ordinary gestures in
        // the viewport must also never turn a chapter while a range is active.
        val selecting = texts.map { it.text }.any { text ->
            text.selectionStart >= 0 && text.selectionEnd >= 0 && text.selectionStart != text.selectionEnd
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> touching = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { touching = false; settleSoon() }
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) selectionGesture = selecting
        if (selectionGesture || selecting || texts.any { it.edge.isDragging }) {
            onNavigationGesture?.invoke(false)
            swipe.cancel()
            cancelMarkedHold()
            possibleTap = false
            horizontalCaptured = false
            longPressTriggered = false
            downMarks = emptyList()
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL) selectionGesture = false
            return super.dispatchTouchEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onNavigationGesture?.invoke(false)
                cancelMarkedHold()
                swipe.down(event.x, event.y)
                horizontalCaptured = false
                longPressTriggered = false
                startX = event.x
                startY = event.y
                startScrollY = scrollY
                possibleTap = event.pointerCount == 1
                downMarks = if (possibleTap) at(event.x, event.y) else emptyList()
                scheduleMarkedHold()
            }
            MotionEvent.ACTION_MOVE -> {
                if (horizontalCaptured) return true
                if (maySwipe?.invoke() == false) swipe.cancel()
                if (onHorizontalSwipe != null && maySwipe?.invoke() != false &&
                    swipe.move(event.x, event.y, event.pointerCount)) {
                    // Child TextView/selection receives cancellation, not an
                    // ACTION_UP that could trigger a contextual action.
                    cancelMarkedHold()
                    possibleTap = false
                    downMarks = emptyList()
                    horizontalCaptured = true
                    onNavigationGesture?.invoke(true)
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                    return true
                }
                if (event.pointerCount != 1 ||
                    abs(event.x - startX) > touchSlop ||
                    abs(event.y - startY) > touchSlop ||
                    abs(scrollY - startScrollY) > touchSlop / 2) {
                    cancelMarkedHold()
                    possibleTap = false
                    downMarks = emptyList()
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                onNavigationGesture?.invoke(false)
                swipe.cancel()
                cancelMarkedHold()
                possibleTap = false
                downMarks = emptyList()
            }
            MotionEvent.ACTION_CANCEL -> {
                onNavigationGesture?.invoke(false)
                swipe.cancel()
                cancelMarkedHold()
                possibleTap = false
                downMarks = emptyList()
                horizontalCaptured = false
                longPressTriggered = false
            }
            MotionEvent.ACTION_UP -> {
                cancelMarkedHold()
                if (horizontalCaptured) {
                    val turn = swipe.up(event.x, event.y, event.pointerCount)
                    horizontalCaptured = false
                    onNavigationGesture?.invoke(false)
                    if (turn != 0) onHorizontalSwipe?.invoke(turn)
                    downMarks = emptyList()
                    return true
                }
                swipe.cancel()
                if (longPressTriggered) {
                    longPressTriggered = false
                    downMarks = emptyList()
                    return true
                }
            }
        }

        if (event.actionMasked != MotionEvent.ACTION_UP) return super.dispatchTouchEvent(event)

        val eligible = possibleTap && event.pointerCount == 1 &&
            event.eventTime - event.downTime < shortTapMs &&
            abs(event.x - startX) <= touchSlop &&
            abs(event.y - startY) <= touchSlop &&
            abs(scrollY - startScrollY) <= touchSlop / 2
        possibleTap = false
        if (!eligible) {
            downMarks = emptyList()
            return super.dispatchTouchEvent(event)
        }
        val upMarks = at(event.x, event.y)
        val upIds = upMarks.map { it.id }.toSet()
        // A stationary finger may cross a glyph boundary. Prefer the exact
        // verified initial mark if the release falls just outside it.
        val matched = if (downMarks.isEmpty()) upMarks
            else if (upIds.isEmpty()) downMarks
            else downMarks.filter { it.id in upIds }
        downMarks = emptyList()
        if (matched.isNotEmpty() && onMarkTap != null) {
            // Cancel the child's gesture before opening the dialog: do not let
            // TextView's click/selection or concentration consume this tap.
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            onMarkTap?.invoke(matched)
            return true
        }
        val handled = super.dispatchTouchEvent(event)
        if (matched.isEmpty()) onUnmarkedTap?.invoke()
        return handled || onUnmarkedTap != null
    }

    private companion object {
        /** Share of the width at each side that turns the page on a short tap. */
        const val EDGE_ZONE = .22f
        /** Quiet time after which the column may change above the reader. */
        const val SETTLE_MS = 160L
    }
}
