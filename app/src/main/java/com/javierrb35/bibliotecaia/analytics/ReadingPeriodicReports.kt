package com.javierrb35.bibliotecaia.analytics

import android.content.Context
import android.util.AtomicFile
import androidx.work.*
import com.javierrb35.bibliotecaia.data.AppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
    suspend fun generate(db: AppDatabase, scope: ReadingDashboardView.Scope, zone: ZoneId, compare: Boolean): ReadingReport.Document {
        val window = scope.window
        fun stamp(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli().coerceAtLeast(0)
        val priorWindow = if (compare) window.previous() else null
        val catalogue = db.bookDao().searchDocuments().first()
        val hashes = scope.dimensions.hashes(catalogue, scope.book)
        val from = stamp(priorWindow?.from ?: window.from)
        val until = stamp(window.until)
        val rows = ReadingHourFilter.clip(EffectiveReadingHistory.between(db, from, until)
            .filter { hashes == null || it.bookHash in hashes }, from, until, zone, scope.dimensions.hours)
        val current = ReadingDashboardFacts.calculate(rows, window, zone, hashes, scope.mode.values)
        val prior = priorWindow?.let { ReadingDashboardFacts.calculate(rows, it, zone, hashes, scope.mode.values) }
        val names = catalogue.associate { it.book.contentHash to it.book.title }
        val byBook = ReadingDashboardView.select(rows, scope, zone).groupBy { it.bookHash }.map { (hash, events) ->
            (names[hash] ?: "Obra sin ficha · " + hash.take(12)) to
                ReadingTimeAnalytics.totalMs(events.map { it.interval() }, stamp(window.from), stamp(window.until))
        }.sortedByDescending { it.second }
        val insights = ReadingInsights.calculate(catalogue, rows, db.readingDao().allNotes(), scope, zone)
        val historical = db.readingAnalyticsEditDao().all().filter { it.kind == "HISTORICAL" }
            .map { com.javierrb35.bibliotecaia.data.HistoricalReading.decode(it.payload) }
            .filter { !it.deleted && (hashes == null || it.bookHash in hashes) &&
                (it.date == null || (it.date >= window.from && it.date < window.until)) }
        return ReadingReport.build(scope, zone, scope.book?.let { names[it] ?: "Obra sin ficha" }, current, prior, insights, byBook)
            .let { report -> report.copy(rows = report.rows + listOf(
                ReadingReport.Row("Histórico no medido", "Recuerdos fechados", historical.count { it.date != null }.toLong(), "registros",
                    "Fecha dentro del período; sin duración medida"),
                ReadingReport.Row("Histórico no medido", "Recuerdos sin fecha", historical.count { it.date == null }.toLong(), "registros",
                    "Fecha desconocida; no asignados al período ni al tiempo registrado"))) }
    }
}

class ReadingPeriodicReportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val settings = ReadingPeriodicReports.settings(applicationContext) ?: return@withContext Result.success()
        val window = ReadingPeriodicReports.completedWindow(settings.cadence, LocalDate.now(settings.zone))
        if (ReadingPeriodicReports.latest(applicationContext)?.until == window.until) return@withContext Result.success()
        val temp = File.createTempFile("reading-report-", ".tmp", applicationContext.cacheDir)
        try {
            val report = ReadingPeriodicReports.generate(AppDatabase.get(applicationContext),
                ReadingDashboardView.Scope(window, settings.book, settings.mode, settings.dimensions), settings.zone, true)
            temp.outputStream().use { output ->
                when (settings.format) {
                    ReadingPeriodicReports.Format.MARKDOWN -> output.bufferedWriter(Charsets.UTF_8).use { ReadingReport.markdown(report, it) }
                    ReadingPeriodicReports.Format.EXCEL -> ReadingReport.xlsx(report, output)
                    ReadingPeriodicReports.Format.PDF -> ReadingReportPdf.write(report, output)
                }
            }
            ReadingPeriodicReports.publish(applicationContext, settings, window.until, temp)
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { Result.retry() }
        finally { temp.delete() }
    }
}
