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
import java.time.LocalDate
import java.util.UUID

internal object HistoricalReadingDialog {
    fun show(activity: AppCompatActivity, db: AppDatabase, books: List<Pair<String,String>>, scope: ReadingDashboardView.Scope,
             allDates: Boolean = false) {
        activity.lifecycleScope.launch {
            try {
                val (hashes, records) = withContext(Dispatchers.IO) {
                    val hashes = scope.dimensions.hashes(db.bookDao().searchDocuments().first(), scope.book)
                    val records = db.readingAnalyticsEditDao().all().filter { it.kind == "HISTORICAL" }.map {
                        it to HistoricalReading.decode(it.payload)
                    }.filter { (_, row) -> row.visibleIn(hashes, scope.window.from, scope.window.until, allDates) }
                        .sortedWith(compareByDescending<Pair<ReadingAnalyticsEdit, HistoricalReading>> { it.second.date }
                            .thenBy { it.first.id })
                    hashes to records
                }
                // A successfully saved recollection must remain accessible even
                // if its explicit date precedes every measured session.
                fun afterSave(saved: HistoricalReading) {
                    show(activity, db, books, scope,
                        allDates || !saved.visibleIn(hashes, scope.window.from, scope.window.until))
                }
                fun title(hash: String) = books.firstOrNull { it.first == hash }?.second ?: "Obra sin ficha"
                val labels = records.map { (_, r) -> "${title(r.bookHash)} · ${r.date ?: "Fecha desconocida"}\n${r.note}" }
                val dateToggle = if (allDates) "Solo período seleccionado" else "Todos los recuerdos (sin filtro temporal)"
                MaterialAlertDialogBuilder(activity).setTitle("Histórico no medido")
                    .setItems((listOf("Añadir recuerdo de lectura", dateToggle) + labels).toTypedArray()) { _, i ->
                        if (i == 1) {
                            show(activity, db, books, scope, !allDates)
                        } else if (i == 0) {
                            val choices = books.filter { hashes == null || it.first in hashes }
                            if (choices.isEmpty()) { Toast.makeText(activity,"No hay obras.",Toast.LENGTH_SHORT).show() }
                            else MaterialAlertDialogBuilder(activity).setTitle("Obra")
                                .setItems(choices.map { it.second }.toTypedArray()) { _, j ->
                                    edit(activity, db, HistoricalReading(UUID.randomUUID().toString(), choices[j].first, null, "Lectura recordada"), null, ::afterSave)
                                }.setNegativeButton("Cancelar",null).show()
                        } else {
                            val (old,row) = records[i-2]
                            MaterialAlertDialogBuilder(activity).setTitle(title(row.bookHash)).setMessage(labels[i-2])
                                .setNegativeButton("Cerrar",null)
                                .setPositiveButton("Editar") { _,_ -> edit(activity, db, row, old, ::afterSave) }
                                .setNeutralButton("Eliminar") { _,_ ->
                                    MaterialAlertDialogBuilder(activity).setTitle("Eliminar recuerdo")
                                        .setMessage("No afecta a las sesiones medidas ni al libro.")
                                        .setNegativeButton("Cancelar",null).setPositiveButton("Eliminar") { _,_ ->
                                            save(activity,db,row.copy(deleted=true),old) { show(activity,db,books,scope,allDates) }
                                        }.show()
                                }.show()
                        }
                    }.setNegativeButton("Cerrar",null).show()
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { Toast.makeText(activity,"No se pudo consultar el histórico.",Toast.LENGTH_LONG).show() }
        }
    }
    private fun edit(activity: AppCompatActivity, db: AppDatabase, row: HistoricalReading, old: ReadingAnalyticsEdit?, done: (HistoricalReading) -> Unit) {
        val layout = LinearLayout(activity).apply { orientation=LinearLayout.VERTICAL; setPadding(32,16,32,16) }
        layout.addView(TextView(activity).apply { text="Fecha exacta, si la recuerdas (AAAA-MM-DD). Vacío si es desconocida. No se contabiliza tiempo." })
        val date=EditText(activity).apply { setSingleLine(); setText(row.date?.toString().orEmpty()) }
        layout.addView(date)
        val note=EditText(activity).apply { hint="Recuerdo, procedencia o contexto"; setText(if(old==null) "" else row.note); filters=arrayOf(android.text.InputFilter.LengthFilter(4000)) }
        layout.addView(note)
        val dialog=MaterialAlertDialogBuilder(activity).setTitle("Registro histórico voluntario")
            .setView(layout).setNegativeButton("Cancelar",null).setPositiveButton("Guardar",null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val next=runCatching {
                    val day=date.text.toString().trim().takeIf { it.isNotEmpty() }?.let(LocalDate::parse)
                    require(day == null || day <= LocalDate.now())
                    row.copy(date=day,note=note.text.toString().trim())
                }.getOrNull()
                if(next==null) Toast.makeText(activity,"Introduce una fecha válida o un recuerdo.",Toast.LENGTH_LONG).show()
                else { dialog.dismiss(); save(activity,db,next,old) { done(next) } }
            }
        }
        dialog.show()
    }
    private fun save(activity: AppCompatActivity, db: AppDatabase,row: HistoricalReading,old: ReadingAnalyticsEdit?,done:()->Unit) {
        activity.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    db.readingAnalyticsEditDao().change(row.id,"HISTORICAL",row.encode(),ReadingPositionSafSync.deviceId(activity.applicationContext),old)
                }
                SharedLibrary.schedule(activity.applicationContext); done()
            } catch(e:CancellationException){throw e}
            catch(_:Exception){Toast.makeText(activity,"El registro cambió; vuelve a abrirlo.",Toast.LENGTH_LONG).show()}
        }
    }
}
