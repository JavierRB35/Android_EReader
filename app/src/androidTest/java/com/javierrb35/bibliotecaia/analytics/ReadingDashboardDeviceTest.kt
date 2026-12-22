package com.javierrb35.bibliotecaia.analytics

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.*
import com.javierrb35.bibliotecaia.ui.MainActivity
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingDashboardDeviceTest {
    // Pantalla principal limpia (14/12/2026): the dashboard opens from Ajustes, not the library header.
    @Test fun dashboardOpensFromSettingsAndPeriodSurvivesRecreation() {
        ActivityScenario.launch(com.javierrb35.bibliotecaia.ui.SettingsActivity::class.java).use {
            // performClick: an update snackbar at the bottom may cover the button after scrollTo.
            onView(withText("Análisis de lectura")).perform(androidx.test.espresso.action.ViewActions.scrollTo(),
                object : androidx.test.espresso.ViewAction {
                    override fun getConstraints() = isEnabled()
                    override fun getDescription() = "performClick"
                    override fun perform(uiController: androidx.test.espresso.UiController, view: android.view.View) {
                        view.performClick()
                        uiController.loopMainThreadUntilIdle()
                    }
                })
            // The dashboard is a new activity; on slow CI emulators it may not be resumed yet.
            val until = android.os.SystemClock.uptimeMillis() + 10_000
            while (runCatching { onView(withContentDescription("Período")).check(matches(isDisplayed())) }.isFailure &&
                android.os.SystemClock.uptimeMillis() < until) android.os.SystemClock.sleep(100)
            onView(withContentDescription("Período")).check(matches(isDisplayed()))
            onView(withContentDescription("Período")).perform(click())
            onView(withText("Hoy")).perform(click())
            onView(withText("Hoy")).check(matches(isDisplayed()))
            onView(withContentDescription("Volver")).perform(click())
        }
        ActivityScenario.launch(ReadingDashboardActivity::class.java).use { scenario ->
            onView(withText("Hoy")).check(matches(isDisplayed()))
            scenario.recreate()
            onView(withText("Hoy")).check(matches(isDisplayed()))
            onView(withText("Limpiar")).perform(click())
            onView(withText("7 días")).check(matches(isDisplayed()))
            onView(withText("Filtros avanzados")).perform(click())
            onView(withText("Solo favoritos: No")).perform(click())
            onView(withText("Vistas guardadas")).perform(click())
            onView(withText("Guardar vista actual")).perform(click())
            val name = "Vista prueba-" + java.util.UUID.randomUUID().toString().take(8)
            onView(isAssignableFrom(android.widget.EditText::class.java)).perform(
                androidx.test.espresso.action.ViewActions.replaceText(name),
                androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
            onView(withText("Guardar")).perform(click())
            onView(withText("Limpiar")).perform(click())
            onView(withText("Vistas guardadas")).perform(click())
            onView(withText(name)).perform(click())
            onView(withText("Aplicar")).perform(click())
            scenario.recreate()
            onView(withText("Filtros avanzados")).perform(click())
            onView(withText("Solo favoritos: Sí")).check(matches(isDisplayed()))
            onView(withText("Cerrar")).perform(click())
            onView(withText("Vistas guardadas")).perform(click())
            onView(withText(name)).perform(click())
            onView(withText("Eliminar")).perform(click())
            onView(withText("Limpiar")).perform(click())
        }
    }

    @Test fun bookShortcutDoesNotOverrideSelectionAfterRecreation() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("reading_dashboard", android.content.Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        val hash = "f".repeat(64)
        try {
            prefs.edit().clear().commit()
            val intent = android.content.Intent(context, ReadingDashboardActivity::class.java)
                .putExtra("book_hash", hash)
            ActivityScenario.launch<ReadingDashboardActivity>(intent).use { scenario ->
                onView(withText("Libro seleccionado")).check(matches(isDisplayed()))
                onView(withText("Libro seleccionado")).perform(click())
                onView(withText("Todos los libros")).perform(click())
                onView(withText("Todos los libros")).check(matches(isDisplayed()))
                scenario.recreate()
                onView(withText("Todos los libros")).check(matches(isDisplayed()))
                org.junit.Assert.assertEquals("", prefs.getString("book", null))
            }
        } finally {
            // Only these tests' dashboard settings are touched; keep other tests' saved views.
            val editor = prefs.edit().clear()
            before.forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            editor.commit()
        }
    }

    @Test fun bibliographicEditorSavesExplicitLanguageAndEra() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val db = com.javierrb35.bibliotecaia.data.AppDatabase.get(context)
        val hash = java.util.UUID.randomUUID().toString().replace("-", "") +
            java.util.UUID.randomUUID().toString().replace("-", "")
        val profile = com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile(hash)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                var opening: kotlinx.coroutines.Job? = null
                scenario.onActivity { activity ->
                    opening = ReadingBibliographyDialog.show(activity, db, listOf(hash to "Obra de prueba"), hash) {}
                }
                kotlinx.coroutines.runBlocking { requireNotNull(opening).join() }
                onView(withHint("Idioma")).perform(androidx.test.espresso.action.ViewActions.replaceText("Español"),
                    androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
                onView(withHint("Época")).perform(androidx.test.espresso.action.ViewActions.replaceText("Siglo XIX"),
                    androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
                onView(withText("Guardar")).perform(click())
                var saved: com.javierrb35.bibliotecaia.data.ReadingAnalyticsEdit? = null
                kotlinx.coroutines.runBlocking {
                    repeat(50) {
                        if (saved == null) {
                            saved = db.readingAnalyticsEditDao().find(profile.id)
                            if (saved == null) kotlinx.coroutines.delay(100)
                        }
                    }
                }
                org.junit.Assert.assertNotNull("Profile must be committed", saved)
                val value = com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile.decode(requireNotNull(saved).payload)
                org.junit.Assert.assertEquals("Español", value.language)
                org.junit.Assert.assertEquals("Siglo XIX", value.era)
            }
        } finally {
            kotlinx.coroutines.runBlocking {
                val old = db.readingAnalyticsEditDao().find(profile.id)
                if (old != null) db.readingAnalyticsEditDao().change(profile.id, "BOOK_PROFILE",
                    profile.copy(deleted = true).encode(), "test-cleanup", old)
            }
        }
    }

    @Test fun localHoursRemainSelectedAfterRecreation() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("reading_dashboard", android.content.Context.MODE_PRIVATE)
        val previous = prefs.getString("dimensions", null)
        prefs.edit().putString("dimensions", ReadingDimensions(hours = setOf(1)).encode()).commit()
        try {
            ActivityScenario.launch(ReadingDashboardActivity::class.java).use { scenario ->
                repeat(2) { round ->
                    if (round == 1) scenario.recreate()
                    onView(withText("Horas del día")).perform(click())
                    onView(withText("01:00–02:00")).check(matches(isChecked()))
                    onView(withText("00:00–01:00")).check(matches(org.hamcrest.Matchers.not(isChecked())))
                    onView(withText("Cancelar")).perform(click())
                }
            }
        } finally {
            if (previous == null) prefs.edit().remove("dimensions").commit()
            else prefs.edit().putString("dimensions", previous).commit()
        }
    }

    @Test fun chartTableDrillDownAndSavedViewSurviveNewLaunch() {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("reading_dashboard", android.content.Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        val db = com.javierrb35.bibliotecaia.data.AppDatabase.get(context)
        val token = java.util.UUID.randomUUID().toString()
        val hash = token.replace("-", "") + java.util.UUID.randomUUID().toString().replace("-", "")
        val otherHash = "0".repeat(32) + token.replace("-", "")
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now(zone)
        val day = today.minusDays(2)
        val secondDay = today.minusDays(1)
        val formatter = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")
        val dateLabel = day.format(formatter)
        fun event(suffix: String, book: String, date: java.time.LocalDate, seconds: Long) =
            com.javierrb35.bibliotecaia.data.ReadingActivityEntity(
                "$token-$suffix", "$token-$suffix", book, "dashboard-test",
                date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
                date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli() + seconds * 1000,
                zone.id, "MANUAL")
        val rows = listOf(event("one", hash, day, 60), event("two", hash, secondDay, 120),
            event("other", otherHash, day, 240))
        val label = "$dateLabel · 1 min 0 s"
        val chartDescription = secondDay.format(formatter) + ": 2 min 0 s"
        // «Por libro» shows the name and its time in separate columns of the same row.
        val bookLabel = "Obra sin ficha · " + hash.take(12)
        val bookTime = "1 min 0 s"
        val savedName = "C07-" + token.take(8)
        val tablet = androidx.test.platform.app.InstrumentationRegistry.getArguments()
            .getString("dashboardTablet") == "true"
        fun captureTablet(label: String, scenario: ActivityScenario<ReadingDashboardActivity>, target: org.hamcrest.Matcher<android.view.View>? = null) {
            if (!tablet) return
            if (target != null) {
                scenario.onActivity { activity ->
                    fun find(view: android.view.View): android.view.View? {
                        if (target.matches(view)) return view
                        if (view is android.view.ViewGroup) for (i in 0 until view.childCount) {
                            find(view.getChildAt(i))?.let { return it }
                        }
                        return null
                    }
                    val view = requireNotNull(find(activity.window.decorView))
                    var parent = view.parent
                    while (parent != null && parent !is android.widget.ScrollView) parent = parent.parent
                    val scroll = requireNotNull(parent as? android.widget.ScrollView)
                    org.junit.Assert.assertTrue("Capture target must be measured", view.width > 0 && view.height > 0)
                    val childLocation = IntArray(2); val scrollLocation = IntArray(2)
                    view.getLocationOnScreen(childLocation); scroll.getLocationOnScreen(scrollLocation)
                    scroll.scrollTo(0, (scroll.scrollY + childLocation[1] - scrollLocation[1] -
                        (scroll.height / 4) + view.height / 2).coerceAtLeast(0))
                }
                onView(target).check(matches(isCompletelyDisplayed()))
            }
            // Wait for two frame callbacks so a screenshot cannot reuse the previous scroll frame.
            val frame = java.util.concurrent.CountDownLatch(1)
            scenario.onActivity { activity ->
                val decor = activity.window.decorView
                decor.postOnAnimation { decor.postOnAnimation { frame.countDown() } }
            }
            org.junit.Assert.assertTrue("Timed out waiting for tablet frame", frame.await(5, java.util.concurrent.TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            if (target != null) onView(target).check(matches(isCompletelyDisplayed()))
            var image: android.graphics.Bitmap? = null
            val copied = java.util.concurrent.CountDownLatch(1)
            var copyResult = -1
            scenario.onActivity { activity ->
                val decor = activity.window.decorView
                val bitmap = android.graphics.Bitmap.createBitmap(decor.width, decor.height, android.graphics.Bitmap.Config.ARGB_8888)
                image = bitmap
                android.view.PixelCopy.request(activity.window, bitmap, { result ->
                    copyResult = result
                    copied.countDown()
                }, android.os.Handler(android.os.Looper.getMainLooper()))
            }
            org.junit.Assert.assertTrue("Window capture timeout", copied.await(5, java.util.concurrent.TimeUnit.SECONDS))
            org.junit.Assert.assertEquals(android.view.PixelCopy.SUCCESS, copyResult)
            val captured = requireNotNull(image)
            android.util.Log.i("ReadingDashboardQA", "Window capture $label: ${captured.width}x${captured.height}")
            try {
                java.io.File(context.filesDir, "qa-dashboard-$label.png").outputStream().use { out ->
                    org.junit.Assert.assertTrue(captured.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out))
                }
            } finally { captured.recycle() }
        }
        fun verifyTabletControls(scenario: ActivityScenario<ReadingDashboardActivity>) {
            if (!tablet) return
            scenario.onActivity { activity ->
                val width = activity.resources.configuration.screenWidthDp
                org.junit.Assert.assertTrue("Expected tablet viewport >= 600dp, got $width", width >= 600)
                fun find(view: android.view.View, description: String): android.view.View? {
                    if (view.contentDescription?.toString() == description) return view
                    if (view is android.view.ViewGroup) for (i in 0 until view.childCount) {
                        find(view.getChildAt(i), description)?.let { return it }
                    }
                    return null
                }
                val controls = listOf("Período", "Libro", "Modalidad", "Filtros avanzados", "Horas del día", "Vistas guardadas")
                    .map { requireNotNull(find(activity.window.decorView, it)) as android.widget.TextView }
                val parents = controls.chunked(2).map { pair ->
                    val left = pair[0]; val right = pair[1]
                    org.junit.Assert.assertSame("Filter controls should share a row", left.parent, right.parent)
                    org.junit.Assert.assertTrue(left.parent is android.widget.LinearLayout)
                    val row = left.parent as android.widget.LinearLayout
                    org.junit.Assert.assertEquals(android.widget.LinearLayout.HORIZONTAL, row.orientation)
                    org.junit.Assert.assertTrue(left.width > 0 && right.width > 0)
                    org.junit.Assert.assertTrue("Unequal filter columns", kotlin.math.abs(left.width - right.width) <= 1)
                    val a = android.graphics.Rect(); val b = android.graphics.Rect()
                    org.junit.Assert.assertTrue("Left control clipped or invisible", left.getGlobalVisibleRect(a))
                    org.junit.Assert.assertTrue("Right control clipped or invisible", right.getGlobalVisibleRect(b))
                    org.junit.Assert.assertEquals(left.width, a.width())
                    org.junit.Assert.assertEquals(right.width, b.width())
                    org.junit.Assert.assertTrue("Overlapping filter columns", a.right <= b.left || b.right <= a.left)
                    pair.forEach { control ->
                        val layout = requireNotNull(control.layout)
                        for (line in 0 until layout.lineCount)
                            org.junit.Assert.assertEquals("Truncated filter label", 0, layout.getEllipsisCount(line))
                    }
                    row
                }
                org.junit.Assert.assertEquals("Three distinct filter rows", 3, parents.distinct().size)
                android.util.Log.i("ReadingDashboardQA", "Tablet widthDp=$width; three equal filter rows verified")
            }
        }
        fun awaitText(scenario: ActivityScenario<ReadingDashboardActivity>, expected: String) {
            fun contains(view: android.view.View): Boolean {
                if (view is android.widget.TextView && view.text.toString() == expected) return true
                return view is android.view.ViewGroup &&
                    (0 until view.childCount).any { contains(view.getChildAt(it)) }
            }
            repeat(100) {
                var found = false
                scenario.onActivity { found = contains(it.window.decorView) }
                if (found) return
                android.os.SystemClock.sleep(100)
            }
            org.junit.Assert.fail("Dashboard did not render: $expected")
        }
        fun tapText(value: String) = onView(withText(value)).perform(
            androidx.test.espresso.action.ViewActions.scrollTo(), click())
        try {
            prefs.edit().clear().putString("period", "WEEK").putString("mode", "MANUAL")
                .putString("chart", "true").commit()
            kotlinx.coroutines.runBlocking { db.readingActivityDao().record(rows) }
            val intent = android.content.Intent(context, ReadingDashboardActivity::class.java)
                .putExtra("book_hash", hash)
            ActivityScenario.launch<ReadingDashboardActivity>(intent).use { scenario ->
                awaitText(scenario, "3 min 0 s")
                // The chart opens on its highest column: the second day, with two minutes.
                awaitText(scenario, secondDay.format(formatter) + " · 2 min 0 s")
                verifyTabletControls(scenario)
                captureTablet("filters", scenario)
                // Weekday and hour charts share the class; the description names the period chart.
                val chart = org.hamcrest.Matchers.allOf(isAssignableFrom(ColumnChartView::class.java),
                    withContentDescription(org.hamcrest.Matchers.containsString("actividad por período")))
                onView(chart).check(matches(withContentDescription(
                    org.hamcrest.Matchers.containsString(chartDescription))))
                if (tablet) {
                    captureTablet("chart", scenario, chart)
                }
                tapText("Ver como tabla")
                onView(chart).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
                awaitText(scenario, label)
                if (tablet) {
                    captureTablet("table", scenario, withText(label))
                }
                // Drill into the precise date while keeping the book and modality filters.
                onView(org.hamcrest.Matchers.allOf(withText("Ver período"),
                    withParent(hasDescendant(withText(label)))))
                    .perform(androidx.test.espresso.action.ViewActions.scrollTo(), click())
                awaitText(scenario, bookLabel); awaitText(scenario, bookTime)
                org.junit.Assert.assertEquals("CUSTOM", prefs.getString("period", null))
                org.junit.Assert.assertEquals(day.toString(), prefs.getString("from", null))
                org.junit.Assert.assertEquals(day.plusDays(1).toString(), prefs.getString("until", null))
                // Remove the book filter, then select the book via the real results row.
                // The filter button and the «Por libro» row share this text; address the button.
                onView(withContentDescription("Libro")).perform(
                    androidx.test.espresso.action.ViewActions.scrollTo(), click())
                onView(withText("Todos los libros")).perform(click())
                awaitText(scenario, bookLabel); awaitText(scenario, bookTime)
                tapText(bookLabel)
                org.junit.Assert.assertEquals(hash, prefs.getString("book", null))
                awaitText(scenario, "Ver como gráfico")
                tapText("Vistas guardadas")
                onView(withText("Guardar vista actual")).perform(click())
                onView(isAssignableFrom(android.widget.EditText::class.java)).perform(
                    androidx.test.espresso.action.ViewActions.replaceText(savedName),
                    androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
                onView(withText("Guardar")).perform(click())
                tapText("Limpiar")
            }
            // Launch a new Activity, not only a recreation of its saved instance.
            ActivityScenario.launch(ReadingDashboardActivity::class.java).use { scenario ->
                tapText("Vistas guardadas")
                onView(withText(savedName)).perform(click())
                onView(withText("Aplicar")).perform(click())
                awaitText(scenario, bookLabel); awaitText(scenario, bookTime)
                awaitText(scenario, "Ver como gráfico")
                org.junit.Assert.assertEquals(hash, prefs.getString("book", null))
                org.junit.Assert.assertEquals("MANUAL", prefs.getString("mode", null))
                org.junit.Assert.assertEquals("CUSTOM", prefs.getString("period", null))
                org.junit.Assert.assertEquals("false", prefs.getString("chart", null))
            }
        } finally {
            // Only delete the synthetic IDs created by this test, never existing activity.
            kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                rows.forEach { row ->
                    db.openHelper.writableDatabase.execSQL("DELETE FROM reading_activity WHERE id = ?", arrayOf<Any>(row.id))
                }
            }
            val editor = prefs.edit().clear()
            before.forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            editor.commit()
        }
    }

    @Test fun voluntaryHistoryDialogPreservesUnknownDatesAndManualTime() {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context,
            com.javierrb35.bibliotecaia.data.AppDatabase::class.java).build()
        val hash = java.util.UUID.randomUUID().toString().replace("-", "") +
            java.util.UUID.randomUUID().toString().replace("-", "")
        val title = "Obra C08"
        val choices = listOf(hash to title)
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now(zone)
        val day = today.minusDays(2)
        val scope = ReadingDashboardView.Scope(
            ReadingDashboardFacts.Window(today.minusDays(6), today.plusDays(1)),
            null, ReadingDashboardView.Mode.READING)
        fun dialogText(value: String) = onView(withText(value))
            .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
        fun awaitDialog(value: String) {
            repeat(100) {
                if (runCatching { dialogText(value).check(matches(isDisplayed())) }.isSuccess) return
                android.os.SystemClock.sleep(50)
            }
            dialogText(value).check(matches(isDisplayed()))
        }
        fun tap(value: String) { awaitDialog(value); dialogText(value).perform(click()) }
        fun memory() = kotlinx.coroutines.runBlocking {
            db.readingAnalyticsEditDao().all().single().let {
                com.javierrb35.bibliotecaia.data.HistoricalReading.decode(it.payload)
            }
        }
        fun activityRows() = kotlinx.coroutines.runBlocking { db.readingActivityDao().all() }
        fun enterNote(value: String) {
            onView(withHint("Recuerdo, procedencia o contexto"))
                .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                .perform(androidx.test.espresso.action.ViewActions.replaceText(value),
                    androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { HistoricalReadingDialog.show(it, db, choices, scope) }
                tap("Añadir recuerdo de lectura")
                tap(title)
                enterNote("Recuerdo sin fecha")
                tap("Guardar")
                val unknown = "$title · Fecha desconocida\nRecuerdo sin fecha"
                awaitDialog(unknown)
                org.junit.Assert.assertNull(memory().date)
                org.junit.Assert.assertEquals("Recuerdo sin fecha", memory().note)
                org.junit.Assert.assertTrue(activityRows().isEmpty())
                tap(unknown)
                tap("Editar")
                val recalledDay = java.time.LocalDate.of(1965, 6, 1)
                onView(org.hamcrest.Matchers.allOf(
                    isAssignableFrom(android.widget.EditText::class.java),
                    org.hamcrest.Matchers.not(withHint("Recuerdo, procedencia o contexto"))))
                    .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                    .perform(androidx.test.espresso.action.ViewActions.replaceText(recalledDay.toString()),
                        androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
                enterNote("Fecha confirmada")
                tap("Guardar")
                val dated = "$title · $recalledDay\nFecha confirmada"
                awaitDialog(dated)
                org.junit.Assert.assertEquals(recalledDay, memory().date)
                tap("Solo período seleccionado")
                awaitDialog("Todos los recuerdos (sin filtro temporal)")
                dialogText(dated).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
                tap("Todos los recuerdos (sin filtro temporal)")
                awaitDialog(dated)
                org.junit.Assert.assertEquals("Fecha confirmada", memory().note)
                org.junit.Assert.assertTrue(activityRows().isEmpty())
                tap(dated)
                tap("Eliminar")
                tap("Eliminar")
                awaitDialog("Añadir recuerdo de lectura")
                dialogText(dated).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
                org.junit.Assert.assertTrue(memory().deleted)
                org.junit.Assert.assertTrue(activityRows().isEmpty())
                tap("Cerrar")
                // A manual session is independent of historical testimony. It
                // contributes only its explicitly known interval; retries do not duplicate it.
                val start = day.atTime(12, 0)
                val expectedStart = start.atZone(zone).toInstant().toEpochMilli()
                fun recordManual() {
                    val done = java.util.concurrent.CountDownLatch(1)
                    scenario.onActivity {
                        ManualReadingDialog.show(it, db, choices) { done.countDown() }
                    }
                    tap(title)
                    onView(org.hamcrest.Matchers.allOf(isAssignableFrom(android.widget.EditText::class.java),
                        withInputType(android.text.InputType.TYPE_CLASS_TEXT)))
                        .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                        .perform(androidx.test.espresso.action.ViewActions.replaceText(start.toString()),
                            androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
                    onView(org.hamcrest.Matchers.allOf(isAssignableFrom(android.widget.EditText::class.java),
                        withInputType(android.text.InputType.TYPE_CLASS_NUMBER)))
                        .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                        .perform(androidx.test.espresso.action.ViewActions.replaceText("17"),
                            androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
                    tap("Guardar")
                    org.junit.Assert.assertTrue("Manual registration did not finish",
                        done.await(10, java.util.concurrent.TimeUnit.SECONDS))
                }
                recordManual()
                val event = activityRows().single()
                org.junit.Assert.assertEquals(hash, event.bookHash)
                org.junit.Assert.assertEquals("MANUAL", event.modality)
                org.junit.Assert.assertEquals(expectedStart, event.startMs)
                org.junit.Assert.assertEquals(17 * 60_000L, event.endMs - event.startMs)
                recordManual()
                org.junit.Assert.assertEquals(listOf(event), activityRows())
                org.junit.Assert.assertTrue(memory().deleted)
            }
        } finally { db.close() }
    }

    @Test fun portfolioAndDiaryDistinguishCatalogueStateFromObservedActivity() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("reading_dashboard", android.content.Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        val db = com.javierrb35.bibliotecaia.data.AppDatabase.get(context)
        val token = java.util.UUID.randomUUID().toString()
        val author = "C08 fixture $token"
        val zone = java.time.ZoneId.systemDefault()
        val day = java.time.LocalDate.now(zone).minusDays(2)
        val noteDay = day.plusDays(1)
        val stamp = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val noteStamp = noteDay.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val books = com.javierrb35.bibliotecaia.data.ReadingStatus.displayOrder.map { status ->
            val hash = java.util.UUID.randomUUID().toString().replace("-", "") +
                java.util.UUID.randomUUID().toString().replace("-", "")
            com.javierrb35.bibliotecaia.data.BookEntity("$token-${status.name}", "C08 ${status.name}", author,
                com.javierrb35.bibliotecaia.data.BookFormat.EPUB, "fixture.epub", "", hash, 1, stamp,
                readingStatus = status)
        }
        val events = books.filter { it.readingStatus == com.javierrb35.bibliotecaia.data.ReadingStatus.READING ||
            it.readingStatus == com.javierrb35.bibliotecaia.data.ReadingStatus.FINISHED }.mapIndexed { i, book ->
            com.javierrb35.bibliotecaia.data.ReadingActivityEntity("$token-event-$i", "$token-session-$i",
                book.contentHash, "portfolio-test", stamp + i * 120_000L,
                stamp + i * 120_000L + 60_000L, zone.id, "MANUAL")
        }
        val note = com.javierrb35.bibliotecaia.data.AnnotationEntity("$token-note", books.first().id,
            null, "", "Referencia consultada", "NOTE", 0, noteStamp, noteStamp)
        fun awaitText(scenario: ActivityScenario<ReadingDashboardActivity>, expected: String) {
            fun contains(view: android.view.View): Boolean {
                if (view is android.widget.TextView && view.text.toString() == expected) return true
                return view is android.view.ViewGroup &&
                    (0 until view.childCount).any { contains(view.getChildAt(it)) }
            }
            repeat(100) {
                var found = false
                scenario.onActivity { found = contains(it.window.decorView) }
                if (found) return
                android.os.SystemClock.sleep(100)
            }
            org.junit.Assert.fail("Dashboard did not render: $expected")
        }
        fun tap(value: String) = onView(withText(value)).perform(
            androidx.test.espresso.action.ViewActions.scrollTo(), click())
        fun dialogText(value: String) = onView(withText(value))
            .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
        try {
            prefs.edit().clear().putString("period", "WEEK").putString("mode", "MANUAL")
                .putString("dimensions", ReadingDimensions(author = author).encode()).commit()
            kotlinx.coroutines.runBlocking {
                books.forEach { db.bookDao().insert(it) }
                db.readingActivityDao().record(events)
                db.readingDao().insertAnnotation(note)
            }
            ActivityScenario.launch(ReadingDashboardActivity::class.java).use { scenario ->
                awaitText(scenario, "2 min 0 s")
                tap("Cartera bibliográfica")
                val portfolio = onView(org.hamcrest.Matchers.allOf(
                    isAssignableFrom(android.widget.TextView::class.java),
                    withText(org.hamcrest.Matchers.containsString("Obras en catálogo: 5"))))
                    .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                portfolio.check(matches(withText(org.hamcrest.Matchers.allOf(
                    org.hamcrest.Matchers.containsString("Sin empezar: 1"),
                    org.hamcrest.Matchers.containsString("Quiero leer: 1"),
                    org.hamcrest.Matchers.containsString("En lectura: 1"),
                    org.hamcrest.Matchers.containsString("Leído: 1"),
                    org.hamcrest.Matchers.containsString("Abandonado: 1"),
                    org.hamcrest.Matchers.containsString("Con actividad registrada en el filtro: 2"),
                    org.hamcrest.Matchers.containsString("Sin registro en el filtro: 3"),
                    org.hamcrest.Matchers.containsString("Historial de obras sin ficha: 0")))))
                dialogText("Cerrar").perform(click())
                tap("Diario de actividad")
                val fmt = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")
                dialogText("${day.format(fmt)} · 2 min 0 s · 2 obras · 0 anotaciones")
                    .check(matches(isDisplayed()))
                val noteLabel = "${noteDay.format(fmt)} · Sin tiempo registrado · 0 obras · 1 anotaciones"
                dialogText(noteLabel).perform(click())
                awaitText(scenario, "Sin actividad registrada para estos filtros. No equivale a no haber leído.")
                org.junit.Assert.assertEquals("CUSTOM", prefs.getString("period", null))
                org.junit.Assert.assertEquals(noteDay.toString(), prefs.getString("from", null))
                org.junit.Assert.assertEquals(noteDay.plusDays(1).toString(), prefs.getString("until", null))
                org.junit.Assert.assertEquals(author, ReadingDimensions.decode(
                    prefs.getString("dimensions", "").orEmpty()).author)
                tap("Diario de actividad")
                dialogText(noteLabel).check(matches(isDisplayed()))
                dialogText("Cerrar").perform(click())
            }
            kotlinx.coroutines.runBlocking {
                for (book in books) org.junit.Assert.assertEquals(book.readingStatus,
                    db.bookDao().findById(book.id)?.readingStatus)
            }
        } finally {
            kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                val sql = db.openHelper.writableDatabase
                events.forEach { sql.execSQL("DELETE FROM reading_activity WHERE id = ?", arrayOf<Any>(it.id)) }
                sql.execSQL("DELETE FROM annotations WHERE id = ?", arrayOf<Any>(note.id))
                books.forEach { sql.execSQL("DELETE FROM books WHERE id = ?", arrayOf<Any>(it.id)) }
            }
            val editor = prefs.edit().clear()
            before.forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            editor.commit()
        }
    }

    @Test fun sharedAnnotationRelationFromKnowledgeAppearsInDashboardAndPreservesNotes() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val db = com.javierrb35.bibliotecaia.data.AppDatabase.get(context)
        val token = java.util.UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val first = com.javierrb35.bibliotecaia.data.AnnotationEntity("$token-a", null, null, "",
            "C09 A $token", "NOTE", 0, now, now)
        val second = first.copy(id = "$token-b", body = "C09 B $token")
        val relation = com.javierrb35.bibliotecaia.data.AnnotationRelation.between(first.id, second.id, "Tema C09")
        val label = "${first.body} ↔ ${second.body}\nTema C09"
        val prefs = context.getSharedPreferences("reading_dashboard", android.content.Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        fun dialogText(value: String) = onView(withText(value))
            .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
        fun awaitDialog(value: String) {
            repeat(100) {
                if (runCatching { dialogText(value).check(matches(isDisplayed())) }.isSuccess) return
                android.os.SystemClock.sleep(50)
            }
            dialogText(value).check(matches(isDisplayed()))
        }
        fun tap(value: String) { awaitDialog(value); dialogText(value).perform(click()) }
        fun search(value: String) {
            onView(withHint("Buscar texto de anotación"))
                .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                .perform(androidx.test.espresso.action.ViewActions.replaceText(value),
                    androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
            tap("Buscar")
            tap(value)
        }
        fun saved() = kotlinx.coroutines.runBlocking { db.readingAnalyticsEditDao().find(relation.id) }
        try {
            kotlinx.coroutines.runBlocking {
                db.readingDao().insertAnnotation(first)
                db.readingDao().insertAnnotation(second)
            }
            ActivityScenario.launch(com.javierrb35.bibliotecaia.ui.KnowledgeActivity::class.java).use {
                onView(withContentDescription("Opciones de conocimiento")).perform(click())
                onView(withText("Relaciones entre anotaciones")).perform(click())
                tap("Añadir relación")
                search(first.body)
                search(second.body)
                onView(withHint("Motivo del vínculo"))
                    .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                    .perform(androidx.test.espresso.action.ViewActions.replaceText("Tema C09"),
                        androidx.test.espresso.action.ViewActions.closeSoftKeyboard())
                tap("Guardar")
                awaitDialog(label)
                org.junit.Assert.assertEquals(relation,
                    com.javierrb35.bibliotecaia.data.AnnotationRelation.decode(requireNotNull(saved()).payload))
                tap("Cerrar")
            }
            prefs.edit().clear().putString("period", "WEEK").commit()
            ActivityScenario.launch(ReadingDashboardActivity::class.java).use {
                // Both entry points must read the same persisted relation, not parallel models.
                for (attempt in 0 until 100) {
                    if (runCatching { onView(withText("Cartografía intelectual")).perform(
                        androidx.test.espresso.action.ViewActions.scrollTo()).check(matches(isDisplayed())) }.isSuccess) break
                    android.os.SystemClock.sleep(50)
                }
                onView(withText("Cartografía intelectual")).perform(
                    androidx.test.espresso.action.ViewActions.scrollTo(), click())
                tap("Relaciones entre anotaciones")
                tap(label)
                tap("Eliminar")
                tap("Eliminar")
                awaitDialog("Añadir relación")
                dialogText(label).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
                org.junit.Assert.assertTrue(com.javierrb35.bibliotecaia.data.AnnotationRelation.decode(
                    requireNotNull(saved()).payload).deleted)
                tap("Cerrar")
            }
            kotlinx.coroutines.runBlocking {
                org.junit.Assert.assertEquals(first, db.readingDao().annotation(first.id))
                org.junit.Assert.assertEquals(second, db.readingDao().annotation(second.id))
            }
        } finally {
            kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                val sql = db.openHelper.writableDatabase
                sql.execSQL("DELETE FROM reading_analytics_edits WHERE id = ?", arrayOf<Any>(relation.id))
                listOf(first, second).forEach {
                    sql.execSQL("DELETE FROM annotations WHERE id = ?", arrayOf<Any>(it.id))
                }
            }
            val editor = prefs.edit().clear()
            before.forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            editor.commit()
        }
    }
}
