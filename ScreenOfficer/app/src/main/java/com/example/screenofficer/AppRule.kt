package com.example.screenofficer

import java.util.Calendar

const val DEFAULT_MESSAGE = "Is this still how you want to spend your time?"
internal const val CATEGORY_LIMIT_ID_PREFIX = "category:"
internal const val WEEKDAY_LIMIT_ID_PREFIX = "weekday:"
internal val AppCategoryPreset.limitId: String get() = "$CATEGORY_LIMIT_ID_PREFIX$name"

internal fun String.scopedTo(weekday: Weekday?): String =
    if (weekday == null) this else "$WEEKDAY_LIMIT_ID_PREFIX${weekday.name}:$this"

data class TrackedApp(
    val packageName: String,
    val label: String,
    val categories: Set<AppCategoryPreset> = emptySet(),
    val builtInCategories: Set<AppCategoryPreset> = categories,
)

enum class BlockMode { SOFT, HARD }

enum class Weekday(private val calendarDay: Int) {
    MONDAY(Calendar.MONDAY),
    TUESDAY(Calendar.TUESDAY),
    WEDNESDAY(Calendar.WEDNESDAY),
    THURSDAY(Calendar.THURSDAY),
    FRIDAY(Calendar.FRIDAY),
    SATURDAY(Calendar.SATURDAY),
    SUNDAY(Calendar.SUNDAY);

    companion object {
        fun today(now: Long = System.currentTimeMillis()): Weekday {
            val calendar = Calendar.getInstance().apply { timeInMillis = now }
            return entries.first { it.calendarDay == calendar.get(Calendar.DAY_OF_WEEK) }
        }
    }
}

private val allWeekdays = Weekday.entries.toSet()

data class AppRule(
    // Keeps the app package or shared-group identifier independent of its schedule.
    val packageName: String,
    val label: String,
    val limitMinutes: Int = 30,
    val message: String = DEFAULT_MESSAGE,
    val mode: BlockMode = BlockMode.SOFT,
    val enabled: Boolean = true,
    val sharedApps: Map<String, String> = emptyMap(),
    val weekdayLimits: Map<Weekday, Int> = emptyMap(),
    // Older single-day limits keep their storage IDs when their schedule is edited.
    val weekday: Weekday? = null,
    val scheduledDays: Set<Weekday>? = null,
) {
    val id: String get() = packageName.scopedTo(weekday)
    val packages: Set<String> get() = sharedApps.keys.ifEmpty { setOf(packageName) }
    val days: Set<Weekday> get() = scheduledDays ?: weekday?.let(::setOf) ?: allWeekdays

    fun limitFor(day: Weekday): Int = weekdayLimits[day] ?: limitMinutes

    internal fun appliesOn(day: Weekday): Boolean = day in days

    internal fun effectiveOn(day: Weekday): AppRule =
        copy(
            limitMinutes = limitFor(day),
            enabled = enabled && appliesOn(day),
            weekdayLimits = emptyMap(),
            scheduledDays = if (appliesOn(day)) setOf(day) else emptySet(),
        )

    internal fun sameAllowance(other: AppRule, day: Weekday): Boolean =
        appliesOn(day) == other.appliesOn(day) && limitFor(day) == other.limitFor(day) &&
            enabled == other.enabled && mode == other.mode && packages == other.packages
}

/** A single allowance shared by every installed app recognised in this category. */
data class CategoryRule(
    val category: AppCategoryPreset,
    val limitMinutes: Int = 30,
    val message: String = DEFAULT_MESSAGE,
    val mode: BlockMode = BlockMode.SOFT,
    val enabled: Boolean = true,
    val weekdayLimits: Map<Weekday, Int> = emptyMap(),
    val weekday: Weekday? = null,
    val scheduledDays: Set<Weekday>? = null,
    val label: String = category.title,
) {
    val id: String get() = category.limitId.scopedTo(weekday)
    val days: Set<Weekday> get() = scheduledDays ?: weekday?.let(::setOf) ?: allWeekdays

    fun limitFor(day: Weekday): Int = weekdayLimits[day] ?: limitMinutes

    internal fun appliesOn(day: Weekday): Boolean = day in days

    internal fun asAppRule(): AppRule = AppRule(
        category.limitId, label, limitMinutes, message, mode, enabled,
        weekdayLimits = weekdayLimits, weekday = weekday, scheduledDays = scheduledDays,
    )

    internal fun asTarget(apps: List<TrackedApp>): LimitTarget = LimitTarget(
        asAppRule(),
        apps.filter { category in it.categories }.map { it.packageName }.toSet(),
    )
}

internal data class LimitTarget(val rule: AppRule, val packages: Set<String> = rule.packages) {
    fun usedMs(usage: Map<String, Long>, offset: Long = 0L): Long =
        (packages.sumOf { usage[it] ?: 0L } - offset).coerceAtLeast(0L)
}

object BlockPolicy {
    fun shouldBlock(rule: AppRule, usedMs: Long, snoozeThresholdMs: Long?): Boolean {
        if (!rule.enabled) return false
        val dailyLimitMs = rule.limitMinutes.toLong() * 60_000L
        val thresholdMs = if (rule.mode == BlockMode.SOFT) {
            maxOf(dailyLimitMs, snoozeThresholdMs ?: 0L)
        } else {
            dailyLimitMs
        }
        return usedMs >= thresholdMs
    }

    internal fun exceededLimit(
        limits: List<LimitTarget>,
        foregroundPackage: String?,
        usage: Map<String, Long>,
        usageOffset: (String) -> Long = { 0L },
        snoozeThreshold: (String) -> Long?,
    ): LimitTarget? {
        if (foregroundPackage == null) return null
        return limits.asSequence()
            .filter { foregroundPackage in it.packages }
            .filter { shouldBlock(it.rule, it.usedMs(usage, usageOffset(it.rule.id)), snoozeThreshold(it.rule.id)) }
            .minByOrNull { if (it.rule.mode == BlockMode.HARD) 0 else 1 }
    }
}
