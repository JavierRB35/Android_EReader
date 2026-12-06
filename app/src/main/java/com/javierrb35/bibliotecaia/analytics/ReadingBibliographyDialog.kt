package com.javierrb35.bibliotecaia.analytics

import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.javierrb35.bibliotecaia.data.*
import com.javierrb35.bibliotecaia.sync.ReadingPositionSafSync
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import kotlinx.coroutines.*

internal object ReadingBibliographyDialog {
    fun show(activity: AppCompatActivity, db: AppDatabase, books: List<Pair<String,String>>,
             selectedBook: String?, changed: () -> Unit): Job? {
        val choices = books.distinctBy { it.first }
        if (choices.isEmpty()) { toast(activity, "No hay obras en el catálogo."); return null }
        val selected = choices.firstOrNull { it.first == selectedBook }
        if (selected != null) return edit(activity, db, selected, changed)
        MaterialAlertDialogBuilder(activity).setTitle("Idioma y época de una obra")
            .setItems(choices.map { it.second }.toTypedArray()) { _, index ->
                edit(activity, db, choices[index], changed)
            }.setNegativeButton("Cancelar", null).show()
        return null
    }

    private fun edit(activity: AppCompatActivity, db: AppDatabase, book: Pair<String,String>, changed: () -> Unit) =
        activity.lifecycleScope.launch {
            try {
                val empty = ReadingBibliographicProfile(book.first)
                val old = withContext(Dispatchers.IO) { db.readingAnalyticsEditDao().find(empty.id) }
                val value = old?.let { ReadingBibliographicProfile.decode(it.payload) }?.takeUnless { it.deleted } ?: empty
                val layout = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    val pad = (20 * resources.displayMetrics.density).toInt()
                    setPadding(pad, pad / 2, pad, pad / 2)
                }
                layout.addView(TextView(activity).apply {
                    text = "Datos opcionales para cartografía y filtros. Deja vacío lo desconocido. La época es tu clasificación de la obra."
                })
                fun field(label: String, text: String, max: Int): EditText {
                    layout.addView(TextView(activity).apply { this.text = label })
                    return EditText(activity).apply {
                        hint = label; setText(text); setSingleLine()
                        filters = arrayOf(android.text.InputFilter.LengthFilter(max))
                        layout.addView(this)
                    }
                }
                val language = field("Idioma", value.language, 80)
                val era = field("Época", value.era, 120)
                val dialog = MaterialAlertDialogBuilder(activity).setTitle(book.second)
                    .setView(layout).setNegativeButton("Cancelar", null).setPositiveButton("Guardar", null).create()
                dialog.setOnShowListener {
                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val candidate = runCatching { value.copy(language = language.text.toString().trim(),
                            era = era.text.toString().trim(), deleted = language.text.isBlank() && era.text.isBlank()) }.getOrNull()
                        if (candidate == null) { toast(activity, "Revisa idioma y época."); return@setOnClickListener }
                        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = false
                        activity.lifecycleScope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    db.readingAnalyticsEditDao().change(candidate.id, "BOOK_PROFILE", candidate.encode(),
                                        ReadingPositionSafSync.deviceId(activity.applicationContext), old)
                                }
                                SharedLibrary.schedule(activity.applicationContext)
                                dialog.dismiss()
                                changed()
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) {
                                dialog.dismiss()
                                toast(activity, "Los datos han cambiado o no se pudieron guardar. Vuelve a abrir la obra.")
                            }
                        }
                    }
                }
                dialog.show()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { toast(activity, "No se pudieron abrir los datos bibliográficos.") }
        }
    private fun toast(activity: AppCompatActivity, value: String) = Toast.makeText(activity, value, Toast.LENGTH_LONG).show()
}
