package com.javierrb35.bibliotecaia.reader.epub

import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.view.Gravity
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.ui.MainActivity
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadiumReadingViewportDeviceTest {
    @Test fun actualWebViewObservationFollowsVisibleTextWithoutChangingSelectionScrollOrDom() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val loaded = CountDownLatch(1)
        lateinit var web: WebView
        var webCreated = false
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                scenario.onActivity { activity ->
                    web = WebView(activity).apply {
                        settings.javaScriptEnabled = true
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (url?.contains("chapter.xhtml") == true) loaded.countDown()
                            }
                        }
                    }
                    webCreated = true
                    activity.findViewById<FrameLayout>(android.R.id.content).addView(web,
                        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 600, Gravity.TOP))
                    val text = (1..40).joinToString("") { "<p>" + "Palabras visibles para lectura estimada. ".repeat(20) + "</p>" }
                    web.loadDataWithBaseURL("https://book.example/chapter.xhtml",
                        "<html><head><meta name='viewport' content='width=device-width'>" +
                            "<style>body{font-size:20px;line-height:1.4}p{margin:0 0 20px}</style></head><body>" +
                            text + "</body></html>", "text/html", "UTF-8", null)
                }
                assertTrue(loaded.await(15, TimeUnit.SECONDS))
                fun evaluate(script: String): String {
                    val answer = ArrayBlockingQueue<String>(1)
                    instrumentation.runOnMainSync { web.evaluateJavascript(script) { answer.offer(it) } }
                    return answer.poll(15, TimeUnit.SECONDS) ?: error("WebView query timed out")
                }
                evaluate("(function(){var r=document.createRange();var n=document.querySelector('p').firstChild;" +
                    "r.setStart(n,0);r.setEnd(n,8);var s=window.getSelection();s.removeAllRanges();s.addRange(r);return true;})()")
                val state = "JSON.stringify({x:scrollX,y:scrollY,selection:String(window.getSelection()),html:document.body.innerHTML})"
                val before = evaluate(state)
                val first = ReadiumReadingViewport.decode(evaluate(ReadiumReadingViewport.script()), "chapter.xhtml")
                assertNotNull("Visible words should produce a bounded estimate", first)
                assertEquals(before, evaluate(state))
                evaluate("(function(){window.scrollBy(0,700);return true;})()")
                val scrolled = evaluate(state)
                val second = ReadiumReadingViewport.decode(evaluate(ReadiumReadingViewport.script()), "chapter.xhtml")
                assertNotNull(second)
                assertTrue(requireNotNull(second).start > requireNotNull(first).start)
                assertEquals(scrolled, evaluate(state))
                evaluate("(function(){document.body.textContent='palabra '.repeat(3000);window.scrollTo(0,0);return true;})()")
                val large = evaluate(state)
                assertNull(ReadiumReadingViewport.decode(evaluate(ReadiumReadingViewport.script()), "chapter.xhtml"))
                assertEquals(large, evaluate(state))
            } finally {
                scenario.onActivity {
                    if (webCreated) {
                        (web.parent as? ViewGroup)?.removeView(web)
                        web.destroy()
                    }
                }
            }
        }
    }
}
