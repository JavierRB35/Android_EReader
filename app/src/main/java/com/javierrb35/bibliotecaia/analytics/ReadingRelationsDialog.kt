package com.javierrb35.bibliotecaia.analytics

import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.javierrb35.bibliotecaia.data.*
import com.javierrb35.bibliotecaia.sync.ReadingPositionSafSync
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import kotlinx.coroutines.*

internal object ReadingRelationsDialog {
    fun show(activity: AppCompatActivity, db: AppDatabase, books: List<Pair<String,String>>, selectedBook: String?) {
        activity.lifecycleScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { db.readingAnalyticsEditDao().all().filter { it.kind == "BOOK_RELATION" } }
                val active = saved.map { it to ReadingBookRelation.decode(it.payload) }.filter { (_, r) ->
                    !r.deleted && (selectedBook == null || selectedBook == r.first || selectedBook == r.second)
                }
                fun title(hash: String) = books.firstOrNull { it.first == hash }?.second ?: "Obra sin ficha · " + hash.take(12)
                val labels = active.map { (_, r) -> "${title(r.first)} ↔ ${title(r.second)}\n${r.note}" }
                MaterialAlertDialogBuilder(activity).setTitle("Relaciones manuales entre obras")
                    .setItems((listOf("Añadir relación") + labels).toTypedArray()) { _, index ->
                        if (index == 0) {
                            val choices = books.distinctBy { it.first }
                            if (choices.size < 2) {
                                Toast.makeText(activity, "Se necesitan dos obras distintas.", Toast.LENGTH_LONG).show()
                            } else {
                                fun chooseSecond(first: Pair<String,String>) {
                                    val others = choices.filter { it.first != first.first }
                                    MaterialAlertDialogBuilder(activity).setTitle("Segunda obra")
                                        .setItems(others.map { it.second }.toTypedArray()) { _, i ->
                                            val second = others[i]
                                            val candidate = ReadingBookRelation.between(first.first, second.first, "Relación")
                                            val old = saved.firstOrNull { it.id == candidate.id }
                                            edit(activity, db, candidate, old) { show(activity, db, books, selectedBook) }
                                        }.setNegativeButton("Cancelar", null).show()
                                }
                                val first = choices.firstOrNull { it.first == selectedBook }
                                if (first != null) chooseSecond(first)
                                else MaterialAlertDialogBuilder(activity).setTitle("Primera obra")
                                    .setItems(choices.map { it.second }.toTypedArray()) { _, i -> chooseSecond(choices[i]) }
                                    .setNegativeButton("Cancelar", null).show()
                            }
                        } else {
                            val (old, relation) = active[index - 1]
                            MaterialAlertDialogBuilder(activity).setTitle("Relación manual")
                                .setMessage(labels[index - 1])
                                .setNegativeButton("Cerrar", null)
                                .setNeutralButton("Eliminar") { _, _ ->
                                    MaterialAlertDialogBuilder(activity).setTitle("Eliminar relación")
                                        .setMessage("No se eliminará ninguna obra ni anotación.")
                                        .setNegativeButton("Cancelar", null)
                                        .setPositiveButton("Eliminar") { _, _ ->
                                            save(activity, db, relation.copy(deleted = true), old) { show(activity, db, books, selectedBook) }
                                        }.show()
                                }.setPositiveButton("Editar") { _, _ ->
                                    edit(activity, db, relation, old) { show(activity, db, books, selectedBook) }
                                }.show()
                        }
                    }.setNegativeButton("Cerrar", null).show()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { Toast.makeText(activity, "No se pudieron abrir las relaciones.", Toast.LENGTH_LONG).show() }
        }
    }

    private fun edit(activity: AppCompatActivity, db: AppDatabase, relation: ReadingBookRelation,
                     old: ReadingAnalyticsEdit?, changed: () -> Unit) {
        val input = EditText(activity).apply {
            hint = "Motivo de la relación"
            setText(old?.let { ReadingBookRelation.decode(it.payload).note }.orEmpty())
            filters = arrayOf(android.text.InputFilter.LengthFilter(2000))
        }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("Motivo de la relación")
            .setView(input).setNegativeButton("Cancelar", null).setPositiveButton("Guardar", null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (input.text.isBlank()) Toast.makeText(activity, "Indica el vínculo entre las obras.", Toast.LENGTH_SHORT).show()
                else { dialog.dismiss(); save(activity, db, relation.copy(note = input.text.toString().trim(), deleted = false), old, changed) }
            }
        }
        dialog.show()
    }
    private fun save(activity: AppCompatActivity, db: AppDatabase, relation: ReadingBookRelation,
                     old: ReadingAnalyticsEdit?, changed: () -> Unit) {
        activity.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    db.readingAnalyticsEditDao().change(relation.id, "BOOK_RELATION", relation.encode(),
                        ReadingPositionSafSync.deviceId(activity.applicationContext), old)
                }
                SharedLibrary.schedule(activity.applicationContext)
                changed()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { Toast.makeText(activity, "La relación ha cambiado; vuelve a abrirla.", Toast.LENGTH_LONG).show() }
        }
    }
}
