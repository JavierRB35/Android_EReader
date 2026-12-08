package com.javierrb35.bibliotecaia.study

import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.reader.annotations.PlatformNoteTap
import com.javierrb35.bibliotecaia.ui.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AutomaticDictionaryGestureDeviceTest {
    /**
     * A key event only reaches the focused window. Right after launch the
     * previous test's activity or the launcher can still hold input focus for
     * a moment (seen in CI focus traces), so wait for the reader's own window,
     * like Espresso's pressBack does, before the gesture and before Back.
     */
    private fun awaitWindowFocus(view: View) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (true) {
            instrumentation.waitForIdleSync()
            var focused = false
            instrumentation.runOnMainSync { focused = view.hasWindowFocus() }
            if (focused) return
            assertTrue("The reader window never received input focus", SystemClock.uptimeMillis() < deadline)
            SystemClock.sleep(50)
        }
    }

    @Test fun longPressShowsPanelAndBackDismissesItWithoutLosingNativeSelectionActions() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var reader: TextView
            scenario.onActivity { activity ->
                reader = TextView(activity).apply {
                    textSize = 24f
                    setPadding(32, 32, 32, 32)
                    text = "El hombre rijoso discutía con todos."
                }
                DefinitionUi.attach(activity, reader, false, object : DefinitionUi.Delegate {
                    override fun openExternal(url: String) = Unit
                    override fun explainWithGemini(word: String) = Unit
                    override fun showError(message: String) = Unit
                })
                activity.findViewById<FrameLayout>(android.R.id.content).addView(reader,
                    FrameLayout.LayoutParams(-1, (200 * activity.resources.displayMetrics.density).toInt(), Gravity.TOP))
            }
            awaitWindowFocus(reader)
            PlatformNoteTap.holdOnText(instrumentation, reader, 11)
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertEquals("rijoso", reader.text.subSequence(reader.selectionStart, reader.selectionEnd).toString())
                assertNotNull("The selected word must show its dictionary panel", activity.findViewById<FrameLayout>(android.R.id.content)
                    .findViewWithTag<View>("automatic-dictionary-panel"))
            }
            awaitWindowFocus(reader)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertNull("Back must dismiss the dictionary", activity.findViewById<FrameLayout>(android.R.id.content)
                    .findViewWithTag<View>("automatic-dictionary-panel"))
                assertTrue("Back must clear the actual word selection", reader.selectionStart == reader.selectionEnd || reader.selectionStart < 0 || reader.selectionEnd < 0)
                assertFalse("Back must not close the reader window", activity.isFinishing)
            }
        }
    }

    @Test fun windowBackDispatchClearsSelectionAndAllowsSelectingAgain() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var reader: TextView
            lateinit var previous: android.view.Window.Callback
            scenario.onActivity { activity ->
                previous = activity.window.callback
                reader = TextView(activity).apply {
                    textSize = 24f
                    setPadding(32, 32, 32, 32)
                    text = "El hombre rijoso discutía con todos."
                }
                DefinitionUi.attach(activity, reader, false, object : DefinitionUi.Delegate {
                    override fun openExternal(url: String) = Unit
                    override fun explainWithGemini(word: String) = Unit
                    override fun showError(message: String) = Unit
                })
                activity.findViewById<FrameLayout>(android.R.id.content).addView(reader,
                    FrameLayout.LayoutParams(-1, (200 * activity.resources.displayMetrics.density).toInt(), Gravity.TOP))
            }
            repeat(2) {
                awaitWindowFocus(reader)
                PlatformNoteTap.holdOnText(instrumentation, reader, 11)
                awaitWindowFocus(reader)
                scenario.onActivity { activity ->
                    val root = activity.findViewById<FrameLayout>(android.R.id.content)
                    assertNotNull(root.findViewWithTag<View>("automatic-dictionary-panel"))
                    val callback = activity.window.callback
                    assertTrue(callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
                    assertTrue(callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
                    assertNull(root.findViewWithTag<View>("automatic-dictionary-panel"))
                    assertTrue(reader.selectionStart == reader.selectionEnd || reader.selectionStart < 0 || reader.selectionEnd < 0)
                    assertFalse(activity.isFinishing)
                }
            }
            scenario.onActivity { activity ->
                activity.findViewById<FrameLayout>(android.R.id.content).removeView(reader)
                assertSame(previous, activity.window.callback)
            }
        }
    }

    @Test fun displaysReturnedDefinitionAndDiscardsItOnClear() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var dictionary: AutomaticDictionary
            scenario.onActivity { activity ->
                dictionary = AutomaticDictionary(activity) {
                    DictionaryLookup.Entry("Que tiende a reñir.", "https://es.wiktionary.org/wiki/rijoso")
                }
                dictionary.update("rijoso")
            }
            var shown = false
            repeat(40) {
                if (!shown) {
                    SystemClock.sleep(100)
                    instrumentation.waitForIdleSync()
                    scenario.onActivity { activity ->
                        val panel = activity.findViewById<FrameLayout>(android.R.id.content)
                            .findViewWithTag<android.widget.LinearLayout>("automatic-dictionary-panel")
                        val result = (panel.getChildAt(1) as android.widget.ScrollView).getChildAt(0) as TextView
                        shown = result.text.toString() == "Que tiende a reñir."
                    }
                }
            }
            assertTrue("Dictionary response must be rendered", shown)
            scenario.onActivity { activity ->
                dictionary.clear()
                assertNull(activity.findViewById<FrameLayout>(android.R.id.content)
                    .findViewWithTag<View>("automatic-dictionary-panel"))
            }
        }
    }
}
