package com.javierrb35.bibliotecaia.ui

import android.widget.EditText
import android.widget.ImageButton
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.chip.ChipGroup
import com.javierrb35.bibliotecaia.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.junit.runner.RunWith

/** Library UX regressions: preserve user context, keep essential actions reachable. */
@RunWith(AndroidJUnit4::class)
class LibraryHomeUxDeviceTest {
    @Test fun searchProjectionIncludesRelationsAndChangesWithoutOriginals() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context,
            com.javierrb35.bibliotecaia.data.AppDatabase::class.java).build()
        try {
            val book = com.javierrb35.bibliotecaia.data.BookEntity("search-test", "Cien años",
                "García Márquez", com.javierrb35.bibliotecaia.data.BookFormat.EPUB,
                "original.epub", "", "a".repeat(64), 1, 1)
            db.bookDao().insert(book)
            db.categoryDao().insert(com.javierrb35.bibliotecaia.data.CategoryEntity("c","Literatura"))
            db.tagDao().insert(com.javierrb35.bibliotecaia.data.TagEntity("t","Realismo mágico"))
            db.collectionDao().insert(com.javierrb35.bibliotecaia.data.CollectionEntity("l","Clásicos",1))
            db.refsDao().addBookCategory(com.javierrb35.bibliotecaia.data.BookCategoryCrossRef(book.id,"c"))
            db.refsDao().addBookTag(com.javierrb35.bibliotecaia.data.BookTagCrossRef(book.id,"t"))
            db.refsDao().addCollectionBook(com.javierrb35.bibliotecaia.data.CollectionBookCrossRef("l",book.id))
            db.synopsisDao().save(com.javierrb35.bibliotecaia.data.BookSynopsisEntity(book.id,
                "Historia de una familia", "manual", 1, true))
            val document = db.bookDao().searchDocuments().first().single()
            assertEquals("Literatura",document.categories)
            assertEquals("Realismo mágico",document.tags)
            assertEquals("Clásicos",document.collections)
            assertEquals("l",document.collectionIds)
            val indexed = LibrarySearch.index(document,false)
            assertEquals(listOf(book.id),LibrarySearch.search(listOf(indexed),"garcia familia","ALL",false,"l",
                true,setOf(book.contentHash),LibrarySearch.Filters()).books.map { it.id })
            db.synopsisDao().save(com.javierrb35.bibliotecaia.data.BookSynopsisEntity(book.id,
                "Nuevo argumento", "manual", 2, true))
            assertEquals("Nuevo argumento",db.bookDao().searchDocuments().first().single().synopsis)
        } finally { db.close() }
    }

    @Test
    fun searchAndReadingShelfSurviveActivityRecreation() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                activity.findViewById<EditText>(R.id.txtSearch).setText("Mi libro")
                activity.findViewById<ChipGroup>(R.id.chipShelves).check(R.id.chipReading)
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertEquals("Mi libro", activity.findViewById<EditText>(R.id.txtSearch).text.toString())
                assertEquals(R.id.chipReading, activity.findViewById<ChipGroup>(R.id.chipShelves).checkedChipId)
            }
        } finally {
            scenario.close()
        }
    }

    /** Revisión UX 1.0: leaving the search restores tabs and shelves, and Back does not close the app. */
    @Test
    fun backLeavesSearchAndRestoresTabsInsteadOfClosingTheApp() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                fun view(id: Int) = activity.findViewById<android.view.View>(id)
                val search = activity.findViewById<EditText>(R.id.txtSearch)
                org.junit.Assert.assertFalse("The search field must not take focus on launch", search.hasFocus())
                org.junit.Assert.assertTrue(view(R.id.libraryQuickActions).isShown)
                search.requestFocus()
                search.setText("tolkien")
                assertEquals(android.view.View.GONE, view(R.id.libraryQuickActions).visibility)
                assertEquals(android.view.View.GONE, view(R.id.scrollShelves).visibility)
                activity.onBackPressedDispatcher.onBackPressed()
                org.junit.Assert.assertFalse(activity.isFinishing)
                assertEquals("", search.text.toString())
                org.junit.Assert.assertFalse(search.hasFocus())
                assertEquals(android.view.View.VISIBLE, view(R.id.libraryQuickActions).visibility)
                assertEquals(android.view.View.VISIBLE, view(R.id.scrollShelves).visibility)
                // An empty focused field is also left with Back, without closing the app.
                search.requestFocus()
                assertEquals(android.view.View.GONE, view(R.id.libraryQuickActions).visibility)
                activity.onBackPressedDispatcher.onBackPressed()
                org.junit.Assert.assertFalse(activity.isFinishing)
                assertEquals(android.view.View.VISIBLE, view(R.id.libraryQuickActions).visibility)
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun newReadingShelfLabelsAndSelectionSurviveRecreation() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                assertEquals("Sin empezar", activity.findViewById<com.google.android.material.chip.Chip>(R.id.chipPending).text.toString())
                assertEquals("Quiero leer", activity.findViewById<com.google.android.material.chip.Chip>(R.id.chipWantToRead).text.toString())
                assertEquals("Leído", activity.findViewById<com.google.android.material.chip.Chip>(R.id.chipFinished).text.toString())
                activity.findViewById<ChipGroup>(R.id.chipShelves).check(R.id.chipWantToRead)
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertEquals(R.id.chipWantToRead, activity.findViewById<ChipGroup>(R.id.chipShelves).checkedChipId)
            }
        } finally { scenario.close() }
    }

    @Test
    fun selectionUsesCardShadingAndRecycledCardsResetInBothLayouts() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val book = com.javierrb35.bibliotecaia.data.BookEntity("select-a", "Libro A", null,
                    com.javierrb35.bibliotecaia.data.BookFormat.EPUB, "a.epub", "", "a".repeat(64), 1, 1)
                val other = book.copy(id = "select-b", title = "Libro B")
                var longPressed = ""
                val adapter = BookAdapter(onLongClick = { longPressed = it.id }) {}
                val parent = androidx.recyclerview.widget.RecyclerView(activity)
                adapter.submit(listOf(book, other))
                for (mode in LibraryViewMode.entries) {
                    val grid = mode == LibraryViewMode.GRID
                    adapter.showSelection(emptySet())
                    longPressed = ""
                    parent.layoutManager = if (grid)
                        androidx.recyclerview.widget.GridLayoutManager(activity, 2)
                    else androidx.recyclerview.widget.LinearLayoutManager(activity)
                    adapter.mode = mode
                    val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
                    adapter.onBindViewHolder(holder, 0)
                    val card = holder.itemView as com.google.android.material.card.MaterialCardView
                    val normal = card.cardBackgroundColor.defaultColor
                    card.performLongClick()
                    assertEquals(book.id, longPressed)
                    adapter.showSelection(setOf(book.id))
                    adapter.onBindViewHolder(holder, 0)
                    org.junit.Assert.assertTrue(card.isSelected)
                    org.junit.Assert.assertFalse(card.isCheckable)
                    assertNotEquals(normal, card.cardBackgroundColor.defaultColor)
                    adapter.onBindViewHolder(holder, 1)
                    org.junit.Assert.assertFalse(card.isSelected)
                    assertEquals(normal, card.cardBackgroundColor.defaultColor)
                    adapter.onViewRecycled(holder)
                }
            }
        } finally { scenario.close() }
    }


    @Test
    fun cardsShowOriginalYearEditionFallbackAndUnknownInEveryView() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val base = com.javierrb35.bibliotecaia.data.BookEntity("year-a", "Libro A", "Autor",
                    com.javierrb35.bibliotecaia.data.BookFormat.EPUB, "a.epub", "", "a".repeat(64), 1, 1)
                val dated = base.copy(originalPublicationYear = 1605, publicationYear = 2024)
                val edition = base.copy(id = "year-b", publicationYear = 1984, favorite = true)
                val unknown = base.copy(id = "year-c")
                val adapter = BookAdapter {}
                val parent = androidx.recyclerview.widget.RecyclerView(activity)
                val availability = " · " + activity.getString(R.string.central_not_downloaded)
                for (mode in LibraryViewMode.entries) {
                    parent.layoutManager = if (mode == LibraryViewMode.GRID)
                        androidx.recyclerview.widget.GridLayoutManager(activity, 2)
                    else androidx.recyclerview.widget.LinearLayoutManager(activity)
                    adapter.mode = mode
                    adapter.submit(listOf(dated, edition, unknown))
                    val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
                    adapter.onBindViewHolder(holder, 0)
                    assertEquals("1605" + availability, holder.format.text.toString())
                    org.junit.Assert.assertFalse(holder.itemView.contentDescription.toString().contains("EPUB"))
                    adapter.onBindViewHolder(holder, 1)
                    assertEquals("1984  ★" + availability, holder.format.text.toString())
                    adapter.onBindViewHolder(holder, 2)
                    // An unknown year takes no room: the line starts with what is known.
                    assertEquals(availability.removePrefix(" · "), holder.format.text.toString())
                    assertEquals("Sin empezar", holder.progressText.text.toString())
                    // Revisión UX 1.0: a book already opened without downloading it is not «Sin empezar».
                    adapter.submit(listOf(dated, edition, unknown.copy(publicationYear = 1900, lastOpenedAt = 5L),
                        unknown.copy(id = "year-d", progress = 0.42f, lastOpenedAt = 5L)))
                    adapter.onBindViewHolder(holder, 2)
                    assertEquals("1900" + availability, holder.format.text.toString())
                    assertEquals("Empezado", holder.progressText.text.toString())
                    adapter.onBindViewHolder(holder, 3)
                    assertEquals("42 % leído", holder.progressText.text.toString())
                    adapter.onViewRecycled(holder)
                }
            }
        } finally { scenario.close() }
    }

    @Test
    fun cardsShowReadingJournalStarsOnlyWhenRatedInEveryView() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val rated = com.javierrb35.bibliotecaia.data.BookEntity("stars-a", "Libro A", "Autor",
                    com.javierrb35.bibliotecaia.data.BookFormat.EPUB, "a.epub", "", "a".repeat(64), 1, 1,
                    favorite = true, originalPublicationYear = 1605)
                val unrated = rated.copy(id = "stars-b", contentHash = "b".repeat(64), favorite = false)
                // Rated only on another edition of the same work: the card still shows it.
                val edition = rated.copy(id = "stars-c", contentHash = "c".repeat(64), favorite = false)
                val adapter = BookAdapter {}
                var payloadUpdates = 0
                var resets = 0
                adapter.registerAdapterDataObserver(object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
                    override fun onChanged() { resets++ }
                    override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                        if (payload != null) payloadUpdates += itemCount
                    }
                })
                val parent = androidx.recyclerview.widget.RecyclerView(activity)
                val availability = " · " + activity.getString(R.string.central_not_downloaded)
                adapter.submit(listOf(rated, unrated), mapOf(unrated.id to listOf(unrated, edition)))
                adapter.showRatings(mapOf(rated.contentHash to 9, edition.contentHash to 6))
                assertEquals(2, payloadUpdates)
                for (mode in LibraryViewMode.entries) {
                    parent.layoutManager = if (mode == LibraryViewMode.GRID)
                        androidx.recyclerview.widget.GridLayoutManager(activity, 2)
                    else androidx.recyclerview.widget.LinearLayoutManager(activity)
                    adapter.mode = mode
                    val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
                    adapter.onBindViewHolder(holder, 0)
                    assertEquals("1605  ★ · ★★★★½" + availability, holder.format.text.toString())
                    org.junit.Assert.assertTrue(holder.itemView.contentDescription.toString()
                        .contains("valoración 4,5 de 5"))
                    adapter.onBindViewHolder(holder, 1)
                    assertEquals("1605 · ★★★" + availability, holder.format.text.toString())
                    adapter.onViewRecycled(holder)
                }
                // Deleting the rating refreshes only that card, without a full reset.
                val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
                adapter.onBindViewHolder(holder, 0)
                payloadUpdates = 0
                resets = 0
                adapter.showRatings(mapOf(edition.contentHash to 6))
                assertEquals(1, payloadUpdates)
                assertEquals(0, resets)
                adapter.onBindViewHolder(holder, 0, mutableListOf<Any>("book_rating"))
                assertEquals("1605  ★" + availability, holder.format.text.toString())
                adapter.onViewRecycled(holder)
            }
        } finally { scenario.close() }
    }

    @Test
    fun catalogueAndCoverUpdatesPreserveCardClickAndDoNotInvalidateAllRows() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val book = com.javierrb35.bibliotecaia.data.BookEntity("stable-a", "Libro A", null,
                    com.javierrb35.bibliotecaia.data.BookFormat.EPUB, "a.epub", "", "a".repeat(64), 1, 1)
                val other = book.copy(id = "stable-b", title = "Libro B")
                var clicked = ""
                var resets = 0
                var payloadUpdates = 0
                val adapter = BookAdapter { clicked = it.id }
                adapter.registerAdapterDataObserver(object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
                    override fun onChanged() { resets++ }
                    override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                        if (payload != null) payloadUpdates += itemCount
                    }
                })
                val parent = androidx.recyclerview.widget.RecyclerView(activity).apply {
                    layoutManager = androidx.recyclerview.widget.GridLayoutManager(activity, 2)
                }
                adapter.submit(listOf(book, other))
                val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
                adapter.onBindViewHolder(holder, 0)
                adapter.submit(listOf(book.copy(), other.copy()))
                assertEquals(0, resets)
                adapter.refreshCovers()
                assertEquals(2, payloadUpdates)
                assertEquals(0, resets)
                holder.itemView.performClick()
                assertEquals(book.id, clicked)
                adapter.onViewRecycled(holder)
            }
        } finally { scenario.close() }
    }

    @Test
    fun contextualSelectionReplacesNormalChromeAndRestoresIt() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                fun view(id: Int) = activity.findViewById<android.view.View>(id)
                val recent = view(R.id.recentBookCard)
                recent.visibility = android.view.View.VISIBLE
                activity.renderSelectionChrome(1, 470, true)
                for (id in listOf(R.id.libraryNormalHeader, R.id.libraryQuickActions, R.id.mainNavigation))
                    assertEquals(android.view.View.GONE, view(id).visibility)
                for (id in listOf(R.id.bookSelectionBar, R.id.bookBatchActions, R.id.txtSearch, R.id.scrollShelves))
                    org.junit.Assert.assertTrue(view(id).isShown)
                org.junit.Assert.assertFalse(recent.isShown)
                assertEquals("1 seleccionado", activity.findViewById<android.widget.TextView>(R.id.txtSelectedBooks).text.toString())
                activity.renderSelectionChrome(470, 470, true)
                assertEquals("470 seleccionados", activity.findViewById<android.widget.TextView>(R.id.txtSelectedBooks).text.toString())
                assertEquals("Deseleccionar todos los resultados", view(R.id.btnSelectAllBooks).contentDescription.toString())
                // A background update during selection must not be overwritten by exit.
                recent.visibility = android.view.View.GONE
                activity.renderSelectionChrome(0, 470, false)
                for (id in listOf(R.id.libraryNormalHeader, R.id.libraryQuickActions, R.id.mainNavigation))
                    org.junit.Assert.assertTrue(view(id).isShown)
                for (id in listOf(R.id.bookSelectionBar, R.id.bookBatchActions))
                    assertEquals(android.view.View.GONE, view(id).visibility)
                assertEquals(android.view.View.GONE, recent.visibility)
            }
        } finally { scenario.close() }
    }

    @Test
    fun contextualActionsDistinguishDownloadGlobalDeletionAndLocalRemoval() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val primary = activity.findViewById<android.widget.TextView>(R.id.btnBatchPrimary)
                val secondary = activity.findViewById<android.widget.TextView>(R.id.btnBatchSecondary)
                activity.renderSelectionChrome(2, 470, true)
                activity.renderBatchActions(true, true, true)
                assertEquals("Descargar", primary.text.toString())
                assertEquals("Descargar formato preferido al dispositivo", primary.contentDescription.toString())
                assertEquals("Quitar", secondary.text.toString())
                assertEquals("Quitar de mi biblioteca en este dispositivo", secondary.contentDescription.toString())
                org.junit.Assert.assertTrue(primary.isShown && secondary.isShown)
                assertEquals(primary.parent, secondary.parent)
                assertNotEquals(primary.currentTextColor, secondary.currentTextColor)
                activity.renderBatchActions(true, false, false)
                assertEquals(android.view.View.GONE, secondary.visibility)
                activity.renderBatchActions(false, false, false)
                assertEquals("Guardar en biblioteca", primary.text.toString())
                assertEquals("Retirar del dispositivo", secondary.text.toString())
                assertEquals(primary.currentTextColor, secondary.currentTextColor)
                org.junit.Assert.assertTrue(secondary.isShown)
                activity.renderSelectionChrome(0, 470, false)
                org.junit.Assert.assertFalse(secondary.isShown)
            }
        } finally { scenario.close() }
    }

    @Test
    fun compactHeaderKeepsImportAndViewSwitcherAccessible() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                assertNotNull(activity.findViewById<android.view.View>(R.id.btnImport))
                // Pantalla principal limpia: organizing, reading analysis, cataloguing and
                // missing originals live in Ajustes, not in the library header.
                for (moved in listOf("btnOrganize", "btnReadingAnalytics", "btnAutoCatalog", "btnMissingOriginals"))
                    org.junit.Assert.assertEquals(moved, 0,
                        activity.resources.getIdentifier(moved, "id", activity.packageName))
                assertNotNull(activity.findViewById<android.view.View>(R.id.btnSettings))
                assertNotNull(activity.findViewById<android.view.View>(R.id.recentBookCard))
                val switcher = activity.findViewById<ImageButton>(R.id.btnViewMode)
                val before = switcher.contentDescription.toString()
                switcher.performClick()
                assertNotEquals(before, switcher.contentDescription.toString())
                val second = switcher.contentDescription.toString()
                switcher.performClick()
                assertNotEquals(before, switcher.contentDescription.toString())
                assertNotEquals(second, switcher.contentDescription.toString())
                switcher.performClick()
                assertEquals(before, switcher.contentDescription.toString())
                val controls = activity.findViewById<ImageButton>(R.id.btnLibraryControls)
                controls.performClick()
                assertEquals(android.view.View.GONE, activity.findViewById<android.view.View>(R.id.libraryQuickActions).visibility)
                assertEquals(android.view.View.GONE, activity.findViewById<android.view.View>(R.id.librarySearchControls).visibility)
                org.junit.Assert.assertTrue(switcher.isShown)
                controls.performClick()
                org.junit.Assert.assertTrue(activity.findViewById<android.view.View>(R.id.txtSearch).isShown)
            }
        } finally {
            scenario.close()
        }
    }


    @Test fun verticalDragExpandsBothWaysWithoutMovingTheFirstBookDuringResize() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val density = activity.resources.displayMetrics.density
                fun dp(n: Int) = (n * density).toInt()
                // Exercise actual MotionEvents and RecyclerView layout with a
                // deterministic catalogue, independent of the owner's DB/Drive.
                val root = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                }
                val header = android.view.View(activity)
                val list = LibraryGestureRecyclerView(activity)
                val manager = androidx.recyclerview.widget.LinearLayoutManager(activity)
                list.layoutManager = manager
                var taps = 0
                var expansions = 0
                list.adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
                    override fun getItemCount() = 40
                    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int):
                        androidx.recyclerview.widget.RecyclerView.ViewHolder {
                        val row = android.widget.TextView(activity).apply {
                            layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(-1, dp(64))
                            setOnClickListener { taps++ }
                        }
                        return object : androidx.recyclerview.widget.RecyclerView.ViewHolder(row) {}
                    }
                    override fun onBindViewHolder(holder: androidx.recyclerview.widget.RecyclerView.ViewHolder, position: Int) {
                        (holder.itemView as android.widget.TextView).text = "Libro ${position + 1}"
                    }
                }
                root.addView(header, android.widget.LinearLayout.LayoutParams(-1, dp(180)))
                root.addView(list, android.widget.LinearLayout.LayoutParams(-1, 0, 1f))
                list.onVerticalDragStart = {
                    if (header.visibility != android.view.View.VISIBLE) false
                    else { expansions++; header.visibility = android.view.View.GONE; true }
                }
                fun layout() {
                    root.measure(
                        android.view.View.MeasureSpec.makeMeasureSpec(dp(320), android.view.View.MeasureSpec.EXACTLY),
                        android.view.View.MeasureSpec.makeMeasureSpec(dp(640), android.view.View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, dp(320), dp(640))
                }
                fun gesture(direction: Int, position: Int, expectScroll: Boolean) {
                    header.visibility = android.view.View.VISIBLE
                    manager.scrollToPositionWithOffset(position, 0)
                    layout()
                    val oldHeight = list.height
                    val first = manager.findFirstVisibleItemPosition()
                    val firstTop = manager.findViewByPosition(first)!!.top
                    val oldOffset = list.computeVerticalScrollOffset()
                    val oldExpansions = expansions
                    val down = android.os.SystemClock.uptimeMillis()
                    var tick = 0L
                    val y = dp(280).toFloat()
                    fun event(action: Int, distance: Int) {
                        val motion = android.view.MotionEvent.obtain(down, down + tick, action,
                            dp(100).toFloat(), y + direction * dp(distance), 0)
                        tick += 40
                        try { root.dispatchTouchEvent(motion) } finally { motion.recycle() }
                    }
                    event(android.view.MotionEvent.ACTION_DOWN, 0)
                    event(android.view.MotionEvent.ACTION_MOVE, 24)
                    layout()
                    assertEquals(oldExpansions + 1, expansions)
                    assertEquals(android.view.View.GONE, header.visibility)
                    org.junit.Assert.assertTrue(list.height > oldHeight)
                    assertEquals("Resize must keep the first visible item", first, manager.findFirstVisibleItemPosition())
                    assertEquals("Resize must not consume the header height as scrolling", firstTop,
                        manager.findViewByPosition(first)!!.top)
                    event(android.view.MotionEvent.ACTION_MOVE, 25)
                    event(android.view.MotionEvent.ACTION_MOVE, 105)
                    val moved = list.computeVerticalScrollOffset()
                    if (expectScroll) {
                        org.junit.Assert.assertTrue("Same gesture must continue in its original direction",
                            if (direction < 0) moved > oldOffset else moved < oldOffset)
                        org.junit.Assert.assertTrue("No jump from the old header height",
                            kotlin.math.abs(moved - oldOffset) <= dp(100))
                    } else assertEquals(oldOffset, moved)
                    event(android.view.MotionEvent.ACTION_CANCEL, 105)
                    assertEquals("Resize must not click a book", 0, taps)
                }
                gesture(-1, 0, true)   // swipe up / browse down from the first book
                gesture(1, 12, true)   // swipe down / browse up from the middle
                gesture(1, 0, false)   // upward catalogue boundary: the resize itself is still safe
            }
        } finally { scenario.close() }
    }

    /** 30/12/2026: back at the first book the controls return on their own, without the arrow. */
    @Test fun controlsHideWhileBrowsingAndReturnAtTheFirstBook() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val db = com.javierrb35.bibliotecaia.data.AppDatabase.get(context)
        // «En mi dispositivo» lists the books whose file exists; they are never opened here.
        val copy = java.io.File(context.cacheDir, "top-ui.epub").apply { writeText("x") }
        kotlinx.coroutines.runBlocking {
            db.backupDao().insertBooksIgnore((0 until 80).map { i ->
                com.javierrb35.bibliotecaia.data.BookEntity("top-ui-$i", "Vuelta arriba $i", "Autora",
                    com.javierrb35.bibliotecaia.data.BookFormat.EPUB, "Arriba $i.epub", copy.path,
                    "%064x".format(0x6000000 + i), 10L + i, i.toLong())
            })
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            fun list(activity: MainActivity) =
                activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerBooks)
            fun shown(activity: MainActivity) = listOf(R.id.libraryQuickActions, R.id.librarySearchControls)
                .map { activity.findViewById<android.view.View>(it).isShown }.distinct().single()
            fun waitFor(what: String, condition: (MainActivity) -> Boolean) {
                val end = android.os.SystemClock.elapsedRealtime() + 15_000
                var ok = false
                while (!ok && android.os.SystemClock.elapsedRealtime() < end) {
                    scenario.onActivity { ok = condition(it) }
                    if (!ok) android.os.SystemClock.sleep(100)
                }
                org.junit.Assert.assertTrue(what, ok)
            }
            fun still(activity: MainActivity) = !list(activity).isLayoutRequested &&
                list(activity).scrollState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE
            fun swipe(action: androidx.test.espresso.ViewAction) {
                androidx.test.espresso.Espresso.onView(
                    androidx.test.espresso.matcher.ViewMatchers.withId(R.id.recyclerBooks)).perform(action)
            }
            fun firstBookOnTop(activity: MainActivity) = !list(activity).canScrollVertically(-1) &&
                (list(activity).layoutManager as androidx.recyclerview.widget.LinearLayoutManager)
                    .findFirstCompletelyVisibleItemPosition() == 0
            waitFor("The books are listed") { (list(it).adapter?.itemCount ?: 0) >= 80 && list(it).childCount > 0 && still(it) }
            scenario.onActivity { org.junit.Assert.assertTrue(shown(it)) }

            swipe(androidx.test.espresso.action.ViewActions.swipeUp())
            waitFor("Browsing down hides the controls") { !shown(it) && still(it) }
            // Going back up without reaching the first book changes nothing.
            scenario.onActivity { list(it).scrollBy(0, 20 * list(it).height); list(it).scrollBy(0, -list(it).height) }
            waitFor("The list settles") { still(it) }
            scenario.onActivity {
                org.junit.Assert.assertTrue(list(it).canScrollVertically(-1))
                org.junit.Assert.assertFalse("Halfway up the controls stay hidden", shown(it))
                // Two rows from the start: the next real swipe arrives there.
                list(it).scrollToPosition(4)
            }
            waitFor("The list is near the start") { still(it) }
            var swipes = 0
            var top = false
            while (!top && swipes++ < 10) {
                swipe(androidx.test.espresso.action.ViewActions.swipeDown())
                waitFor("The swipe ends") { still(it) }
                scenario.onActivity { top = !list(it).canScrollVertically(-1) }
            }
            waitFor("The controls return at the first book, whole") { shown(it) && still(it) && firstBookOnTop(it) }

            // Pulling down again at the start must not hide them.
            swipe(androidx.test.espresso.action.ViewActions.swipeDown())
            waitFor("They stay at the start") { shown(it) && still(it) && firstBookOnTop(it) }

            // Hidden with the arrow at the start, they stay hidden until the list is pulled down.
            scenario.onActivity { it.findViewById<android.view.View>(R.id.btnLibraryControls).performClick() }
            waitFor("The arrow hides them") { !shown(it) && still(it) }
            swipe(androidx.test.espresso.action.ViewActions.swipeDown())
            waitFor("Pulling down at the start shows them") { shown(it) && still(it) && firstBookOnTop(it) }
        } finally {
            scenario.close()
            db.openHelper.writableDatabase.execSQL("DELETE FROM books WHERE id LIKE 'top-ui-%'")
            copy.delete()
        }
    }

    @Test fun queuedBatchDoesNotBlockLibraryAndSurvivesScreenRecreation() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val manager = androidx.work.WorkManager.getInstance(context)
        // A delayed work request represents a provider operation waiting in the
        // durable queue; no production library connection or files are touched.
        val work = androidx.work.OneTimeWorkRequestBuilder<LibraryBatchWorker>()
            .addTag(LibraryBatchQueue.TAG)
            .addTag(LibraryBatchQueue.ACTION + LibraryBatchAction.REMOVE.name)
            .addTag(LibraryBatchQueue.TOTAL + "4")
            .addTag(LibraryBatchQueue.ORDER + System.currentTimeMillis())
            .setInitialDelay(1, java.util.concurrent.TimeUnit.HOURS).build()
        manager.enqueue(work).result.get(5, java.util.concurrent.TimeUnit.SECONDS)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            fun assertUsable() {
                var visible = false
                repeat(60) {
                    scenario.onActivity { activity ->
                        visible = activity.findViewById<android.view.View>(R.id.bookBatchProgress).isShown
                        if (visible) {
                            org.junit.Assert.assertTrue(activity.findViewById<android.view.View>(R.id.btnImport).isEnabled)
                            org.junit.Assert.assertTrue(activity.findViewById<android.view.View>(R.id.btnCentralLibrary).isEnabled)
                            val search = activity.findViewById<EditText>(R.id.txtSearch)
                            search.setText("Otro libro")
                            assertEquals("Otro libro", search.text.toString())
                        }
                    }
                    if (visible) return
                    Thread.sleep(100)
                }
                org.junit.Assert.fail("Pending batch was not shown")
            }
            assertUsable()
            scenario.recreate()
            assertUsable()
        } finally {
            scenario.close()
            manager.cancelWorkById(work.id).result.get(5, java.util.concurrent.TimeUnit.SECONDS)
        }
    }
}
