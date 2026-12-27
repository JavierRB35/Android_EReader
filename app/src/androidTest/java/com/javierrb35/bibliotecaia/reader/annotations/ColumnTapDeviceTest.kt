package com.javierrb35.bibliotecaia.reader.annotations

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Lectura continua: un capítulo puede unirse por encima mientras el dedo ya está en la pantalla.
 * Ni las líneas se mueven ni el toque deja de ser un toque.
 */
@RunWith(AndroidJUnit4::class)
class ColumnTapDeviceTest {
    @Test fun aChapterJoiningAboveNeitherMovesTheTextNorSpoilsTheTap() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var scroll: SavedMarkScrollView
            lateinit var column: LinearLayout
            lateinit var reading: TextView
            var taps = 0
            fun chapter(activity: MainActivity, name: String) = TextView(activity).apply {
                textSize = 20f
                text = (1..200).joinToString("\n") { "$name, línea $it" }
            }
            scenario.onActivity { activity ->
                reading = chapter(activity, "Segundo")
                column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; addView(reading) }
                scroll = SavedMarkScrollView(activity).apply { addView(column) }
                scroll.attach(reading, marksAt = { emptyList() }, onMarks = {}, onUnmarkedTap = { taps++ })
                activity.findViewById<FrameLayout>(android.R.id.content).addView(scroll,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                scroll.scrollTo(0, 500)
                val down = SystemClock.uptimeMillis()
                fun touch(action: Int) {
                    val event = MotionEvent.obtain(down, down + 60, action, scroll.width / 2f, scroll.height / 2f, 0)
                    try { scroll.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                touch(MotionEvent.ACTION_DOWN)
                scroll.keepInPlace(reading)
                column.addView(chapter(activity, "Primero"), 0)
                scroll.measure(android.view.View.MeasureSpec.makeMeasureSpec(scroll.width, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(scroll.height, android.view.View.MeasureSpec.EXACTLY))
                scroll.layout(scroll.left, scroll.top, scroll.right, scroll.bottom)
                assertTrue("The new chapter must take its place above", reading.top > scroll.height)
                assertEquals("The lines on screen must not move", 500, scroll.scrollY - reading.top)
                touch(MotionEvent.ACTION_UP)
            }
            assertEquals("A finger that did not move is a tap", 1, taps)
        }
    }
}
