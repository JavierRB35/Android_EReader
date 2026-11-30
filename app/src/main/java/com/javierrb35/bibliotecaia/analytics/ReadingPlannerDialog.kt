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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.DayOfWeek
import java.time.temporal.TemporalAdjusters

/** Optional, device-local planning preferences. The underlying activity is shared;
 * no plan is inferred from incomplete history, and no reading record is altered. */
internal object ReadingPlannerDialog {
    fun show(activity: AppCompatActivity, db: AppDatabase) {
        val prefs = activity.getSharedPreferences("reading_planner", Context.MODE_PRIVATE)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad)
        }
        fun field(label: String, value: String, numeric: Boolean = false): EditText {
            root.addView(TextView(activity).apply { text = label })
            return EditText(activity).apply {
                inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
                setSingleLine(true)
                setText(value)
                root.addView(this)
            }
        }
        val target = field("Objetivo total (minutos)", prefs.getString("target", "300").orEmpty(), true)
        val from = field("Fecha de inicio (AAAA-MM-DD)", prefs.getString("from", today.toString()).orEmpty())
        val deadline = field("Fecha límite (AAAA-MM-DD)", prefs.getString("deadline", today.plusDays(6).toString()).orEmpty())
        val pace = field("Simulación: minutos por semana", prefs.getString("pace", "150").orEmpty(), true)
        root.addView(TextView(activity).apply {
            text = "La estimación histórica requiere que confirmes la cobertura de cada semana completa; la simulación manual no requiere historial."
        })
        val lastMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val candidates = (1L..12L).map { lastMonday.minusWeeks(it) }
        val previouslyConfirmed = prefs.getStringSet("confirmed", emptySet()).orEmpty()
        val checked = candidates.map { it.toString() in previouslyConfirmed }.toBooleanArray()
        for ((i, monday) in candidates.withIndex()) {
            root.addView(android.widget.CheckBox(activity).apply {
                text = "Semana ${monday} – ${monday.plusDays(6)}: registro completo"
                isChecked = checked[i]
                setOnCheckedChangeListener { _, selected -> checked[i] = selected }
            })
        }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("Objetivos y simulador")
            .setView(ScrollView(activity).apply { addView(root) })
            .setNegativeButton("Cancelar", null).setPositiveButton("Calcular", null)
            .setNeutralButton("Borrar objetivo") { _, _ -> prefs.edit().clear().apply() }.create()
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
                prefs.edit().putString("target", goal.targetMinutes.toString()).putString("from", goal.start.toString())
                    .putString("deadline", goal.deadline.toString()).putString("pace", assumed.toString())
                    .putStringSet("confirmed", confirmed.map { it.toString() }.toSet()).apply()
                dialog.dismiss()
                activity.lifecycleScope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            fun stamp(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
                            val end = minOf(goal.deadline.plusDays(1), today.plusDays(1))
                            val goalMs = if (end > goal.start) {
                                val window = ReadingDashboardFacts.Window(goal.start, end)
                                ReadingDashboardFacts.calculate(db.readingActivityDao().between(stamp(goal.start), stamp(end)), window, zone).totalMs
                            } else 0L
                            val progress = ReadingPlanning.progress(goal, goalMs, today)
                            val historyWindow = ReadingDashboardFacts.Window(candidates.last(), lastMonday)
                            val historical = ReadingDashboardFacts.calculate(
                                db.readingActivityDao().between(stamp(historyWindow.from), stamp(historyWindow.until)),
                                historyWindow, zone)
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
        dialog.show()
    }
}
