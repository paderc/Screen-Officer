package com.example.screenofficer

internal data class AndroidForegroundBucket(
    val packageName: String,
    val startMs: Long,
    val endMs: Long,
    val foregroundMs: Long,
)

/** Android can return whole daily buckets even when they cross a requested date boundary. */
internal fun androidForegroundTotalsForDay(
    buckets: List<AndroidForegroundBucket>,
    dayStart: Long,
    dayEnd: Long,
): Map<String, Long>? {
    val rows = buckets.filter { it.foregroundMs > 0 && it.startMs < dayEnd && it.endMs > dayStart }.distinct()
    if (rows.isEmpty()) return null
    if (rows.any {
            it.startMs < dayStart || it.endMs > dayEnd || it.foregroundMs > it.endMs - it.startMs
        }
    ) return null

    return rows.groupBy { it.packageName }.mapValues { (_, appRows) ->
        // Distinct daily buckets may exist after a restart. Count a period only once.
        val ordered = appRows.sortedBy { it.startMs }
        if (ordered.zipWithNext().any { (first, next) -> first.endMs > next.startMs }) return null
        ordered.sumOf { it.foregroundMs }
    }
}
