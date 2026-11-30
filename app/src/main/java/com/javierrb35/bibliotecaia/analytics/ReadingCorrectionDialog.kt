package com.javierrb35.bibliotecaia.analytics

import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.javierrb35.bibliotecaia.data.*
import com.javierrb35.bibliotecaia.sync.ReadingPositionSafSync
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.time.*

/** Correction workflow retains original evidence, and supports undo via a new revision. */
internal object ReadingCorrectionDialog {
    fun show(activity: AppCompatActivity, db: AppDatabase, scope: ReadingDashboardView.Scope,
             books: List<Pair<String,String>>, changed: () -> Unit) {
        val zone = ZoneId.systemDefault()
        activity.lifecycleScope.launch {
            try {
                val rows = withContext(Dispatchers.IO) {
                    val from = scope.window.from.atStartOfDay(zone).toInstant().toEpochMilli().coerceAtLeast(0)
                    val until = scope.window.until.atStartOfDay(zone).toInstant().toEpochMilli()
                    val dao = db.readingActivityDao()
                    val raw = dao.between(from, until).associateBy { it.id }.toMutableMap()
                    EffectiveReadingHistory.between(db, from, until).forEach { row ->
                        if (row.id !in raw) dao.find(row.id)?.let { raw[row.id] = it }
                    }
                    val edits = db.readingAnalyticsEditDao().all().associateBy { it.id }
                    val hashes = scope.dimensions.hashes(db.bookDao().searchDocuments().first(), scope.book)
                    val selected: (ReadingActivityEntity) -> Boolean = {
                        (hashes == null || it.bookHash in hashes) && it.modality in scope.mode.values &&
                            ReadingHourFilter.intersects(it, from, until, zone, scope.dimensions.hours)
                    }
                    raw.values.filter { original ->
                        val edit = edits["event:" + original.id]
                        if (edit == null) selected(original)
                        else ReadingCorrectionExport.matches(original, edit, from, until, selected)
                    }
                        .sortedByDescending { it.startMs }.take(250).map { it to edits["event:" + it.id] }
                }
                if (rows.isEmpty()) { Toast.makeText(activity, "No hay eventos originales en el período.", Toast.LENGTH_LONG).show(); return@launch }
                val labels = rows.map { (row, edit) ->
                    val title = books.firstOrNull { it.first == row.bookHash }?.second ?: "Obra sin ficha"
                    val status = edit?.let { ReadingActivityCorrection.decode(it.payload).action.name } ?: "ORIGINAL"
                    "${Instant.ofEpochMilli(row.startMs).atZone(zone).toLocalDateTime()} · $title · ${row.modality} · $status"
                }
                MaterialAlertDialogBuilder(activity).setTitle("Corregir eventos (hasta 250 recientes; reduce el período)")
                    .setItems(labels.toTypedArray()) { _, i -> choose(activity, db, rows[i].first, rows[i].second, changed) }
                    .setNegativeButton("Cerrar", null).show()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { Toast.makeText(activity, "No se pudo consultar el historial.", Toast.LENGTH_LONG).show() }
        }
    }
    private fun choose(activity: AppCompatActivity, db: AppDatabase, event: ReadingActivityEntity,
                       saved: ReadingAnalyticsEdit?, changed: () -> Unit) {
        fun save(correction: ReadingActivityCorrection) {
            activity.lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        db.readingAnalyticsEditDao().change("event:" + event.id, "CORRECTION", correction.encode(),
                            ReadingPositionSafSync.deviceId(activity.applicationContext), saved)
                    }
                    SharedLibrary.schedule(activity.applicationContext); changed()
                    Toast.makeText(activity, "Corrección guardada. Original conservado.", Toast.LENGTH_LONG).show()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { Toast.makeText(activity, "El registro ha cambiado; vuelve a abrirlo.", Toast.LENGTH_LONG).show() }
            }
        }
        val zone = ZoneId.of(event.zoneId)
        MaterialAlertDialogBuilder(activity).setTitle("Corregir evento")
            .setItems(arrayOf("Cambiar fecha y duración conocida", "Excluir de estadísticas", "Restaurar original")) { _, option ->
                when (option) {
                    0 -> {
                        val current = saved?.let { ReadingActivityCorrection.decode(it.payload).apply(event) } ?: event
                        val view = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(32,16,32,16) }
                        view.addView(TextView(activity).apply { text = "Inicio conocido (AAAA-MM-DDTHH:MM:SS); zona ${zone.id}" })
                        val start = EditText(activity).apply {
                            setSingleLine(true); setText(Instant.ofEpochMilli(current.startMs).atZone(zone).toLocalDateTime().toString())
                        }
                        view.addView(start)
                        view.addView(TextView(activity).apply { text = "Duración conocida (segundos)" })
                        val seconds = EditText(activity).apply {
                            inputType = android.text.InputType.TYPE_CLASS_NUMBER
                            setText(((current.endMs - current.startMs) / 1000).coerceAtLeast(1).toString())
                        }
                        view.addView(seconds)
                        val dialog = MaterialAlertDialogBuilder(activity).setTitle("Corrección manual")
                            .setView(view).setNegativeButton("Cancelar", null).setPositiveButton("Guardar", null).create()
                        dialog.setOnShowListener {
                            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                                val corrected = runCatching {
                                    val local = LocalDateTime.parse(start.text.toString().trim())
                                    val offset = zone.rules.getValidOffsets(local).single()
                                    val from = local.toInstant(offset).toEpochMilli()
                                    val duration = seconds.text.toString().toLong()
                                    require(duration in 1..86400)
                                    val until = Math.addExact(from, duration * 1000)
                                    require(until <= System.currentTimeMillis())
                                    ReadingActivityCorrection(ReadingActivityCorrection.Action.REPLACE, from, until, zone.id)
                                }.getOrNull()
                                if (corrected == null) Toast.makeText(activity, "Fecha/duración inválida o ambigua.", Toast.LENGTH_LONG).show()
                                else { dialog.dismiss(); save(corrected) }
                            }
                        }
                        dialog.show()
                    }
                    else -> MaterialAlertDialogBuilder(activity).setTitle("Confirmar")
                        .setMessage(if (option == 1) "Excluir este evento de los indicadores, conservando el original." else "Volver a utilizar el evento original.")
                        .setNegativeButton("Cancelar", null).setPositiveButton("Confirmar") { _, _ ->
                            save(ReadingActivityCorrection(if (option == 1) ReadingActivityCorrection.Action.EXCLUDE else ReadingActivityCorrection.Action.RESTORE))
                        }.show()
                }
            }.setNegativeButton("Cerrar", null).show()
    }
}
