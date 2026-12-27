package com.javierrb35.bibliotecaia.reader.epub

import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.viewpager.widget.ViewPager
import com.javierrb35.bibliotecaia.reader.ChapterSeparator
import com.javierrb35.bibliotecaia.reader.ReaderPalette
import com.javierrb35.bibliotecaia.reader.gestures.ChapterFlow
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * «Diseño original» read as one text. Readium keeps each chapter in its own web page, side by side
 * in a pager, with the neighbours of the current one already loaded. Here those same pages are
 * drawn one under another while the reader scrolls: no page is changed, only where it is drawn.
 *
 * Readium still has a single current page, which gives the position, the selection and the marks.
 * It is updated when the text stops, or when the reader is about to need the page after it.
 */
internal class ReadiumFlow(private val frame: FrameLayout, private val host: Host) {
    interface Host {
        /** Vertical scrolling of a reflowable book in its original layout. */
        val active: Boolean
        /** A selection moves the page on its own: nothing must be realigned under it. */
        val selecting: Boolean
        fun publicationView(): View?
        /** The chapter that starts in that file, or null when it goes on with the previous one. */
        fun title(index: Int): String?
        /** Nothing moves: [top] is the chapter at the top of the screen. */
        fun settled(top: Int)
    }

    private val context = frame.context
    private val separator = ChapterSeparator(context).apply { translationZ = 1f }
    /** Only measures: the visible separator cannot be laid out for a chapter not reached yet. */
    private val ruler = ChapterSeparator(context)
    private val gaps = HashMap<Int, Pair<String?, Int>>()
    private var separatorOf = -1
    private var knownPager: ViewPager? = null
    /** Readium's current page, as this class left it. Any other value is a jump made elsewhere. */
    private var current = -1
    private var knownHeight = 0
    private var knownOffset = 0
    /** Which neighbours were loaded in the last frame. */
    private var knownLoaded = 0

    init {
        frame.addView(separator, FrameLayout.LayoutParams(-1, -2))
        separator.translationY = OFF_SCREEN
    }

    private val pages = object : ChapterFlow.Pages {
        override val height get() = knownPager?.height ?: 0
        override fun ready(index: Int) = webView(index)?.let { it.visibility == View.VISIBLE && it.height > 0 } == true
        override fun offset(index: Int) = webView(index)?.scrollY ?: 0
        override fun end(index: Int): Int {
            val page = webView(index) ?: return 0
            // Readium's web view answers with the height of its content in pixels.
            return if (!page.canScrollVertically(1)) page.scrollY
                else (page.contentHeight - page.height).coerceAtLeast(page.scrollY)
        }
        override fun scroll(index: Int, to: Int) {
            webView(index)?.let { if (it.scrollY != to) it.scrollTo(it.scrollX, to) }
        }
        override fun gap(index: Int) = gapAfter(index).second
    }
    private val flow = ChapterFlow(pages)

    val top: Int get() = flow.top
    /** One page fills the screen and it is Readium's current one. */
    val aligned: Boolean get() = !host.active || flow.shift == 0 && flow.top == current
    val atEnd: Boolean get() = flow.shift > 0 || pages.offset(flow.top) >= pages.end(flow.top) - 1
    val atStart: Boolean get() = flow.shift == 0 && pages.offset(flow.top) <= 0

    fun usable(): Boolean = host.active && pager() != null && current >= 0 && pages.ready(flow.top)

    fun paint(palette: ReaderPalette) {
        separator.paint(palette)
        separator.setBackgroundColor(palette.background)
    }

    private fun pager(): ViewPager? {
        knownPager?.takeIf { it.isAttachedToWindow }?.let { return it }
        // Readium builds another one when the kind of page changes.
        knownPager = host.publicationView()?.let(::findPager)
        current = -1
        return knownPager
    }

    private fun findPager(view: View): ViewPager? {
        if (view is ViewPager) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findPager(view.getChildAt(i))?.let { return it }
        return null
    }

    /** Which chapter a page of the pager shows, by its place next to the current one. */
    private fun indexOf(pager: ViewPager, page: View): Int? {
        if (page.width == 0 || pager.width == 0) return null
        val away = ((page.left - pager.scrollX) / pager.width.toFloat()).roundToInt()
        return pager.currentItem + if (pager.layoutDirection == View.LAYOUT_DIRECTION_RTL) -away else away
    }

    private fun page(index: Int): ViewGroup? {
        val pager = pager() ?: return null
        for (i in 0 until pager.childCount) {
            val child = pager.getChildAt(i)
            if (indexOf(pager, child) == index) return child as? ViewGroup
        }
        return null
    }

    fun webView(index: Int): WebView? = page(index)?.getChildAt(0) as? WebView

    private fun gapAfter(index: Int): Pair<String?, Int> = gaps.getOrPut(index) {
        val title = host.title(index + 1)
        if (title == null) null to 0 else {
            ruler.show(title)
            ruler.measure(View.MeasureSpec.makeMeasureSpec(frame.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            title to ruler.measuredHeight
        }
    }

    /** The titles are found out little by little; the one already on screen does not change. */
    fun titlesChanged() {
        gaps.keys.retainAll { it == flow.top && flow.shift > 0 }
    }

    /** Before any jump, or anything else that Readium does on its own: only its current page is left. */
    fun reset() {
        stop()
        if (pager() == null) return
        flow.reset(knownPager?.currentItem ?: 0)
        gaps.clear()
        place()
    }

    /** Every frame: follows what changed outside and keeps each page in its place. */
    fun sync() {
        val pager = pager() ?: return
        if (!host.active) {
            if (current >= 0) { stop(); release(pager) }
            return
        }
        val jumped = pager.currentItem != current
        val resized = pager.height != knownHeight
        // A link inside the same chapter scrolls it while the next one shows below. A few pixels
        // are only the page adjusting its own length.
        val moved = flow.shift > 0 && !touching && !flinging && !host.selecting &&
            abs(pages.offset(flow.top) - knownOffset) > pager.height / 4
        if (jumped || resized || moved) {
            stop()
            if (jumped || resized) gaps.clear()
            current = pager.currentItem
            knownHeight = pager.height
            flow.reset(current)
            settleSoon()
        }
        // While the next chapter shows below, this one stays at its end even if it grows.
        if (flow.shift > 0 && !host.selecting) pages.scroll(flow.top, pages.end(flow.top))
        val loaded = (if (pages.ready(flow.top - 1)) 1 else 0) + (if (pages.ready(flow.top + 1)) 2 else 0)
        if (loaded != knownLoaded) {
            knownLoaded = loaded
            if (loaded != 0) settleSoon()
        }
        place()
    }

    private fun release(pager: ViewPager) {
        for (i in 0 until pager.childCount) pager.getChildAt(i).apply { translationX = 0f; translationY = 0f }
        separator.translationY = OFF_SCREEN
        flow.reset(pager.currentItem)
        current = -1
    }

    private fun place() {
        val pager = knownPager ?: return
        val height = pager.height
        for (i in 0 until pager.childCount) {
            val page = pager.getChildAt(i)
            val index = indexOf(pager, page) ?: continue
            val y = when (index) {
                flow.top -> -flow.shift
                flow.top + 1 -> flow.stride(flow.top) - flow.shift
                flow.top - 1 -> -flow.stride(index) - flow.shift
                else -> null
            }
            (page as? ViewGroup)?.getChildAt(0)?.overScrollMode = View.OVER_SCROLL_NEVER
            page.translationX = if (y == null) 0f else (pager.scrollX - page.left).toFloat()
            page.translationY = (y ?: 0).toFloat()
        }
        if (separatorOf != flow.top || separator.title.toString() != gapAfter(flow.top).first.orEmpty()) {
            separatorOf = flow.top
            separator.show(gapAfter(flow.top).first)
        }
        separator.translationY = if (flow.shift == 0) OFF_SCREEN else (height - flow.shift).toFloat()
        knownOffset = pages.offset(flow.top)
    }

    private fun scrollBy(dy: Int): Boolean {
        val done = flow.scrollBy(dy)
        place()
        // Only the neighbours of the current page are loaded: move on before running out of them.
        if (flow.top != current) {
            val at = pages.offset(flow.top)
            val near = pages.height * 2
            if (if (dy > 0) pages.end(flow.top) - at < near else at < near) makeCurrent(flow.top)
        }
        return done == dy
    }

    /** Tells Readium which page is being read, without letting it scroll to the start or the end of it. */
    private fun makeCurrent(index: Int) {
        val pager = pager() ?: return
        if (index == pager.currentItem) return
        val page = webView(index) ?: return
        page.evaluateJavascript(HOLD, null)
        pager.setCurrentItem(index, false)
        page.evaluateJavascript(LET_GO, null)
        current = index
        place()
    }

    // Movement: the finger, the inertia after it and the volume keys.
    private val scroller = OverScroller(context)
    private var flinging = false
    private var lastFling = 0
    private var touching = false
    private var lastY = 0f
    private var rest = 0f
    private var tracker: VelocityTracker? = null
    private val configuration = ViewConfiguration.get(context)
    private val step = object : Runnable {
        override fun run() {
            if (!flinging) return
            if (!scroller.computeScrollOffset()) { stop(); settleSoon(); return }
            val dy = scroller.currY - lastFling
            lastFling = scroller.currY
            if (dy != 0 && !scrollBy(dy)) { stop(); settleSoon() } else frame.postOnAnimation(this)
        }
    }
    private val settle = Runnable { settleNow() }

    private fun stop() {
        flinging = false
        scroller.forceFinished(true)
        frame.removeCallbacks(step)
    }

    private fun settleSoon() {
        frame.removeCallbacks(settle)
        frame.postDelayed(settle, SETTLE_MS)
    }

    private fun settleNow() {
        if (touching || flinging || !usable() || host.selecting) return
        makeCurrent(flow.top)
        // The neighbours wait at the edge they will be entered by.
        if (pages.ready(flow.top - 1)) pages.scroll(flow.top - 1, pages.end(flow.top - 1))
        if (flow.shift == 0 && pages.ready(flow.top + 1)) pages.scroll(flow.top + 1, 0)
        host.settled(flow.top)
    }

    /** A finger on the screen. True when it has stopped a movement: that touch is not a tap on the text. */
    fun down(): Boolean {
        frame.removeCallbacks(settle)
        touching = true
        val wasMoving = flinging
        stop()
        return wasMoving
    }

    fun startDrag(event: MotionEvent) {
        tracker?.recycle()
        tracker = VelocityTracker.obtain()
        tracker?.addMovement(event)
        lastY = event.getY(0)
        rest = 0f
    }

    fun drag(event: MotionEvent) {
        tracker?.addMovement(event)
        if (event.actionMasked != MotionEvent.ACTION_MOVE) {
            // Another finger came or went: go on from the one that stays.
            val gone = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
            lastY = event.getY(if (gone == 0 && event.pointerCount > 1) 1 else 0)
            return
        }
        val wanted = lastY - event.getY(0) + rest
        lastY = event.getY(0)
        val pixels = wanted.toInt()
        rest = wanted - pixels
        if (pixels != 0) scrollBy(pixels)
    }

    fun endDrag(event: MotionEvent, cancelled: Boolean) {
        touching = false
        val velocity = tracker?.let {
            it.addMovement(event)
            it.computeCurrentVelocity(1000, configuration.scaledMaximumFlingVelocity.toFloat())
            it.getYVelocity(event.getPointerId(0))
        } ?: 0f
        tracker?.recycle()
        tracker = null
        if (cancelled || abs(velocity) < configuration.scaledMinimumFlingVelocity) { settleSoon(); return }
        scroller.fling(0, 0, 0, -velocity.roundToInt(), 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
        lastFling = 0
        flinging = true
        frame.postOnAnimation(step)
    }

    /** The finger left without dragging. */
    fun release() {
        if (!touching) return
        touching = false
        tracker?.recycle()
        tracker = null
        settleSoon()
    }

    /** One screen, leaving a couple of lines in sight. */
    fun turnPage(direction: Int) {
        stop()
        scroller.startScroll(0, 0, 0, direction * pages.height * 9 / 10, PAGE_MS)
        lastFling = 0
        flinging = true
        frame.postOnAnimation(step)
    }

    /** The chapter drawn at that height of the frame; null on the separator. */
    private fun hit(y: Float): Int? {
        if (flow.shift == 0 || y < pages.height - flow.shift) return flow.top
        return (flow.top + 1).takeIf { y >= flow.stride(flow.top) - flow.shift }
    }

    fun onSeparator(y: Float) = usable() && hit(y) == null

    /** What a tap or a long press touches must be Readium's current page before it is asked about it. */
    fun touchedAt(y: Float): WebView? {
        if (!usable()) return null
        val index = hit(y) ?: return null
        makeCurrent(index)
        return webView(index)
    }

    private companion object {
        const val SETTLE_MS = 160L
        const val PAGE_MS = 280
        const val OFF_SCREEN = 100_000f
        const val HOLD = "(function(){var r=window.readium;if(!r||r.biaStart)return;" +
            "r.biaStart=r.scrollToStart;r.biaEnd=r.scrollToEnd;r.scrollToStart=r.scrollToEnd=function(){};})();"
        const val LET_GO = "(function(){var r=window.readium;if(!r||!r.biaStart)return;" +
            "r.scrollToStart=r.biaStart;r.scrollToEnd=r.biaEnd;delete r.biaStart;delete r.biaEnd;})();"
    }
}
