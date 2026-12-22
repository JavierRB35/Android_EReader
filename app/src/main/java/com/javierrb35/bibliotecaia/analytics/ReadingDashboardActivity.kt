package com.javierrb35.bibliotecaia.analytics

import android.app.DatePickerDialog
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.ensureActive
import androidx.room.withTransaction
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.javierrb35.bibliotecaia.R
import com.javierrb35.bibliotecaia.data.AppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Read-only local analytics; storage and the readers are not changed by browsing or exporting. */
class ReadingDashboardActivity : AppCompatActivity() {
    private val db by lazy { AppDatabase.get(this) }
    private val zone get() = ZoneId.systemDefault()
    private var period = ReadingDashboardView.Period.WEEK
    private var mode = ReadingDashboardView.Mode.READING
    private var book: String? = null
    private var custom: ReadingDashboardFacts.Window? = null
    private var dimensions = ReadingDimensions()
    private var catalogueChoices = emptyList<com.javierrb35.bibliotecaia.data.CatalogSearchDocument>()
    private var chartMode = true
    private var currentScope: ReadingDashboardView.Scope? = null
    private var exportScope: ReadingDashboardView.Scope? = null
    private var exportZone: String? = null
    private var exportCompare = false
    private var periodicExport: ReadingPeriodicReports.Latest? = null
    private val periodicPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val selected = periodicExport
        periodicExport = null
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && uri != null && selected != null) {
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val stream = contentResolver.openOutputStream(uri, "wt") ?: error("No destination")
                        stream.use { ReadingPeriodicReports.copyLatest(applicationContext, selected.token,
                            selected.until.toString(), selected.format, it) }
                    }
                    toast("Informe periódico guardado.")
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { toast("El informe cambió o no se pudo guardar. Selecciónalo de nuevo.") }
            }
        }
    }
    private var loadJob: Job? = null
    private var analysisRunning = false
    private lateinit var periodButton: MaterialButton
    private lateinit var bookButton: MaterialButton
    private lateinit var modeButton: MaterialButton
    private lateinit var exportButton: MaterialButton
    private lateinit var results: LinearLayout
    private val prefs by lazy { getSharedPreferences("reading_dashboard", Context.MODE_PRIVATE) }
    private var books = emptyList<Pair<String, String>>()
    private val csvPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { finishExport(it, false) }
    private val jsonPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { finishExport(it, true) }
    private val correctionsPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { finishExport(it, true, corrections = true) }
    private val markdownPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { finishReport(it, "md") }
    private val excelPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) { finishReport(it, "xlsx") }
    private val pdfPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { finishReport(it, "pdf") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fun setting(key: String, default: String) = savedInstanceState?.getString(key) ?: prefs.getString(key, default) ?: default
        period = ReadingDashboardView.Period.entries.firstOrNull { it.name == setting("period", "WEEK") } ?: ReadingDashboardView.Period.WEEK
        mode = ReadingDashboardView.Mode.entries.firstOrNull { it.name == setting("mode", "READING") } ?: ReadingDashboardView.Mode.READING
        // The initial book shortcut must not overwrite subsequent user selection on recreation.
        book = if (savedInstanceState != null) setting("book", "").ifBlank { null }
            else intent.getStringExtra("book_hash") ?: setting("book", "").ifBlank { null }
        custom = parseWindow(setting("from", ""), setting("until", ""))
        dimensions = runCatching { ReadingDimensions.decode(setting("dimensions", "")) }.getOrDefault(ReadingDimensions())
        chartMode = setting("chart", "true") == "true"
        if (period == ReadingDashboardView.Period.CUSTOM && custom == null) period = ReadingDashboardView.Period.WEEK
        periodicExport = runCatching {
            ReadingPeriodicReports.Latest(
                ReadingPeriodicReports.Format.valueOf(requireNotNull(savedInstanceState?.getString("periodic_format"))),
                LocalDate.parse(requireNotNull(savedInstanceState?.getString("periodic_until"))),
                requireNotNull(savedInstanceState?.getString("periodic_token")))
        }.getOrNull()
        val pending = parseWindow(savedInstanceState?.getString("export_from").orEmpty(),
            savedInstanceState?.getString("export_until").orEmpty())
        if (pending != null) {
            val exportMode = ReadingDashboardView.Mode.entries.firstOrNull { it.name == savedInstanceState?.getString("export_mode") }
            if (exportMode != null) exportScope = ReadingDashboardView.Scope(pending, savedInstanceState?.getString("export_book"), exportMode,
                ReadingDimensions.decode(savedInstanceState?.getString("export_dimensions").orEmpty()))
            exportZone = savedInstanceState?.getString("export_zone")
            exportCompare = savedInstanceState?.getBoolean("export_compare") == true
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
            setBackgroundColor(getColor(R.color.bia_background))
        }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        heading.addView(button("‹", "Volver") { finish() }, LinearLayout.LayoutParams(dp(52), -2))
        heading.addView(text("Análisis de lectura", 24, true), LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(heading)
        content.addView(text("Actividad observada · lectura estimada, no comprensión ni tiempo histórico supuesto.", 14))
        periodButton = button("Período") { choosePeriod() }
        bookButton = button("Libro") { chooseBook() }
        modeButton = button("Modalidad") { chooseMode() }
        val controls = listOf(periodButton, bookButton, modeButton,
            button("Filtros avanzados") { chooseDimensions() },
            button("Horas del día") { chooseHours() },
            button("Vistas guardadas") { chooseSavedView() })
        val columns = ReadingDashboardView.controlColumns(resources.configuration.screenWidthDp)
        if (columns == 1) controls.forEach { content.addView(it) }
        else controls.chunked(columns).forEach { group ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            group.forEachIndexed { index, control ->
                row.addView(control, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (index > 0) marginStart = dp(8)
                })
            }
            content.addView(row)
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("Limpiar") { period = ReadingDashboardView.Period.WEEK; book = null; mode = ReadingDashboardView.Mode.READING; dimensions = ReadingDimensions(); reload() }, LinearLayout.LayoutParams(0, -2, 1f))
        exportButton = button("Exportar") { chooseExport() }
        actions.addView(exportButton, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(actions)
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(results)
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(content) })
    }

    override fun onResume() { super.onResume(); reload() }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("period", period.name); outState.putString("mode", mode.name)
        outState.putString("book", book.orEmpty())
        outState.putString("dimensions", dimensions.encode())
        outState.putString("chart", chartMode.toString())
        custom?.let { outState.putString("from", it.from.toString()); outState.putString("until", it.until.toString()) }
        exportScope?.let {
            outState.putString("export_from", it.window.from.toString())
            outState.putString("export_until", it.window.until.toString())
            outState.putString("export_book", it.book); outState.putString("export_mode", it.mode.name)
            outState.putString("export_zone", exportZone)
            outState.putString("export_dimensions", it.dimensions.encode())
            outState.putBoolean("export_compare", exportCompare)
        }
        periodicExport?.let {
            outState.putString("periodic_format", it.format.name)
            outState.putString("periodic_until", it.until.toString())
            outState.putString("periodic_token", it.token)
        }
        super.onSaveInstanceState(outState)
    }

    private fun parseWindow(from: String, until: String): ReadingDashboardFacts.Window? =
        runCatching { ReadingDashboardFacts.Window(LocalDate.parse(from), LocalDate.parse(until)) }.getOrNull()

    private fun choosePeriod() {
        val items = ReadingDashboardView.Period.entries
        MaterialAlertDialogBuilder(this).setTitle("Período").setItems(items.map { it.title }.toTypedArray()) { _, index ->
            val selected = items[index]
            if (selected == ReadingDashboardView.Period.CUSTOM) {
                val today = LocalDate.now(zone)
                pickDate("Desde", custom?.from ?: today.minusDays(6)) { from ->
                    pickDate("Hasta (inclusive)", custom?.until?.minusDays(1) ?: today) { through ->
                        if (through < from || through > today || from.isBefore(LocalDate.of(1970, 1, 2))) toast("Intervalo no válido.")
                        else { custom = ReadingDashboardFacts.Window(from, through.plusDays(1)); period = selected; reload() }
                    }
                }
            } else { period = selected; reload() }
        }.setNegativeButton("Cancelar", null).show()
    }
    private fun pickDate(title: String, date: LocalDate, done: (LocalDate) -> Unit) {
        DatePickerDialog(this, { _, y, m, d -> done(LocalDate.of(y, m + 1, d)) },
            date.year, date.monthValue - 1, date.dayOfMonth).apply {
            setTitle(title); datePicker.maxDate = System.currentTimeMillis()
        }.show()
    }
    private fun chooseBook() {
        val choices = books.toList()
        MaterialAlertDialogBuilder(this).setTitle("Libro")
            .setItems((listOf("Todos los libros") + choices.map { it.second }).toTypedArray()) { _, index ->
                book = if (index == 0) null else choices[index - 1].first
                reload()
            }.setNegativeButton("Cancelar", null).show()
    }
    private fun chooseMode() {
        val items = ReadingDashboardView.Mode.entries
        MaterialAlertDialogBuilder(this).setTitle("Modalidad")
            .setItems(items.map { it.title }.toTypedArray()) { _, index -> mode = items[index]; reload() }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun chooseHours() {
        val selected = BooleanArray(24) { dimensions.hours.isEmpty() || it in dimensions.hours }
        val dialog = MaterialAlertDialogBuilder(this).setTitle("Horas del día · " + zone.id)
            .setMultiChoiceItems((0..23).map { "%02d:00–%02d:00".format(it, it + 1) }.toTypedArray(), selected) { _, index, checked ->
                selected[index] = checked
            }.setNegativeButton("Cancelar", null)
            .setNeutralButton("Todas") { _, _ -> dimensions = dimensions.copy(hours = emptySet()); reload() }
            .setPositiveButton("Aplicar", null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val hours = (0..23).filter { selected[it] }.toSet()
                if (hours.isEmpty()) toast("Selecciona al menos una hora.")
                else {
                    dimensions = dimensions.copy(hours = if (hours.size == 24) emptySet() else hours)
                    dialog.dismiss(); reload()
                }
            }
        }
        dialog.show()
    }

    private fun chooseDimensions() {
        val docs = catalogueChoices
        val fields = listOf(
            Triple("Autor", dimensions.author, docs.mapNotNull { it.book.authors }),
            Triple("Categoría", dimensions.category, docs.flatMap { it.categories.orEmpty().lines() }),
            Triple("Etiqueta", dimensions.tag, docs.flatMap { it.tags.orEmpty().lines() }),
            Triple("Colección", dimensions.collection, docs.flatMap { it.collections.orEmpty().lines() }),
            Triple("Estado", dimensions.status, com.javierrb35.bibliotecaia.data.ReadingStatus.entries.map { it.name }),
            Triple("Formato", dimensions.format, com.javierrb35.bibliotecaia.data.BookFormat.entries.map { it.name }),
            Triple("Idioma", dimensions.language, docs.mapNotNull { com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile.from(it)?.language }),
            Triple("Época", dimensions.era, docs.mapNotNull { com.javierrb35.bibliotecaia.data.ReadingBibliographicProfile.from(it)?.era }))
        MaterialAlertDialogBuilder(this).setTitle("Filtros combinables")
            .setItems((fields.map { "${it.first}: ${it.second.ifBlank { "Todos" }}" } +
                listOf("Solo favoritos: " + if (dimensions.favorite) "Sí" else "No", "Limpiar filtros avanzados")).toTypedArray()) { _, i ->
                when (i) {
                    8 -> { dimensions = dimensions.copy(favorite = !dimensions.favorite); reload() }
                    9 -> { dimensions = ReadingDimensions(); reload() }
                    else -> {
                        val options = listOf("") + (fields[i].third + fields[i].second).filter { it.isNotBlank() }.distinct().sorted()
                        MaterialAlertDialogBuilder(this).setTitle(fields[i].first)
                            .setSingleChoiceItems(options.map { it.ifBlank { "Todos" } }.toTypedArray(),
                                options.indexOf(fields[i].second)) { dialog, j ->
                                val value = options[j]
                                dimensions = when (i) {
                                    0 -> dimensions.copy(author = value)
                                    1 -> dimensions.copy(category = value)
                                    2 -> dimensions.copy(tag = value)
                                    3 -> dimensions.copy(collection = value)
                                    4 -> dimensions.copy(status = value)
                                    5 -> dimensions.copy(format = value)
                                    6 -> dimensions.copy(language = value)
                                    else -> dimensions.copy(era = value)
                                }
                                dialog.dismiss(); reload()
                            }.setNegativeButton("Cancelar", null).show()
                    }
                }
            }.setNegativeButton("Cerrar", null).show()
    }

    private fun chooseSavedView() {
        val views = runCatching { org.json.JSONObject(prefs.getString("saved_views", "{}").orEmpty()) }
            .getOrElse { toast("No se pudieron leer las vistas."); return }
        val names = views.keys().asSequence().toList().sorted()
        MaterialAlertDialogBuilder(this).setTitle("Vistas guardadas en este dispositivo")
            .setItems((listOf("Guardar vista actual") + names).toTypedArray()) { _, index ->
                if (index == 0) {
                    val input = android.widget.EditText(this).apply {
                        hint = "Nombre"; filters = arrayOf(android.text.InputFilter.LengthFilter(80))
                    }
                    val dialog = MaterialAlertDialogBuilder(this).setTitle("Guardar vista")
                        .setView(input).setNegativeButton("Cancelar", null).setPositiveButton("Guardar", null).create()
                    dialog.setOnShowListener {
                        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                            val name = input.text.toString().trim()
                            if (name.isBlank() || views.has(name) || views.length() >= 50) {
                                toast("Introduce un nombre nuevo; máximo 50 vistas.")
                            } else {
                                views.put(name, org.json.JSONObject().put("period", period.name).put("mode", mode.name)
                                    .put("book", book.orEmpty()).put("from", custom?.from?.toString().orEmpty())
                                    .put("until", custom?.until?.toString().orEmpty()).put("dimensions", dimensions.encode())
                                    .put("chart", chartMode))
                                prefs.edit().putString("saved_views", views.toString()).apply(); dialog.dismiss()
                            }
                        }
                    }
                    dialog.show()
                } else {
                    val name = names[index - 1]
                    MaterialAlertDialogBuilder(this).setTitle(name).setNegativeButton("Cancelar", null)
                        .setNeutralButton("Eliminar") { _, _ ->
                            views.remove(name); prefs.edit().putString("saved_views", views.toString()).apply()
                        }.setPositiveButton("Aplicar") { _, _ ->
                            runCatching {
                                val v = views.getJSONObject(name)
                                val p = ReadingDashboardView.Period.valueOf(v.getString("period"))
                                val m = ReadingDashboardView.Mode.valueOf(v.getString("mode"))
                                val d = ReadingDimensions.decode(v.optString("dimensions"))
                                val dates = parseWindow(v.optString("from"), v.optString("until"))
                                require(p != ReadingDashboardView.Period.CUSTOM || dates != null)
                                period = p; mode = m; dimensions = d; custom = dates
                                book = v.optString("book").ifBlank { null }; chartMode = v.optBoolean("chart", true)
                                reload()
                            }.onFailure { toast("Vista no válida.") }
                        }.show()
                }
            }.setNegativeButton("Cerrar", null).show()
    }

    private data class Result(val scope: ReadingDashboardView.Scope,
        val current: ReadingDashboardFacts.Facts, val previous: ReadingDashboardFacts.Facts?,
        val buckets: List<ReadingDashboardView.Bucket>, val titles: List<Pair<String, String>>,
        val byBook: List<Pair<String, Long>>, val insights: ReadingInsights.Result,
        val candidates: List<String>, val catalogue: List<com.javierrb35.bibliotecaia.data.CatalogSearchDocument>)

    private fun reload() {
        loadJob?.cancel()
        currentScope = null; exportButton.isEnabled = false
        periodButton.text = period.title; modeButton.text = mode.title
        bookButton.text = books.firstOrNull { it.first == book }?.second ?: if (book == null) "Todos los libros" else "Libro seleccionado"
        results.removeAllViews(); results.addView(text("Calculando actividad…", 15))
        val selectedPeriod = period; val selectedMode = mode; val selectedBook = book; val selectedCustom = custom
        val selectedZone = zone
        val selectedDimensions = dimensions
        prefs.edit().putString("period", period.name).putString("mode", mode.name).putString("book", book.orEmpty())
            .putString("from", custom?.from?.toString().orEmpty()).putString("until", custom?.until?.toString().orEmpty())
            .putString("dimensions", dimensions.encode()).putString("chart", chartMode.toString()).apply()
        loadJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val dao = db.readingActivityDao()
                    val today = LocalDate.now(selectedZone)
                    val window = if (selectedPeriod == ReadingDashboardView.Period.CUSTOM) requireNotNull(selectedCustom)
                        else ReadingDashboardView.window(selectedPeriod, today, EffectiveReadingHistory.earliestStart(db), selectedZone)
                    val scope = ReadingDashboardView.Scope(window, selectedBook, selectedMode, selectedDimensions)
                    val previous = if (selectedPeriod == ReadingDashboardView.Period.HISTORY) null else window.previous()
                    val from = (previous?.from ?: window.from).atStartOfDay(selectedZone).toInstant().toEpochMilli().coerceAtLeast(0)
                    val until = window.until.atStartOfDay(selectedZone).toInstant().toEpochMilli()
                    val catalogue = ReadingCatalogue.load(db)
                    val summary = ReadingSummary.load(applicationContext, db, catalogue, scope, selectedZone, previous)
                    val facts = summary.current
                    val prior = summary.previous
                    val titles = catalogue.associate { it.book.contentHash to (it.book.title + (it.book.authors?.let { a -> " · " + a } ?: "")) }
                    val choices = (titles.keys + dao.bookHashes()).distinct().map { it to (titles[it] ?: "Obra sin ficha · " + it.take(12)) }.sortedBy { it.second }
                    val byBook = summary.byBook
                    val insights = summary.insights
                    val candidates = catalogue.filter { it.book.readingStatus in setOf(com.javierrb35.bibliotecaia.data.ReadingStatus.PENDING, com.javierrb35.bibliotecaia.data.ReadingStatus.WANT_TO_READ) }
                        .map { it.book.title + (it.book.authors?.let { a -> " · " + a } ?: "") }.sorted()
                    Result(scope, facts, prior, ReadingDashboardView.buckets(window, facts), choices, byBook, insights, candidates, catalogue)
                }
                show(result)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                results.removeAllViews(); results.addView(text("No se pudo consultar el historial.", 16))
                results.addView(button("Reintentar") { reload() })
            }
        }
    }

    private fun show(result: Result) {
        currentScope = result.scope; books = result.titles; catalogueChoices = result.catalogue
        bookButton.text = books.firstOrNull { it.first == book }?.second ?: if (book == null) "Todos los libros" else "Libro seleccionado"
        // Raw evidence remains exportable even when all events were excluded by corrections.
        exportButton.isEnabled = true
        results.removeAllViews()
        val w = result.scope.window
        results.addView(text("${date(w.from)} – ${date(w.until.minusDays(1))}", 16, true))
        if (dimensions.active) results.addView(text(dimensions.labels().joinToString(" · "), 14))
        val f = result.current
        val tools = mutableListOf<MaterialButton>()
        tools.add(button("Objetivos y simulador") { ReadingPlannerDialog.show(this, db) })
        tools.add(button("Patrones y continuidad") { showPatterns(result) })
        tools.add(button("Diagnóstico de indicadores") {
            val metrics = ReadingDiagnostics.metrics(result.current, result.insights)
            showTextDialog("Diagnóstico de indicadores", metrics.joinToString("\n\n") { metric ->
                val value = metric.value?.let {
                    if (metric.unit == "ms") duration(it) else "$it ${metric.unit}"
                } ?: "Sin evidencia"
                "${metric.label}: $value\n${metric.note}"
            })
        })
        tools.add(button("Cartera bibliográfica") { showPortfolio(result.insights.portfolio) })
        tools.add(button("Cartografía intelectual") { showMap(result.insights) })
        tools.add(button("Diario de actividad") { showDiary(result.insights.diary) })
        tools.add(button("Corregir actividad") { ReadingCorrectionDialog.show(this, db, result.scope, books) { reload() } })
        tools.add(button("Histórico no medido") {
            HistoricalReadingDialog.show(this, db, books, result.scope, period == ReadingDashboardView.Period.HISTORY)
        })
        tools.add(button("Registrar lectura voluntaria") { ManualReadingDialog.show(this, db, books) { reload() } })
        tools.add(button("Escribir reflexión") {
            lifecycleScope.launch {
                val selected = book?.let { hash -> withContext(Dispatchers.IO) { db.bookDao().findByHash(hash) } }
                // A reflection is dated at creation; it never asserts historical reading time.
                com.javierrb35.bibliotecaia.ui.AnnotationEditor.show(this@ReadingDashboardActivity, selected?.id, null, "", "NOTE")
            }
        })
        tools.add(button("Analista IA") { askAnalyst(result) })
        tools.add(button("Informes") { chooseReport(result) })
        tools.add(button("Informes periódicos") { choosePeriodicReport(result.scope) })
        tools.add(button("Actualizar datos") { reload() })
        fun addTools() {
            results.addView(text("Herramientas de análisis", 18, true))
            val columns = ReadingDashboardView.controlColumns(resources.configuration.screenWidthDp)
            if (columns == 1) tools.forEach { results.addView(it) }
            else tools.chunked(columns).forEach { group ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                group.forEachIndexed { index, control ->
                    row.addView(control, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (index > 0) marginStart = dp(8)
                    })
                }
                results.addView(row)
            }
        }
        if (!f.observed) {
            results.addView(text("Sin actividad registrada para estos filtros. No equivale a no haber leído.", 16))
            addTools()
            return
        }
        val prior = result.previous?.takeIf { it.observed }
        val patterns = ReadingPatterns.calculate(f.dailyMs, w, f.hourlyMs)
        results.addView(text(duration(f.totalMs), 30, true))
        if (result.previous != null) {
            val change = ReadingChartModel.changeLabel(ReadingChartModel.change(f.totalMs, prior?.totalMs))
            results.addView(text(when {
                prior == null -> "Período anterior equivalente: sin datos registrados."
                change == null -> "Período anterior equivalente: ${duration(prior.totalMs)}. Comparación solo de registros disponibles."
                else -> "$change respecto al período anterior equivalente (${duration(prior.totalMs)}). Comparación solo de registros disponibles."
            }, 14))
        }
        val priorAverage = prior?.let { ReadingPatterns.calculate(it.dailyMs, w.previous()).averageActiveDayMs }
        fun count(current: Int, previous: Int?) =
            ReadingChartModel.changeLabel(ReadingChartModel.change(current.toLong(), previous?.toLong()))
        val tiles = listOf(
            ReadingChartViews.tile(this, "${f.activeDays} de ${patterns.daysInWindow}", "Días registrados",
                count(f.activeDays, prior?.activeDays)),
            ReadingChartViews.tile(this, patterns.averageActiveDayMs?.let(ReadingChartModel::brief) ?: "Sin registro",
                "Media por día registrado", patterns.averageActiveDayMs?.let { now ->
                    ReadingChartModel.changeLabel(ReadingChartModel.change(now, priorAverage)) }),
            ReadingChartViews.tile(this, f.books.toString(), "Libros", count(f.books, prior?.books)),
            ReadingChartViews.tile(this, f.sessions.toString(), "Sesiones", count(f.sessions, prior?.sessions)))
        results.addView(ReadingChartViews.tileGrid(this, tiles,
            if (resources.configuration.screenWidthDp >= 600) 4 else 2))
        results.addView(text(f.advanceUnits?.let { "Avance observado: $it unidades de texto; repetición observada: ${f.repeatedUnits ?: 0}." }
            ?: "Avance y relectura: sin evidencia registrada.", 14))
        results.addView(text("Rangos estimados UTF-16 por motor y sección; no son palabras, páginas ni comprensión. Solo repeticiones no simultáneas acreditadas en el filtro.", 12))

        results.addView(text("Actividad por período", 20, true))
        results.addView(button(if (chartMode) "Ver como tabla" else "Ver como gráfico") {
            chartMode = !chartMode; prefs.edit().putString("chart", chartMode.toString()).apply(); show(result)
        })
        fun bucketLabel(bucket: ReadingDashboardView.Bucket) =
            if (bucket.from.plusDays(1) == bucket.until) date(bucket.from)
            else "${date(bucket.from)} – ${date(bucket.until.minusDays(1))}"
        fun openBucket(bucket: ReadingDashboardView.Bucket) {
            custom = ReadingDashboardFacts.Window(bucket.from, bucket.until); period = ReadingDashboardView.Period.CUSTOM; reload()
        }
        if (chartMode && result.buckets.size > 1) {
            val shortDate = DateTimeFormatter.ofPattern("dd/MM")
            val columns = result.buckets.map { ReadingChartModel.Column(bucketLabel(it), it.from.format(shortDate), it.observedMs) }
            val values = columns.map { it.value }
            val average = ReadingChartModel.average(values)
            val chart = ColumnChartView(this)
            val readout = text("", 15).apply { setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD) }
            val openButton = button("Ver período") {
                result.buckets.getOrNull(chart.selected)?.takeIf { it.observedMs != null }?.let(::openBucket)
            }
            fun describe(index: Int) {
                val column = columns.getOrNull(index) ?: return
                readout.text = column.label + " · " + (column.value?.let(::duration) ?: "Sin registro")
                openButton.visibility = if (column.value != null) View.VISIBLE else View.GONE
            }
            chart.contentDescription = "Gráfico de actividad por período. " + columns.size + " tramos; el mayor, " +
                (columns.getOrNull(ReadingChartModel.peak(values))?.let { it.label + ": " + duration(it.value ?: 0L) } ?: "sin registro") +
                ". La tabla ofrece los mismos datos."
            chart.onSelect = { describe(it) }
            chart.submit(columns, average, ReadingChartModel.peak(values))
            describe(chart.selected)
            results.addView(chart)
            results.addView(text("Toca una barra para ver su dato. " +
                (average?.let { "Línea discontinua: media de los tramos con registro (${duration(it)}). " } ?: "") +
                "Un círculo hueco indica un tramo sin registro, que no equivale a no haber leído.", 12))
            results.addView(readout)
            results.addView(openButton)
        } else {
            val max = result.buckets.mapNotNull { it.observedMs }.maxOrNull()?.coerceAtLeast(1) ?: 1L
            for (bucket in result.buckets) {
                val label = bucketLabel(bucket)
                val value = bucket.observedMs
                val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(5), 0, dp(5)) }
                row.addView(text(label + " · " + (value?.let(::duration) ?: "Sin registro"), 14))
                if (value != null) {
                    if (chartMode) row.addView(LinearProgressIndicator(this).apply {
                        this.max = 1000; progress = (value.toDouble() / max * 1000).toInt().coerceIn(1, 1000)
                        setIndicatorColor(getColor(R.color.bia_accent)); trackColor = getColor(R.color.bia_outline)
                        contentDescription = "$label: ${duration(value)}"
                    })
                    row.addView(button("Ver período") { openBucket(bucket) })
                }
                results.addView(row)
            }
        }

        // Within one week each weekday occurs once, so this would only repeat the period chart.
        if (patterns.daysInWindow >= 14 && f.dailyMs.isNotEmpty()) {
            results.addView(text("Por día de la semana", 20, true))
            val names = listOf("Lunes", "Martes", "Miércoles", "Jueves", "Viernes", "Sábado", "Domingo")
            val initials = listOf("L", "M", "X", "J", "V", "S", "D")
            val averages = (1..7).map { patterns.weekdays.getValue(it) }
            val columns = averages.mapIndexed { i, a -> ReadingChartModel.Column(names[i], initials[i], a.averageMs) }
            val readout = text("", 15).apply { setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD) }
            val chart = ColumnChartView(this, 140)
            fun describe(index: Int) {
                val a = averages.getOrNull(index) ?: return
                readout.text = names[index] + " · " + (a.averageMs?.let { ReadingChartModel.brief(it) + " de media" } ?: "Sin registro") +
                    " (" + ReadingChartModel.plural(a.observedDays, "día registrado", "días registrados") + ")"
            }
            chart.contentDescription = "Gráfico de tiempo medio por día de la semana. " + averages.mapIndexedNotNull { i, a ->
                a.averageMs?.let { names[i] + ": " + duration(it) } }.joinToString("; ")
            chart.onSelect = { describe(it) }
            chart.submit(columns, null, ReadingChartModel.peak(columns.map { it.value }))
            describe(chart.selected)
            results.addView(chart)
            results.addView(text("Tiempo medio de los días con registro; los días sin registro no cuentan como cero.", 12))
            results.addView(readout)
        }

        if (f.hourlyMs.isNotEmpty()) {
            results.addView(text("Por hora del día", 20, true))
            val columns = (0..23).map { hour ->
                ReadingChartModel.Column("%02d:00–%02d:00".format(hour, hour + 1), if (hour % 6 == 0) "$hour h" else "", f.hourlyMs[hour]?.takeIf { it > 0L })
            }
            val readout = text("", 15).apply { setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD) }
            val chart = ColumnChartView(this, 140)
            fun describe(index: Int) {
                val column = columns.getOrNull(index) ?: return
                readout.text = column.label + " · " + (column.value?.let(ReadingChartModel::brief) ?: "Sin registro")
            }
            val peak = ReadingChartModel.peak(columns.map { it.value })
            chart.contentDescription = "Gráfico de tiempo acumulado por hora local. Hora con más tiempo: " +
                (columns.getOrNull(peak)?.let { it.label + ", " + duration(it.value ?: 0L) } ?: "sin registro") + "."
            chart.onSelect = { describe(it) }
            chart.submit(columns, null, peak)
            describe(chart.selected)
            results.addView(chart)
            results.addView(text("Tiempo acumulado en cada hora local (${zone.id}) dentro del filtro.", 12))
            results.addView(readout)
        }

        val modalityNames = listOf("VISUAL_ESTIMATED" to "Lectura estimada", "LISTENING" to "Escucha", "MANUAL" to "Registro manual")
        val shares = ReadingChartModel.shares(f.modalityMs, modalityNames.map { it.first })
        if (shares.size > 1) {
            results.addView(text("Por modalidad", 20, true))
            results.addView(ReadingChartViews.stackedBar(this, shares.map { share ->
                val index = modalityNames.indexOfFirst { it.first == share.key }
                Triple("${modalityNames[index].second} · ${duration(share.ms)} · ${share.percent} %", share.percent,
                    ReadingChartViews.categorical[index])
            }))
            results.addView(text("Las modalidades pueden coincidir en el tiempo; el porcentaje reparte la suma de las tres, no el total neto.", 12))
        }

        results.addView(text("Por libro", 20, true))
        results.addView(text("Los tiempos de libros distintos pueden solaparse; no deben sumarse para obtener el total. Toca un libro para filtrar.", 13))
        val accent = getColor(R.color.bia_accent)
        val longest = result.byBook.maxOfOrNull { it.second } ?: 0L
        fun bookName(hash: String) = books.firstOrNull { it.first == hash }?.second ?: hash.take(12)
        val shown = 10
        result.byBook.take(shown).forEach { (hash, time) ->
            results.addView(ReadingChartViews.barRow(this, bookName(hash), ReadingChartModel.brief(time),
                ReadingChartModel.fraction(time, longest), accent) { book = hash; reload() })
        }
        if (result.byBook.size > shown) results.addView(button("Ver los ${result.byBook.size} libros") {
            MaterialAlertDialogBuilder(this).setTitle("Por libro")
                .setItems(result.byBook.map { (hash, time) -> "${bookName(hash)} · ${duration(time)}" }.toTypedArray()) { _, index ->
                    book = result.byBook[index].first; reload()
                }.setNegativeButton("Cerrar", null).show()
        })

        if (book == null) {
            for ((title, rows) in listOf("Por autor" to result.insights.authors, "Por categoría" to result.insights.categories)) {
                val observed = rows.mapNotNull { row -> row.observedMs?.takeIf { it > 0L }?.let { row to it } }
                if (observed.size < 2) continue
                val top = observed.sortedByDescending { it.second }.take(5)
                results.addView(text(title, 20, true))
                top.forEach { (row, ms) ->
                    results.addView(ReadingChartViews.barRow(this, row.label,
                        ReadingChartModel.brief(ms) + " · " + ReadingChartModel.plural(row.books, "obra", "obras"),
                        ReadingChartModel.fraction(ms, top.first().second), accent, null))
                }
                results.addView(text("Los ${top.size} con más tiempo registrado. Pueden solaparse; no sumar sus tiempos. El resto, en «Cartografía intelectual».", 12))
            }
        }
        addTools()
    }

    private fun showPatterns(result: Result) {
        val p = ReadingPatterns.calculate(result.current.dailyMs, result.scope.window, result.current.hourlyMs)
        val weekdays = listOf("Lunes", "Martes", "Miércoles", "Jueves", "Viernes", "Sábado", "Domingo")
        val message = buildString {
            appendLine("Días con registro: ${result.current.activeDays} de ${p.daysInWindow}")
            appendLine("Tiempo medio por día registrado: " + (p.averageActiveDayMs?.let(::duration) ?: "Sin registro"))
            appendLine("Mayor continuidad registrada: ${p.longestRecordedStreak} días consecutivos")
            appendLine("Media de los últimos 7 días del período: " +
                (p.recent7.averageMs?.let(::duration) ?: "Sin registro") + " (${p.recent7.observedDays} días registrados)")
            appendLine()
            appendLine("Por día de la semana · media de días registrados")
            for ((weekday, a) in p.weekdays) {
                appendLine("${weekdays[weekday - 1]}: " + (a.averageMs?.let(::duration) ?: "Sin registro") +
                    " (${a.observedDays} días)")
            }
            appendLine()
            appendLine("Por mes del año · tiempo acumulado y días observados")
            for ((month, m) in p.months.toSortedMap()) {
                appendLine(java.time.Month.of(month).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()) +
                    ": ${duration(m.totalMs)} (${m.observedDays} días)")
            }
            appendLine()
            appendLine("Por hora local · tiempo acumulado")
            for ((hour, ms) in p.hours) appendLine("%02d:00 · %s".format(hour, duration(ms)))
            appendLine()
            appendLine("Solo actividad registrada. Los días u horas sin registro no son ceros medidos; el patrón mensual no acredita estacionalidad por sí solo.")
        }
        val endpoints = result.buckets.map { it.until.minusDays(1) }
        val rolling = ReadingPatterns.rolling(result.current.dailyMs, result.scope.window, endpoints)
        val trends = buildString {
            appendLine(message)
            appendLine()
            appendLine("Medias móviles de 7, 30 y 90 días")
            appendLine("Media por día registrado; ventanas recortadas al filtro. Cobertura = días registrados / días incluidos.")
            for ((through, samples) in rolling.groupBy { it.through }) {
                appendLine(date(through))
                for (sample in samples) {
                    appendLine("  ${sample.requestedDays} d: " +
                        (sample.averageMs?.let(::duration) ?: "Sin registro") +
                        " (${sample.observedDays}/${sample.calendarDays} días)")
                }
            }
        }
        showTextDialog("Patrones y continuidad", trends)
    }

    private fun askAnalyst(result: Result) {
        if (analysisRunning) { toast("Ya hay una consulta en curso."); return }
        val named = result.byBook.map { (hash, ms) ->
            (result.titles.firstOrNull { it.first == hash }?.second ?: "Obra sin ficha") to ms
        }
        val request = ReadingAnalystRequest.build(result.scope, result.current, result.previous,
            result.insights.portfolio, named, result.candidates)
        val preview = request.fragments.mapIndexed { i, value -> "[${i + 1}] $value" }.joinToString("\n\n")
        MaterialAlertDialogBuilder(this).setTitle("Enviar hechos al analista IA")
            .setMessage("Se enviarán únicamente estos indicadores y títulos a Gemini o Groq según tus claves y autorización de respaldo. No se enviará texto de notas, identificadores ni historial granular.\n\n" + preview)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Enviar") { _, _ ->
                if (analysisRunning) return@setPositiveButton
                analysisRunning = true
                val loading = MaterialAlertDialogBuilder(this).setTitle("Analizando registros")
                    .setMessage("Consultando el proveedor configurado…").setCancelable(false).create()
                loading.show()
                lifecycleScope.launch {
                    try {
                        val answer = withContext(Dispatchers.IO) { ReadingAnalystClient.ask(applicationContext, request) }
                        loading.dismiss()
                        val warning = if (ReadingAnalystRequest.referencesInRange(answer.text, request))
                            "Referencias dentro del conjunto enviado; su interpretación requiere revisión."
                            else "Aviso: la respuesta no contiene referencias válidas suficientes."
                        showTextDialog("Analista IA · " + if (answer.provider == "gemini") "Gemini" else "Groq",
                            warning + "\n\n" + answer.text + "\n\nHechos enviados:\n" + preview)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { toast("No se pudo consultar IA. Comprueba claves, conexión y cuota.") }
                    finally { analysisRunning = false; loading.dismiss() }
                }
            }.show()
    }

    private fun showPortfolio(p: ReadingInsights.Portfolio) {
        val labels = mapOf("PENDING" to "Sin empezar", "WANT_TO_READ" to "Quiero leer", "READING" to "En lectura", "FINISHED" to "Leído", "ABANDONED" to "Abandonado")
        val message = buildString {
            appendLine("Obras en catálogo: ${p.total}")
            for (status in com.javierrb35.bibliotecaia.data.ReadingStatus.entries)
                appendLine("${labels[status.name]}: ${p.statuses[status] ?: 0}")
            appendLine()
            appendLine("Con actividad registrada en el filtro: ${p.observedBooks}")
            appendLine("Sin registro en el filtro: ${p.noActivityRecord}")
            appendLine("Historial de obras sin ficha: ${p.historyWithoutCatalogue}")
            appendLine("El estado procede del catálogo actual; la falta de actividad no implica abandono.")
        }
        showTextDialog("Cartera bibliográfica", message)
    }

    private fun showMap(insights: ReadingInsights.Result) {
        val sections = listOf("Autores" to insights.authors, "Categorías" to insights.categories, "Etiquetas" to insights.tags, "Idiomas" to insights.languages, "Épocas" to insights.eras)
        MaterialAlertDialogBuilder(this).setTitle("Cartografía intelectual")
            .setItems((sections.map { it.first } + listOf("Relaciones por temas", "Relaciones manuales entre obras", "Relaciones entre anotaciones", "Editar idioma y época")).toTypedArray()) { _, index ->
                if (index == sections.size + 3) {
                    ReadingBibliographyDialog.show(this, db, books, book) { reload() }
                    return@setItems
                }
                if (index == sections.size + 2) {
                    AnnotationRelationsDialog.show(this, db)
                    return@setItems
                }
                if (index == sections.size + 1) {
                    ReadingRelationsDialog.show(this, db, books, book)
                    return@setItems
                }
                if (index == sections.size) {
                    val relations = insights.relations.joinToString("\n\n") { relation ->
                        relation.label + " · ${relation.titles.size} obras\n" + relation.titles.joinToString("\n")
                    }.ifBlank { "No hay obras con categorías o etiquetas compartidas." }
                    showTextDialog("Relaciones por temas", relations + "\n\nRelaciones derivadas de etiquetas y categorías reales; no implican afinidad intelectual demostrada.")
                    return@setItems
                }
                val (title, rows) = sections[index]
                val message = rows.joinToString("\n") {
                    "${it.label} · ${it.books} obras · " + (it.observedMs?.let(::duration) ?: "Sin registro")
                }.ifBlank { "No hay datos bibliográficos para este filtro." }
                showTextDialog(title, message + "\n\nLas dimensiones pueden solaparse; no sumar sus tiempos.")
            }.setNegativeButton("Cerrar", null).show()
    }

    private fun showDiary(days: List<ReadingInsights.DiaryDay>, page: Int = 0) {
        if (days.isEmpty()) { showTextDialog("Diario de actividad", "No hay registros fechados en el filtro."); return }
        val pageSize = 50
        val slice = days.drop(page * pageSize).take(pageSize)
        val labels = slice.map { "${date(it.day)} · " +
            (if (it.observedMs > 0) duration(it.observedMs) else "Sin tiempo registrado") +
            " · ${it.books} obras · ${it.annotations} anotaciones" }
        val dialog = MaterialAlertDialogBuilder(this).setTitle("Diario · ${page * pageSize + 1}–${page * pageSize + slice.size} de ${days.size}")
            .setItems(labels.toTypedArray()) { _, index ->
                val day = slice[index].day
                custom = ReadingDashboardFacts.Window(day, day.plusDays(1))
                period = ReadingDashboardView.Period.CUSTOM
                reload()
            }.setNegativeButton("Cerrar", null)
        if (page > 0) dialog.setNeutralButton("Anterior") { _, _ -> showDiary(days, page - 1) }
        if ((page + 1) * pageSize < days.size)
            dialog.setPositiveButton("Siguiente") { _, _ -> showDiary(days, page + 1) }
        dialog.show()
    }

    private fun showTextDialog(title: String, message: String) {
        val value = text(message, 15).apply { setPadding(dp(20), dp(12), dp(20), dp(12)); setTextIsSelectable(true) }
        MaterialAlertDialogBuilder(this).setTitle(title)
            .setView(ScrollView(this).apply { addView(value) })
            .setPositiveButton("Cerrar", null).show()
    }

    private fun choosePeriodicReport(scope: ReadingDashboardView.Scope) {
        val settings = ReadingPeriodicReports.settings(this)
        val latest = ReadingPeriodicReports.latest(this)
        val message = if (settings == null) "Desactivados." else
            "${settings.cadence.label} · ${settings.format.label} · ${settings.mode.title}\n" +
                (latest?.let { "Último período cerrado hasta ${date(it.until.minusDays(1))}." } ?: "Todavía no hay informe generado.")
        val dialog = MaterialAlertDialogBuilder(this).setTitle("Informes periódicos")
            .setMessage(message + "\n\nGeneración local del último período completo, cuando Android permita la ejecución. Conserva el último informe; no envía datos.")
            .setPositiveButton("Configurar") { _, _ ->
                val cadences = ReadingPeriodicReports.Cadence.entries
                MaterialAlertDialogBuilder(this).setTitle("Frecuencia")
                    .setItems(cadences.map { it.label }.toTypedArray()) { _, i ->
                        val formats = ReadingPeriodicReports.Format.entries
                        MaterialAlertDialogBuilder(this).setTitle("Formato")
                            .setItems(formats.map { it.label }.toTypedArray()) { _, j ->
                                MaterialAlertDialogBuilder(this).setTitle("Activar informes periódicos")
                                    .setMessage("Se guardará un informe local con el libro y modalidad seleccionados. No se enviará ni exportará automáticamente.")
                                    .setNegativeButton("Cancelar", null)
                                    .setPositiveButton("Activar") { _, _ ->
                                        try {
                                            ReadingPeriodicReports.configure(applicationContext, cadences[i], formats[j], scope, zone)
                                            toast("Informes periódicos activados.")
                                        } catch (_: Exception) { toast("No se pudo programar el informe.") }
                                    }.show()
                            }.setNegativeButton("Cancelar", null).show()
                    }.setNegativeButton("Cancelar", null).show()
            }.setNegativeButton("Cerrar", null)
        if (settings != null) dialog.setNeutralButton("Opciones") { _, _ ->
            val options = if (latest == null) arrayOf("Desactivar") else arrayOf("Guardar último informe", "Desactivar")
            MaterialAlertDialogBuilder(this).setTitle("Opciones del informe")
                .setItems(options) { _, index ->
                    if (latest != null && index == 0) {
                        periodicExport = latest
                        periodicPicker.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(android.content.Intent.CATEGORY_OPENABLE)
                            type = latest.format.mime
                            putExtra(android.content.Intent.EXTRA_TITLE, "informe-lectura-" + latest.until.minusDays(1) + "." + latest.format.extension)
                        })
                    } else {
                        ReadingPeriodicReports.disable(applicationContext)
                        toast("Informes periódicos desactivados.")
                    }
                }.setNegativeButton("Cerrar", null).show()
        }
        dialog.show()
    }

    private fun chooseReport(result: Result) {
        MaterialAlertDialogBuilder(this).setTitle("Informe de análisis lector")
            .setItems(arrayOf("Markdown (.md)", "Excel (.xlsx)", "PDF (.pdf)")) { _, index ->
                exportScope = result.scope
                exportZone = zone.id
                exportCompare = result.previous != null
                when (index) {
                    0 -> markdownPicker.launch("informe-lectura.md")
                    1 -> excelPicker.launch("informe-lectura.xlsx")
                    2 -> pdfPicker.launch("informe-lectura.pdf")
                }
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun finishReport(uri: Uri?, format: String) {
        val scope = exportScope; val storedZone = exportZone; val compare = exportCompare
        exportScope = null; exportZone = null; exportCompare = false
        if (uri == null || scope == null || storedZone == null) return
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val z = ZoneId.of(storedZone)
                    val report = ReadingPeriodicReports.generate(applicationContext, db, scope, z, compare)
                    val stream = contentResolver.openOutputStream(uri, "wt") ?: error("No destination")
                    stream.use {
                        when (format) {
                            "md" -> it.bufferedWriter(Charsets.UTF_8).use { writer -> ReadingReport.markdown(report, writer) }
                            "xlsx" -> ReadingReport.xlsx(report, it)
                            "pdf" -> ReadingReportPdf.write(report, it)
                            else -> error("Unknown report")
                        }
                    }
                }
                toast("Informe guardado.")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { toast("No se pudo guardar el informe.") }
        }
    }

    private fun chooseExport() {
        val scope = currentScope ?: return
        MaterialAlertDialogBuilder(this).setTitle("Exportar historial filtrado")
            .setItems(arrayOf("Eventos originales · CSV", "Eventos originales · JSON",
                "Correcciones y sus originales · JSON")) { _, which ->
                exportScope = scope; exportZone = zone.id
                when (which) {
                    0 -> csvPicker.launch("lectura.csv")
                    1 -> jsonPicker.launch("lectura.json")
                    2 -> correctionsPicker.launch("correcciones-lectura.json")
                }
            }.setNegativeButton("Cancelar", null).show()
    }
    private fun finishExport(uri: Uri?, json: Boolean, corrections: Boolean = false) {
        val scope = exportScope; val storedZone = exportZone
        exportScope = null; exportZone = null
        if (uri == null || scope == null || storedZone == null) return
        lifecycleScope.launch {
            try {
                val count = withContext(Dispatchers.IO) {
                    val z = ZoneId.of(storedZone)
                    // Stage a consistent Room snapshot in private cache. Slow SAF writes
                    // must not hold a database transaction or retain the full history.
                    val staged = java.io.File.createTempFile("reading-export-", ".tmp", cacheDir)
                    try {
                        val exported = staged.bufferedWriter(Charsets.UTF_8).use { writer ->
                            ReadingFilteredExport.write(db, scope, z, writer, json, corrections)
                        }
                        val stream = contentResolver.openOutputStream(uri, "wt") ?: error("No destination")
                        stream.use { output ->
                            staged.inputStream().use { input ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    output.write(buffer, 0, read)
                                }
                            }
                        }
                        exported
                    } finally { staged.delete() }
                }
                toast(if (corrections) "Correcciones exportadas: $count" else "Eventos exportados: $count")
            } catch (e: CancellationException) { throw e }
            catch (_: ReadingCorrectionExport.MissingOriginal) {
                toast("Faltan eventos originales. Sincroniza el historial y vuelve a exportar.")
            }
            catch (_: Exception) { toast("No se pudo completar la exportación.") }
        }
    }
    private fun date(day: LocalDate) = day.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
    private fun duration(ms: Long): String {
        val seconds = ms / 1000
        return if (seconds >= 3600) "${seconds / 3600} h ${seconds / 60 % 60} min"
            else if (seconds >= 60) "${seconds / 60} min ${seconds % 60} s" else "$seconds s"
    }
    private fun text(value: String, size: Int, heading: Boolean = false) = TextView(this).apply {
        text = value; textSize = size.toFloat(); setTextColor(getColor(R.color.bia_text))
        setPadding(0, dp(4), 0, dp(4))
        if (heading) { setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD); androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) }
    }
    private fun button(value: String, description: String = value, action: () -> Unit) = MaterialButton(this).apply {
        text = value; contentDescription = description; isAllCaps = false; minHeight = dp(48); setOnClickListener { action() }
    }
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()
}
