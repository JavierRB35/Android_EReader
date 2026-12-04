package com.javierrb35.bibliotecaia.analytics

import java.io.OutputStream
import java.io.Writer
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Same locally computed facts as the dashboard. Null is unknown, not measured zero. */
internal object ReadingReport {
    data class Row(val section: String, val label: String, val value: Long?, val unit: String, val note: String = "")
    data class Document(val title: String, val rows: List<Row>)

    fun build(scope: ReadingDashboardView.Scope, zone: ZoneId, bookTitle: String?,
              facts: ReadingDashboardFacts.Facts, previous: ReadingDashboardFacts.Facts?,
              insights: ReadingInsights.Result, byBook: List<Pair<String, Long>>): Document {
        val rows = mutableListOf<Row>()
        rows.add(Row("Ámbito", "Período", null, "", "${scope.window.from} – ${scope.window.until.minusDays(1)}"))
        rows.add(Row("Ámbito", "Zona horaria", null, "", zone.id))
        rows.add(Row("Ámbito", "Modalidad", null, "", scope.mode.title))
        rows.add(Row("Ámbito", "Obra", null, "", bookTitle ?: "Todos los libros"))
        scope.dimensions.labels().forEach { rows.add(Row("Ámbito", "Filtro", null, "", it)) }
        rows.add(Row("Metodología", "Cobertura", null, "", "Solo registros disponibles. Ausencia de registro no equivale a ausencia de lectura."))
        rows.add(Row("Metodología", "Tiempo", null, "", "Unión de intervalos; dimensiones y libros pueden solaparse. La actividad no mide comprensión."))
        val note = if (facts.observed) "" else "Sin registro"
        rows.add(Row("Indicadores", "Tiempo registrado", facts.totalMs.takeIf { facts.observed }, "ms", note))
        rows.add(Row("Indicadores", "Días con actividad", facts.activeDays.toLong().takeIf { facts.observed }, "días", note))
        rows.add(Row("Indicadores", "Obras con actividad", facts.books.toLong().takeIf { facts.observed }, "obras", note))
        rows.add(Row("Indicadores", "Sesiones registradas", facts.sessions.toLong().takeIf { facts.observed }, "sesiones", note))
        rows.add(Row("Indicadores", "Avance observado", facts.advanceUnits, "unidades UTF-16",
            "Cobertura de rangos estimados por motor/sección; no palabras, páginas ni comprensión"))
        rows.add(Row("Indicadores", "Repetición observada", facts.repeatedUnits, "unidades UTF-16",
            "Rangos repetidos con observaciones no simultáneas dentro del filtro; ausencia de evidencia es desconocida"))
        ReadingDiagnostics.metrics(facts, insights).forEach { metric ->
            rows.add(Row("Diagnóstico", metric.label, metric.value, metric.unit, metric.note))
        }
        val patterns = ReadingPatterns.calculate(facts.dailyMs, scope.window, facts.hourlyMs)
        rows.add(Row("Continuidad", "Días del período", patterns.daysInWindow, "días"))
        rows.add(Row("Continuidad", "Mayor racha registrada", patterns.longestRecordedStreak.toLong().takeIf { facts.observed }, "días", note))
        rows.add(Row("Continuidad", "Tiempo medio por día registrado", patterns.averageActiveDayMs, "ms", note))
        rows.add(Row("Continuidad", "Media últimos 7 días registrados", patterns.recent7.averageMs, "ms",
            "${patterns.recent7.observedDays} días registrados"))
        val endpoints = ReadingDashboardView.buckets(scope.window, facts).map { it.until.minusDays(1) }
        ReadingPatterns.rolling(facts.dailyMs, scope.window, endpoints).forEach { sample ->
            rows.add(Row("Medias móviles", "${sample.through} · ${sample.requestedDays} días",
                sample.averageMs, "ms/día registrado",
                "${sample.observedDays}/${sample.calendarDays} días registrados; ventana recortada al filtro"))
        }
        patterns.weekdays.forEach { (weekday, average) ->
            rows.add(Row("Día de semana", java.time.DayOfWeek.of(weekday).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale("es")),
                average.averageMs, "ms", "${average.observedDays} días registrados"))
        }
        patterns.months.toSortedMap().forEach { (month, observed) ->
            rows.add(Row("Mes del año", java.time.Month.of(month).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale("es")),
                observed.totalMs, "ms", "${observed.observedDays} días registrados; no acredita estacionalidad"))
        }
        patterns.hours.forEach { (hour, ms) -> rows.add(Row("Hora local", "%02d:00".format(hour), ms, "ms")) }
        previous?.let { rows.add(Row("Comparación", "Período anterior equivalente",
            it.totalMs.takeIf { _ -> it.observed }, "ms", if (it.observed) "Solo registros disponibles" else "Sin registro")) }
        facts.modalityMs.toSortedMap().forEach { (mode, ms) -> rows.add(Row("Modalidades", mode, ms, "ms", "No sumar modalidades solapadas")) }
        val p = insights.portfolio
        rows.add(Row("Cartera actual", "Obras en catálogo", p.total.toLong(), "obras"))
        for (state in com.javierrb35.bibliotecaia.data.ReadingStatus.entries)
            rows.add(Row("Cartera actual", state.name, (p.statuses[state] ?: 0).toLong(), "obras"))
        rows.add(Row("Cartera actual", "Sin registro en el filtro", p.noActivityRecord.toLong(), "obras", "No implica abandono"))
        rows.add(Row("Cartera actual", "Historial sin ficha", p.historyWithoutCatalogue.toLong(), "obras"))
        for ((title, ms) in byBook) rows.add(Row("Por libro", title, ms, "ms"))
        for ((section, dimensions) in listOf("Autores" to insights.authors, "Categorías" to insights.categories, "Etiquetas" to insights.tags, "Idiomas" to insights.languages, "Épocas" to insights.eras)) {
            for (d in dimensions) rows.add(Row(section, d.label, d.observedMs, "ms",
                "${d.books} obras" + if (d.observedMs == null) "; sin registro" else ""))
        }
        for (day in insights.diary) {
            rows.add(Row("Diario", day.day.toString(), day.observedMs.takeIf { it > 0 }, "ms",
                "${day.books} obras; ${day.annotations} anotaciones" + if (day.observedMs == 0L) "; sin tiempo registrado" else ""))
        }
        return Document("Informe de lectura — Biblioteca IA", rows)
    }

    private fun md(s: String) = s.replace("\\", "\\\\").replace("|", "\\|")
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\r", " ").replace("\n", " ")
    fun markdown(report: Document, output: Writer) {
        output.write("# " + md(report.title) + "\n\n")
        output.write("| Sección | Indicador | Valor | Unidad | Observación |\n|---|---|---:|---|---|\n")
        for (row in report.rows) output.write(listOf(row.section, row.label, row.value?.toString().orEmpty(), row.unit, row.note)
            .joinToString(" | ", "| ", " |\n") { md(it) })
    }

    private fun xml(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (cp == 9 || cp == 10 || cp == 13 || cp in 32..0xd7ff || cp in 0xe000..0xfffd || cp in 0x10000..0x10ffff) {
                when (cp) {
                    38 -> append("&amp;")
                    60 -> append("&lt;")
                    62 -> append("&gt;")
                    34 -> append("&quot;")
                    else -> appendCodePoint(cp)
                }
            }
            i += Character.charCount(cp)
        }
    }

    /** Dependency-free real Office Open XML workbook. All user strings are inline text,
     * never formulas, including titles that begin with '='. Numeric values remain numeric. */
    fun xlsx(report: Document, output: OutputStream) {
        require(report.rows.size <= 1_048_575) { "Informe demasiado grande para una hoja de Excel." }
        ZipOutputStream(output.buffered()).use { zip ->
            fun entry(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            entry("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""")
            entry("_rels/.rels", """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            entry("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Análisis lector" sheetId="1" r:id="rId1"/></sheets></workbook>""")
            entry("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            fun write(s: String) = zip.write(s.toByteArray(Charsets.UTF_8))
            fun cell(column: Char, index: Int, value: String) {
                require(value.length <= 32767) { "Texto demasiado largo para una celda de Excel." }
                write("<c r=\"$column$index\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${xml(value)}</t></is></c>")
            }
            write("""<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><cols><col min="1" max="1" width="22" customWidth="1"/><col min="2" max="2" width="48" customWidth="1"/><col min="3" max="4" width="18" customWidth="1"/><col min="5" max="5" width="72" customWidth="1"/></cols><sheetData><row r="1">""")
            listOf("Sección", "Indicador", "Valor", "Unidad", "Observación").forEachIndexed { i, label -> cell('A' + i, 1, label) }
            write("</row>")
            report.rows.forEachIndexed { i, row ->
                val index = i + 2
                write("<row r=\"$index\">")
                cell('A', index, row.section); cell('B', index, row.label)
                row.value?.let { write("<c r=\"C$index\"><v>$it</v></c>") }
                cell('D', index, row.unit); cell('E', index, row.note)
                write("</row>")
            }
            write("</sheetData></worksheet>")
            zip.closeEntry()
        }
    }
}
