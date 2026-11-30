package com.javierrb35.bibliotecaia.analytics

import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.room.withTransaction
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.sync.ReadingPositionSafSync
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

internal object ManualReadingDialog {
    fun show(activity: AppCompatActivity, db: AppDatabase, books: List<Pair<String, String>>, changed: () -> Unit) {
        if (books.isEmpty()) {
            Toast.makeText(activity, "No hay obras para asociar la actividad.", Toast.LENGTH_LONG).show()
            return
        }
        MaterialAlertDialogBuilder(activity).setTitle("Obra del registro voluntario")
            .setItems(books.map { it.second }.toTypedArray()) { _, index ->
                edit(activity, db, books[index], changed)
            }.setNegativeButton("Cancelar", null).show()
    }
    private fun edit(activity: AppCompatActivity, db: AppDatabase, book: Pair<String, String>, changed: () -> Unit) {
        val zone = ZoneId.systemDefault()
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad)
        }
        fun field(label: String, numeric: Boolean): EditText {
            content.addView(TextView(activity).apply { text = label })
            return EditText(activity).apply {
                setSingleLine(true)
                inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
                content.addView(this)
            }
        }
        content.addView(TextView(activity).apply {
            text = "Registra únicamente una sesión real cuya fecha, hora y duración conozcas. Zona horaria: ${zone.id}. No se estimarán datos ausentes."
        })
        val start = field("Inicio (AAAA-MM-DDTHH:MM)", false)
        val minutes = field("Duración (minutos)", true)
        val id = UUID.randomUUID().toString()
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(book.second)
            .setView(ScrollView(activity).apply { addView(content) })
            .setNegativeButton("Cancelar", null).setPositiveButton("Guardar", null).create()
        dialog.setOnShowListener {
            val button = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            button.setOnClickListener {
                val local = runCatching { LocalDateTime.parse(start.text.toString().trim()) }.getOrNull()
                val length = minutes.text.toString().toLongOrNull()
                if (local == null || length == null) {
                    Toast.makeText(activity, "Introduce fecha, hora y duración conocidas.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                button.isEnabled = false
                activity.lifecycleScope.launch {
                    try {
                        val saved = withContext(Dispatchers.IO) {
                            val event = ManualReading.event(id, book.first,
                                ReadingPositionSafSync.deviceId(activity.applicationContext), local, length,
                                zone, System.currentTimeMillis())
                            db.withTransaction {
                                val dao = db.readingActivityDao()
                                var duplicate = false
                                EffectiveReadingHistory.visit(db, event.startMs, event.endMs) { page ->
                                    if (!duplicate) duplicate = ManualReading.isDuplicate(event, page)
                                }
                                if (duplicate) false
                                else { dao.record(listOf(event)); true }
                            }
                        }
                        if (saved) SharedLibrary.schedule(activity.applicationContext)
                        Toast.makeText(activity, if (saved) "Registro voluntario guardado." else "Ya existe esa sesión manual.", Toast.LENGTH_LONG).show()
                        dialog.dismiss(); changed()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        Toast.makeText(activity, "Revisa fecha, duración y zona. La sesión debe haber terminado y la hora ser inequívoca.", Toast.LENGTH_LONG).show()
                    } finally { button.isEnabled = true }
                }
            }
        }
        dialog.show()
    }
}
