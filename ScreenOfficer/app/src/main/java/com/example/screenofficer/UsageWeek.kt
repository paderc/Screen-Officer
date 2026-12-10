package com.example.screenofficer

internal const val HISTORY_COMPARISON_WEEKS = 4

internal data class UsageDayTotal(val usedMs: Long, val complete: Boolean)

internal data class WeeklyUsageDay(
    val dayStartMs: Long,
    val selected: UsageDayTotal?,
    val previous: UsageDayTotal?,
    val usualMs: Long?,
)

internal data class UsageComparison(val differenceMs: Long, val matchingDays: Int)

internal data class WeeklyUsage(
    val weekStartMs: Long,
    val days: List<WeeklyUsageDay>,
    val error: String? = null,
) {
    val recordedDays: Int get() = days.count { it.selected != null }
    val totalMs: Long get() = days.sumOf { it.selected?.usedMs ?: 0L }

    val previousComparison: UsageComparison? = compareFullDays { day -> day.previous?.takeIf { it.complete }?.usedMs }
    val usualComparison: UsageComparison? = compareFullDays { it.usualMs }

    private fun compareFullDays(reference: (WeeklyUsageDay) -> Long?): UsageComparison? {
        val differences = days.mapNotNull { day ->
            val selected = day.selected?.takeIf { it.complete } ?: return@mapNotNull null
            reference(day)?.let { selected.usedMs - it }
        }
        return differences.takeIf { it.isNotEmpty() }?.let { UsageComparison(it.sum(), it.size) }
    }
}

internal fun localWeekStart(day: Long): Long = localDayStart(day, -Weekday.today(day).ordinal)

internal fun summarizeUsageWeek(weekStart: Long, savedDays: List<SavedDailyUsage>): WeeklyUsage {
    val totals = savedDays.associate { day ->
        day.date to UsageDayTotal(day.apps.sumOf(AppUsage::usedMs), day.complete)
    }

    fun total(daysFromStart: Int): UsageDayTotal? = totals[historyDateKey(localDayStart(weekStart, daysFromStart))]

    val days = List(7) { weekday ->
        val priorFullDays = (1..HISTORY_COMPARISON_WEEKS).mapNotNull { weeksAgo ->
            total(weekday - weeksAgo * 7)?.takeIf { it.complete }?.usedMs
        }
        WeeklyUsageDay(
            dayStartMs = localDayStart(weekStart, weekday),
            selected = total(weekday),
            previous = total(weekday - 7),
            usualMs = priorFullDays.takeIf { it.isNotEmpty() }?.let { it.sum() / it.size },
        )
    }
    return WeeklyUsage(weekStart, days)
}
