package com.javierrb35.bibliotecaia

import android.view.View.MeasureSpec
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
}
