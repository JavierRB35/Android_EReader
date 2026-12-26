package com.javierrb35.bibliotecaia

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.reader.clearTopBar
import com.javierrb35.bibliotecaia.reader.speech.SpokenPassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The line being read aloud stays between the reader's bars, never underneath them. */
@RunWith(AndroidJUnit4::class)
class SpokenPassageDeviceTest {
    private val bar = 200
    private lateinit var text: TextView
    private lateinit var scroll: ScrollView
    private lateinit var spoken: SpokenPassage

    private fun onPage(check: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        text = TextView(context).apply {
            setPadding(0, 60, 0, 60)
            setText((0 until 200).joinToString("\n") { "Línea $it" }, TextView.BufferType.SPANNABLE)
        }
        scroll = ScrollView(context).apply { addView(text) }
        scroll.measure(MeasureSpec.makeMeasureSpec(1000, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(1500, MeasureSpec.EXACTLY))
        scroll.layout(0, 0, 1000, 1500)
        spoken = SpokenPassage(text, scroll)
        check()
    }

    private fun top(line: Int) = text.layout.getLineTop(line) + text.totalPaddingTop
    private fun speak(line: Int, covered: Int) = spoken.word(text.layout.getLineStart(line), covered, covered)
    private fun lineAt(y: Int) = text.layout.getLineForVertical(y)

    @Test fun turningThePageLeavesTheSpokenLineBelowTheTopBar() = onPage {
        val line = lineAt(1500 - bar) + 1
        speak(line, bar)
        assertEquals(bar, top(line) - scroll.scrollY)
    }

    @Test fun aLineUnderTheTopBarIsBroughtIntoView() = onPage {
        scroll.scrollTo(0, top(40))
        speak(41, bar)
        assertEquals(bar, top(41) - scroll.scrollY)
    }

    @Test fun withoutBarsTheSpokenLineGoesToTheTopAndVisibleLinesDoNotMoveThePage() = onPage {
        scroll.scrollTo(0, top(40))
        speak(41, 0)
        assertEquals(top(40), scroll.scrollY)
        val line = lineAt(scroll.scrollY + 1500) + 1
        speak(line, 0)
        assertEquals(top(line), scroll.scrollY)
    }

    @Test fun atTheStartOfTheChapterNothingMoves() = onPage {
        speak(0, bar)
        assertEquals(0, scroll.scrollY)
        assertTrue(!spoken.following)
    }

    /** Where a line is seen, with the page drawn lower while the bar is on screen. */
    private fun seen(line: Int) = top(line) - scroll.scrollY + (scroll.translationY + text.translationY).toInt()

    private fun showBar(): View = View(text.context).apply { layout(0, 0, 1000, bar) }.also { shown ->
        clearTopBar(scroll, text, shown, false)
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> clearTopBar(scroll, text, shown, false) }
    }

    @Test fun theFirstLineIsSeenBelowTheBarFromTheStartAndFromTheIndex() = onPage {
        for (start in listOf(0, top(0))) {
            scroll.scrollTo(0, start)
            val shown = showBar()
            assertTrue("Desde $start se ve en ${seen(0)}", seen(0) >= bar)
            clearTopBar(scroll, text, shown, true)
            assertEquals(0f, scroll.translationY + text.translationY)
            assertEquals(start, scroll.scrollY)
        }
    }

    @Test fun theVoiceStartsAtTheChapterHeadingWithoutMovingThePage() = onPage {
        scroll.scrollTo(0, top(0))
        showBar()
        for (line in 0..5) speak(line, bar)
        assertEquals(top(0), scroll.scrollY)
    }

    @Test fun theVoiceNeverReadsUnderTheBarsFromTheChapterStart() = onPage {
        scroll.scrollTo(0, top(0))
        showBar()
        for (line in 0 until 120) {
            speak(line, bar)
            assertTrue("Línea $line en ${seen(line)}",
                seen(line) >= bar && seen(line + 1) <= 1500 - bar)
        }
    }

    /** Dragging puts the bar away: the page must still follow the finger, not go back to the start. */
    @Test fun draggingFromTheChapterStartWithTheBarOnScreenReadsOn() = onPage {
        scroll.scrollTo(0, top(0))
        val shown = showBar()
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> clearTopBar(scroll, text, shown, true) }
        val down = SystemClock.uptimeMillis()
        // Screen coordinates, as the parent delivers them to a view that may itself have moved.
        fun touch(action: Int, y: Float, step: Int) {
            val event = MotionEvent.obtain(down, down + step * 50L, action, 500f, y - scroll.translationY, 0)
            scroll.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 1200f, 0)
        for (step in 1..20) touch(MotionEvent.ACTION_MOVE, 1200f - 25 * step, step)
        touch(MotionEvent.ACTION_CANCEL, 700f, 21)
        assertTrue("Quedó en ${scroll.scrollY}", scroll.scrollY > top(0) + 350)
    }
}
