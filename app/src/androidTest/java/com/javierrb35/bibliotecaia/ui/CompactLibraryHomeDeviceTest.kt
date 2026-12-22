package com.javierrb35.bibliotecaia.ui

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.javierrb35.bibliotecaia.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Physical proportions and navigation contracts for the compact reading shortcut. */
@RunWith(AndroidJUnit4::class)
class CompactLibraryHomeDeviceTest {
    @Test
    fun continuationIsMiniatureAndLibraryOwnsTheFlexibleViewport() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                fun dp(value: Int) = (value * activity.resources.displayMetrics.density + .5f).toInt()

                val card = activity.findViewById<View>(R.id.recentBookCard)
                val thumb = activity.findViewById<View>(R.id.recentCoverThumb)
                val title = activity.findViewById<TextView>(R.id.txtRecentBook)
                val shelf = activity.findViewById<RecyclerView>(R.id.recyclerBooks)
                val shelfContainer = shelf.parent as View
                val params = shelfContainer.layoutParams as LinearLayout.LayoutParams

                assertEquals(dp(32), thumb.layoutParams.width)
                assertEquals(dp(44), thumb.layoutParams.height)
                assertTrue("Continuation must not impose a hero-card minimum height",
                    card.minimumHeight <= dp(56))
                assertEquals(1, title.maxLines)
                assertEquals(0, params.height)
                assertEquals(1f, params.weight, 0.01f)
                assertNotNull(activity.findViewById<View>(R.id.txtSearch))
                assertNotNull(activity.findViewById<View>(R.id.chipShelves))

                val dock = activity.findViewById<LinearLayout>(R.id.mainNavigation)
                assertEquals(4, dock.childCount)
                assertEquals(R.id.navLibrary, dock.getChildAt(0).id)
                assertEquals(R.id.navRead, dock.getChildAt(1).id)
                assertEquals(R.id.btnImport, dock.getChildAt(2).id)
                assertEquals(R.id.navKnowledge, dock.getChildAt(3).id)
                // Revisión UX 1.0, tanda 2: no label is split or cut («Conocimient/o», «En mi disposi…»);
                // they shrink on one line instead.
                for (i in 0 until dock.childCount) {
                    val label = (dock.getChildAt(i) as LinearLayout).getChildAt(1) as TextView
                    assertEquals(1, label.maxLines)
                    assertEquals(TextView.AUTO_SIZE_TEXT_TYPE_UNIFORM, label.autoSizeTextType)
                }
                for (id in listOf(R.id.btnDeviceLibrary, R.id.btnCentralLibrary)) {
                    val tab = activity.findViewById<TextView>(id)
                    assertEquals(1, tab.maxLines)
                    assertEquals(TextView.AUTO_SIZE_TEXT_TYPE_UNIFORM,
                        androidx.core.widget.TextViewCompat.getAutoSizeTextType(tab))
                }
            }
        } finally {
            scenario.close()
        }
    }
}
