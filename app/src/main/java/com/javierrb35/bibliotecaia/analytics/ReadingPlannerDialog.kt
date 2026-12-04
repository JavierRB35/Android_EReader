package com.javierrb35.bibliotecaia.analytics

import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.javierrb35.bibliotecaia.data.AppDatabase
import com.javierrb35.bibliotecaia.data.ReadingAnalyticsEdit
import com.javierrb35.bibliotecaia.data.ReadingGoalSettings
import com.javierrb35.bibliotecaia.sync.ReadingPositionSafSync
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.DayOfWeek
import java.time.temporal.TemporalAdjusters

/** Optional shared goal; edits use a stale-revision check and a tombstone. */
internal object ReadingPlannerDialog {
    fun show(activity: AppCompatActivity, db: AppDatabase) {
        activity.lifecycleScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { db.readingAnalyticsEditDao().find("goal") }
                edit(activity, db, saved)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { Toast.makeText(activity, "No se pudo abrir el objetivo.", Toast.LENGTH_LONG).show() }
        }
    }
    private fun edit(activity: AppCompatActivity, db: AppDatabase, saved: ReadingAnalyticsEdit?) {
        val prefs = activity.getSharedPreferences("reading_planner", Context.MODE_PRIVATE)
        val settings = saved?.let { ReadingGoalSettings.decode(it.payload) }?.takeUnless { it.deleted }
        // Legacy preferences are offered only before a shared record exists.
        fun old(key: String, fallback: String) = if (saved == null) prefs.getString(key, fallback).orEmpty() else fallback
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            descendantFocusability = android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad)
        }
        fun field(label: String, value: String, numeric: Boolean = false): EditText {
            val fieldId = android.view.View.generateViewId()
            root.addView(TextView(activity).apply {
                text = label
                labelFor = fieldId
            })
            return EditText(activity).apply {
                id = fieldId
                tag = "reading-planner:" + label
                inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
                setSingleLine(true)
                setText(value)
                root.addView(this)
            }
        }
        val target = field("Objetivo total (minutos)", settings?.target?.toString() ?: old("target", "300"), true)
        val from = field("Fecha de inicio (AAAA-MM-DD)", settings?.from?.toString() ?: old("from", today.toString()))
        val deadline = field("Fecha límite (AAAA-MM-DD)", settings?.deadline?.toString() ?: old("deadline", today.plusDays(6).toString()))
        val pace = field("Simulación: minutos por semana", settings?.pace?.toString() ?: old("pace", "150"), true)
        root.addView(TextView(activity).apply {
            text = "La estimación histórica requiere que confirmes la cobertura de cada semana completa; la simulación manual no requiere historial."
        })
        val lastMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val candidates = (1L..12L).map { lastMonday.minusWeeks(it) }
        val previouslyConfirmed = settings?.confirmed?.map { it.toString() }?.toSet()
            ?: if (saved == null) prefs.getStringSet("confirmed", emptySet()).orEmpty() else emptySet()
        val checked = candidates.map { it.toString() in previouslyConfirmed }.toBooleanArray()
        for ((i, monday) in candidates.withIndex()) {
            root.addView(android.widget.CheckBox(activity).apply {
                text = "Semana ${monday} – ${monday.plusDays(6)}: registro completo"
                isChecked = checked[i]
                setOnCheckedChangeListener { _, selected -> checked[i] = selected }
            })
        }
        val delete = com.google.android.material.button.MaterialButton(activity).apply {
            text = "Borrar objetivo"
            isAllCaps = false
            isEnabled = settings != null
        }
        root.addView(delete)
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("Objetivos y simulador")
            .setView(ScrollView(activity).apply { addView(root) })
            .setNegativeButton("Cancelar", null).setPositiveButton("Calcular", null)
            .create()
        delete.setOnClickListener {
            MaterialAlertDialogBuilder(activity).setTitle("Borrar objetivo")
                .setMessage("Se eliminará el objetivo, no tu historial de lectura.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Borrar") { _, _ ->
                    dialog.dismiss()
                activity.lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val tombstone = (settings ?: ReadingGoalSettings(300, today, today, 150, emptySet())).copy(deleted = true)
                            db.readingAnalyticsEditDao().change("goal", "GOAL", tombstone.encode(),
                                ReadingPositionSafSync.deviceId(activity.applicationContext), saved)
                        }
                        prefs.edit().clear().apply()
                        SharedLibrary.schedule(activity.applicationContext)
                        Toast.makeText(activity, "Objetivo eliminado.", Toast.LENGTH_SHORT).show()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { Toast.makeText(activity, "El objetivo cambió; vuelve a abrirlo.", Toast.LENGTH_LONG).show() }
                }

                }.show()
        }
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val goal = runCatching {
                    ReadingPlanning.Goal(target.text.toString().toLong(), LocalDate.parse(from.text.toString()),
                        LocalDate.parse(deadline.text.toString())).also {
                        require(it.start >= LocalDate.of(1970, 1, 2) && it.deadline <= today.plusYears(20))
                    }
                }.getOrNull()
                val assumed = pace.text.toString().toLongOrNull()
                if (goal == null || assumed == null || assumed !in 0..10080) {
                    Toast.makeText(activity, "Revisa minutos y fechas. El ritmo semanal no puede superar 10.080 minutos.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val confirmed = candidates.filterIndexed { index, _ -> checked[index] }.toSet()
                dialog.dismiss()
                activity.lifecycleScope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            val allConfirmed = (settings?.confirmed.orEmpty() - candidates.toSet()) + confirmed
                            val updated = ReadingGoalSettings(goal.targetMinutes, goal.start, goal.deadline, assumed, allConfirmed)
                            db.readingAnalyticsEditDao().change("goal", "GOAL", updated.encode(),
                                ReadingPositionSafSync.deviceId(activity.applicationContext), saved)
                            prefs.edit().clear().apply()
                            SharedLibrary.schedule(activity.applicationContext)
                            fun stamp(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
                            val end = minOf(goal.deadline.plusDays(1), today.plusDays(1))
                            val goalMs = if (end > goal.start) {
                                val window = ReadingDashboardFacts.Window(goal.start, end)
                                ReadingSummary.facts(activity.applicationContext, db, window, zone).totalMs
                            } else 0L
                            val progress = ReadingPlanning.progress(goal, goalMs, today)
                            val historyWindow = ReadingDashboardFacts.Window(candidates.last(), lastMonday)
                            val historical = ReadingSummary.facts(activity.applicationContext, db, historyWindow, zone)
                            val weeks = ReadingPlanning.confirmedWeeks(historical.dailyMs, confirmed, today)
                            val prediction = ReadingForecast.estimate(weeks, progress.remainingMinutes)
                            val backtest = ReadingForecast.backtest(weeks)
                            buildString {
                                appendLine("Minutos registrados: ${progress.recordedMinutes} / ${goal.targetMinutes}")
                                appendLine("Restantes según registros: ${progress.remainingMinutes}")
                                appendLine("Días disponibles: ${progress.daysRemaining}")
                                appendLine("Ritmo necesario: " + (progress.requiredMinutesPerDay?.let { "$it min/día" } ?: "plazo vencido"))
                                appendLine("Escenario manual ($assumed min/semana): " +
                                    (ReadingPlanning.assumedWeeks(progress.remainingMinutes, assumed)?.let { "$it semanas" } ?: "sin fecha estimable"))
                                appendLine()
                                if (prediction == null) appendLine("Previsión: faltan al menos 4 semanas completas confirmadas.")
                                else {
                                    appendLine("Previsión empírica, ${prediction.sampleWeeks} semanas confirmadas:")
                                    for ((label, s) in listOf("Lento" to prediction.low, "Central" to prediction.central, "Rápido" to prediction.high)) {
                                        appendLine("$label: ${s.weeklyMinutes} min/semana · " +
                                            (s.weeksToGoal?.let { "$it semanas" } ?: "sin fecha estimable"))
                                    }
                                    appendLine("No es un intervalo de confianza ni una garantía.")
                                }
                                if (backtest != null) appendLine("Error absoluto medio retrospectivo: " +
                                    "%.1f".format(java.util.Locale.getDefault(), backtest.meanAbsoluteErrorMinutes) +
                                    " min/semana (${backtest.predictions} predicciones).")
                                appendLine("Los registros no acreditan comprensión ni toda la lectura fuera de la aplicación.")
                            }
                        }
                        MaterialAlertDialogBuilder(activity).setTitle("Plan de lectura")
                            .setMessage(result).setPositiveButton("Cerrar", null).show()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { Toast.makeText(activity, "No se pudo calcular el plan.", Toast.LENGTH_LONG).show() }
                }
            }
        }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
        root.requestFocus()
    }
}
