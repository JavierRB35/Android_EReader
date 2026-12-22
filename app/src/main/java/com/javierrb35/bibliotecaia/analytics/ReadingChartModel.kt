package com.javierrb35.bibliotecaia.analytics

/** Pure chart arithmetic for the dashboard. A null value is "no record", never a measured zero. */
internal object ReadingChartModel {
    data class Column(val label: String, val shortLabel: String, val value: Long?)
    data class Share(val key: String, val ms: Long, val percent: Int)

    private const val SECOND = 1000L
    private const val MINUTE = 60 * SECOND
    private const val HOUR = 60 * MINUTE

    // Every step halves into another readable duration, so the middle gridline is also "nice".
    private val steps = longArrayOf(10 * SECOND, 30 * SECOND, MINUTE, 2 * MINUTE, 4 * MINUTE,
        10 * MINUTE, 20 * MINUTE, 30 * MINUTE, HOUR, 2 * HOUR, 4 * HOUR, 6 * HOUR, 8 * HOUR,
        12 * HOUR, 24 * HOUR)

    /** Smallest readable axis top that is not below [maxMs]. */
    fun axisMax(maxMs: Long): Long {
        val wanted = maxMs.coerceAtLeast(1L)
        steps.firstOrNull { it >= wanted }?.let { return it }
        var top = 48 * HOUR
        while (top < wanted && top < Long.MAX_VALUE / 4) top *= 2
        return top
    }

    fun axisLabel(ms: Long): String = when {
        ms <= 0L -> "0"
        ms % HOUR == 0L -> "${ms / HOUR} h"
        ms > HOUR -> "${ms / HOUR} h ${ms % HOUR / MINUTE} min"
        ms % MINUTE == 0L -> "${ms / MINUTE} min"
        else -> "${ms / SECOND} s"
    }

    /** Percent change against the equivalent previous window; null without prior evidence. */
    fun change(current: Long, previous: Long?): Int? {
        if (previous == null || previous <= 0L) return null
        val percent = (current - previous) * 100.0 / previous
        return Math.round(percent).coerceIn(-100L, 9999L).toInt()
    }

    fun changeLabel(percent: Int?): String? = when {
        percent == null -> null
        percent > 0 -> "▲ +$percent %"
        percent < 0 -> "▼ −${-percent} %"
        else -> "= sin cambio"
    }

    /** Reading-friendly duration for chart captions: seconds only matter below one minute. */
    fun brief(ms: Long): String {
        val seconds = ms / SECOND
        return when {
            seconds >= 3600 && seconds / 60 % 60 == 0L -> "${seconds / 3600} h"
            seconds >= 3600 -> "${seconds / 3600} h ${seconds / 60 % 60} min"
            seconds >= 60 -> "${seconds / 60} min"
            else -> "$seconds s"
        }
    }

    fun plural(count: Int, one: String, many: String) = "$count " + if (count == 1) one else many

    /** Mean of the recorded values only. */
    fun average(values: List<Long?>): Long? {
        val recorded = values.filterNotNull()
        return if (recorded.isEmpty()) null else recorded.sum() / recorded.size
    }

    /** Index of the highest recorded value, or -1 when nothing is recorded. */
    fun peak(values: List<Long?>): Int {
        var best = -1
        values.forEachIndexed { index, value ->
            if (value != null && (best < 0 || value > (values[best] ?: Long.MIN_VALUE))) best = index
        }
        return best
    }

    /** Shares in the fixed [order] so a colour always follows its entity, never its rank. */
    fun shares(parts: Map<String, Long>, order: List<String>): List<Share> {
        val present = order.mapNotNull { key -> parts[key]?.takeIf { it > 0L }?.let { key to it } }
        val total = present.sumOf { it.second }
        if (total <= 0L) return emptyList()
        return present.map { (key, ms) -> Share(key, ms, Math.round(ms * 100.0 / total).toInt()) }
    }

    /** Bar length in thousandths of the longest one; a recorded value stays visible. */
    fun fraction(value: Long, max: Long): Int =
        if (max <= 0L) 0 else (value * 1000.0 / max).toInt().coerceIn(10, 1000)
}
