package com.javierrb35.bibliotecaia.analytics

import android.content.Context
import android.util.AtomicFile
import androidx.work.*
import com.javierrb35.bibliotecaia.data.AppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.time.*
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.TimeUnit

/** Opt-in local reports, one most recent report per configured schedule.
 * WorkManager is inexact, no network, no IA, no external destination without SAF.
 */
internal object ReadingPeriodicReports {
    enum class Cadence(val label: String) { WEEKLY("Semanal"), MONTHLY("Mensual") }
    enum class Format(val label: String, val extension: String, val mime: String) {
        MARKDOWN("Markdown", "md", "text/markdown"),
        EXCEL("Excel", "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        PDF("PDF", "pdf", "application/pdf")
    }
    data class Settings(val cadence: Cadence, val format: Format, val book: String?,
                        val mode: ReadingDashboardView.Mode, val zone: ZoneId, val token: String,
                        val dimensions: ReadingDimensions = ReadingDimensions())
    private const val WORK = "reading-periodic-report"
    private const val PREFIX = "reading-periodic-latest-"
    private fun file(context: Context, token: String, until: LocalDate): File {
        require(token.matches(Regex("[a-f0-9-]{36}")))
        return File(context.filesDir, PREFIX + token + "-" + until.toString())
    }
    private fun clearObsolete(context: Context, keep: File? = null) {
        context.filesDir.listFiles().orEmpty().filter { it.name.startsWith(PREFIX) &&
            it.name != keep?.name && it.name != keep?.name + ".bak" && it.name != keep?.name + ".new" }
            .forEach { it.delete() }
    }
    private fun prefs(context: Context) = context.getSharedPreferences("reading_periodic_report", Context.MODE_PRIVATE)
    fun settings(context: Context): Settings? {
        val p = prefs(context)
        return runCatching {
            if (!p.getBoolean("enabled", false)) return null
            Settings(Cadence.valueOf(requireNotNull(p.getString("cadence", null))),
                Format.valueOf(requireNotNull(p.getString("format", null))),
                p.getString("book", null), ReadingDashboardView.Mode.valueOf(requireNotNull(p.getString("mode", null))),
                ZoneId.of(requireNotNull(p.getString("zone", null))), requireNotNull(p.getString("token", null)), ReadingDimensions.decode(p.getString("dimensions", "").orEmpty()))
        }.getOrNull()
    }
    fun completedWindow(cadence: Cadence, today: LocalDate): ReadingDashboardFacts.Window {
        val end = when (cadence) {
            Cadence.WEEKLY -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            Cadence.MONTHLY -> today.withDayOfMonth(1)
        }
        return ReadingDashboardFacts.Window(if (cadence == Cadence.WEEKLY) end.minusWeeks(1) else end.minusMonths(1), end)
    }
    @Synchronized fun configure(context: Context, cadence: Cadence, format: Format, scope: ReadingDashboardView.Scope, zone: ZoneId) {
        val token = java.util.UUID.randomUUID().toString()
        check(prefs(context).edit().clear().putBoolean("enabled", true).putString("cadence", cadence.name)
            .putString("format", format.name).putString("book", scope.book).putString("mode", scope.mode.name)
            .putString("zone", zone.id).putString("token", token).putString("dimensions", scope.dimensions.encode()).commit())
        clearObsolete(context)
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.REPLACE,
            PeriodicWorkRequestBuilder<ReadingPeriodicReportWorker>(24, TimeUnit.HOURS).build())
    }
    @Synchronized fun disable(context: Context) {
        prefs(context).edit().clear().commit()
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
        // Only the application-owned generated report; never an exported user file.
        clearObsolete(context)
    }
    data class Latest(val format: Format, val until: LocalDate, val token: String)
    @Synchronized fun latest(context: Context): Latest? {
        val s = settings(context) ?: return null
        val p = prefs(context)
        val until = p.getString("completed", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        if (!file(context, s.token, until).isFile) return null
        return Latest(s.format, until, s.token)
    }
    @Synchronized fun copyLatest(context: Context, token: String, until: String, format: Format, output: java.io.OutputStream) {
        val current = latest(context)
        require(current != null && current.token == token && current.until.toString() == until && current.format == format)
        AtomicFile(file(context, token, current.until)).openRead().use { it.copyTo(output) }
    }
    @Synchronized fun publish(context: Context, expected: Settings, until: LocalDate, file: File) {
        if (settings(context) != expected) return
        val target = file(context, expected.token, until)
        val atomic = AtomicFile(target)
        val out = atomic.startWrite()
        try {
            file.inputStream().use { it.copyTo(out) }
            atomic.finishWrite(out)
        } catch (e: Exception) {
            atomic.failWrite(out)
            throw e
        }
        check(prefs(context).edit().putString("completed", until.toString()).commit())
        clearObsolete(context, target)
    }
    suspend fun generate(context: Context, db: AppDatabase, scope: ReadingDashboardView.Scope, zone: ZoneId, compare: Boolean): ReadingReport.Document {
        val window = scope.window
        fun stamp(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli().coerceAtLeast(0)
        val priorWindow = if (compare) window.previous() else null
        val catalogue = db.bookDao().searchDocuments().first()
        val hashes = scope.dimensions.hashes(catalogue, scope.book)
        val summary = ReadingSummary.load(context, db, catalogue, scope, zone, priorWindow)
        val current = summary.current
        val prior = summary.previous
        val names = catalogue.associate { it.book.contentHash to it.book.title }
        val byBook = summary.byBook.map { (hash, time) -> (names[hash] ?: "Obra sin ficha · " + hash.take(12)) to time }
        val insights = summary.insights
        var datedHistory = 0L
        var undatedHistory = 0L
        var afterHistory = ""
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val page = db.readingAnalyticsEditDao().kindPage("HISTORICAL", afterHistory, 256)
            if (page.isEmpty()) break
            for (edit in page) {
                val record = com.javierrb35.bibliotecaia.data.HistoricalReading.decode(edit.payload)
                if (record.deleted || (hashes != null && record.bookHash !in hashes)) continue
                if (record.date == null) undatedHistory++
                else if (record.date >= window.from && record.date < window.until) datedHistory++
            }
            afterHistory = page.last().id
        }
        return ReadingReport.build(scope, zone, scope.book?.let { names[it] ?: "Obra sin ficha" }, current, prior, insights, byBook)
            .let { report -> report.copy(rows = report.rows + listOf(
                ReadingReport.Row("Histórico no medido", "Recuerdos fechados", datedHistory, "registros",
                    "Fecha dentro del período; sin duración medida"),
                ReadingReport.Row("Histórico no medido", "Recuerdos sin fecha", undatedHistory, "registros",
                    "Fecha desconocida; no asignados al período ni al tiempo registrado"))) }
    }
    /** Shared execution path: scheduled worker and isolated device regression. */
    internal suspend fun runReport(context: Context,
        database: () -> AppDatabase = { AppDatabase.get(context) },
        today: (ZoneId) -> LocalDate = { LocalDate.now(it) }
    ): ListenableWorker.Result = withContext(Dispatchers.IO) {
        val settings = settings(context) ?: return@withContext ListenableWorker.Result.success()
        val window = completedWindow(settings.cadence, today(settings.zone))
        if (latest(context)?.until == window.until) return@withContext ListenableWorker.Result.success()
        val temp = File.createTempFile("reading-report-", ".tmp", context.cacheDir)
        try {
            val report = generate(context, database(),
                ReadingDashboardView.Scope(window, settings.book, settings.mode, settings.dimensions), settings.zone, true)
            temp.outputStream().use { output ->
                when (settings.format) {
                    Format.MARKDOWN -> output.bufferedWriter(Charsets.UTF_8).use { ReadingReport.markdown(report, it) }
                    Format.EXCEL -> ReadingReport.xlsx(report, output)
                    Format.PDF -> ReadingReportPdf.write(report, output)
                }
            }
            publish(context, settings, window.until, temp)
            ListenableWorker.Result.success()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { ListenableWorker.Result.retry() }
        finally { temp.delete() }
    }
}

class ReadingPeriodicReportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = ReadingPeriodicReports.runReport(applicationContext)
}
