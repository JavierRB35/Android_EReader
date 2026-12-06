package com.javierrb35.bibliotecaia.analytics

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Optional goals: recorded activity is a lower bound, never a statement about all reading. */
object ReadingPlanning {
    data class Goal(val targetMinutes: Long, val start: LocalDate, val deadline: LocalDate) {
        init {
            require(targetMinutes in 1..10_000_000)
            require(!deadline.isBefore(start))
        }
    }
    data class Progress(val recordedMinutes: Long, val remainingMinutes: Long, val daysRemaining: Long,
                        val requiredMinutesPerDay: Long?, val achieved: Boolean)
    fun progress(goal: Goal, recordedMs: Long, today: LocalDate): Progress {
        require(recordedMs >= 0)
        val recorded = recordedMs / 60_000L
        val remaining = (goal.targetMinutes - recorded).coerceAtLeast(0L)
        val days = (ChronoUnit.DAYS.between(maxOf(today, goal.start), goal.deadline) + 1).coerceAtLeast(0)
        val pace = when {
            remaining == 0L -> 0L
            days == 0L -> null
            else -> remaining / days + if (remaining % days == 0L) 0L else 1L
        }
        return Progress(recorded, remaining, days, pace, remaining == 0L)
    }

    /** A scenario is user's explicit assumption, not a statistical estimate or promise. */
    fun assumedWeeks(remainingMinutes: Long, weeklyMinutes: Long): Long? {
        require(remainingMinutes >= 0 && weeklyMinutes >= 0)
        return if (remainingMinutes == 0L) 0L else if (weeklyMinutes == 0L) null
            else remainingMinutes / weeklyMinutes + if (remainingMinutes % weeklyMinutes == 0L) 0L else 1L
    }

    fun confirmedWeeks(dailyMs: Map<LocalDate, Long>, starts: Set<LocalDate>,
                       today: LocalDate): List<ReadingForecast.Week> =
        starts.sorted().filter { it.dayOfWeek == java.time.DayOfWeek.MONDAY && !it.plusDays(7).isAfter(today) }
            .map { start ->
                val ms = (0L..6L).sumOf { dailyMs[start.plusDays(it)] ?: 0L }
                ReadingForecast.Week(start, ms / 60_000L, true)
            }
}
