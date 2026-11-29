package com.javierrb35.bibliotecaia.analytics

import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.roundToLong

/** Descriptive scenarios, not promises. Only complete observed calendar weeks
 * are eligible; missing coverage is never silently treated as inactivity. */
object ReadingForecast {
    data class Week(val start: LocalDate, val minutes: Long, val coverageConfirmed: Boolean) {
        init { require(minutes in 0..7 * 24 * 60) }
    }
    data class Scenario(val weeklyMinutes: Long, val weeksToGoal: Long?)
    data class Estimate(val low: Scenario, val central: Scenario, val high: Scenario,
        val sampleWeeks: Int)
    data class Backtest(val predictions: Int, val meanAbsoluteErrorMinutes: Double)

    private fun eligible(weeks: List<Week>): List<Week> {
        val sorted = weeks.sortedBy { it.start }
        require(sorted.zipWithNext().all { (a,b) -> !b.start.isBefore(a.start.plusDays(7)) })
        return sorted.filter { it.coverageConfirmed }
    }

    /** Empirical quartiles; no confidence-level claim. Zero pace cannot yield a completion date. */
    fun estimate(weeks: List<Week>, remainingMinutes: Long): Estimate? {
        require(remainingMinutes >= 0)
        val sample = eligible(weeks).takeLast(12).map { it.minutes }.sorted()
        if (sample.size < 4) return null
        fun quantile(p: Double): Long {
            val index = (sample.size - 1) * p
            val lo = index.toInt()
            val hi = ceil(index).toInt()
            return (sample[lo] + (sample[hi] - sample[lo]) * (index - lo)).roundToLong()
        }
        fun scenario(pace: Long) = Scenario(pace, when {
            remainingMinutes == 0L -> 0L
            pace == 0L -> null
            else -> remainingMinutes / pace + if (remainingMinutes % pace == 0L) 0L else 1L
        })
        return Estimate(scenario(quantile(.25)), scenario(quantile(.5)),
            scenario(quantile(.75)), sample.size)
    }

    /** Rolling origin: each prediction uses only weeks strictly before the target. */
    fun backtest(weeks: List<Week>): Backtest? {
        val sample = eligible(weeks)
        val errors = sample.indices.mapNotNull { i ->
            val forecast = estimate(sample.take(i), 0) ?: return@mapNotNull null
            kotlin.math.abs(forecast.central.weeklyMinutes - sample[i].minutes).toDouble()
        }
        return if (errors.isEmpty()) null else Backtest(errors.size, errors.average())
    }
}
