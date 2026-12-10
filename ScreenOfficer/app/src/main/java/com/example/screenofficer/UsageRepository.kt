package com.example.screenofficer

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteException
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import org.json.JSONException

data class UsageSnapshot(
    val dayStartMs: Long,
    val checkedAtMs: Long,
    val usageMs: Map<String, Long>,
    val foregroundPackage: String?,
    val available: Boolean,
    val error: String? = null,
)

internal data class AppUsage(val packageName: String, val label: String, val usedMs: Long)

internal data class DailyUsage(
    val dayStartMs: Long,
    val apps: List<AppUsage>,
    val capturedThroughMs: Long? = null,
    val complete: Boolean = false,
    val error: String? = null,
)

class UsageRepository(context: Context) {
    private val context = context.applicationContext
    private val blockedUsage = BlockedUsageStore(this.context)
    private val historyStore: UsageHistoryStore
        get() = synchronized(historyLock) {
            historyDatabase ?: UsageHistoryStore(context).also { historyDatabase = it }
        }

    private data class UsageReading(
        val snapshot: UsageSnapshot,
        val firstDayEventMs: Long? = null,
        val events: List<UsageTimeEvent> = emptyList(),
        val retainsCheckpointEvent: Boolean = false,
    )

    @Suppress("DEPRECATION")
    fun hasAccess(): Boolean = runCatching {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) ==
            AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** Call from a background dispatcher; no unselected-app totals are returned or retained. */
    fun snapshot(packages: Set<String>, now: Long = System.currentTimeMillis()): UsageSnapshot =
        readUsage(localDayStart(now), now, packages).snapshot

    /** Updates today and retries unfinished recent dates using Android usage data. */
    internal fun recordHistory(now: Long = System.currentTimeMillis(), retryPartialDays: Boolean = false) {
        if (!hasAccess()) return
        synchronized(historyLock) {
            val today = localDayStart(now)
            val elapsed = SystemClock.elapsedRealtime()
            val captureDue = today != lastCaptureDay || elapsed - lastCaptureAt >= CAPTURE_INTERVAL_MS
            if (!captureDue && !retryPartialDays) return
            try {
                val earliestTimestamp = historyStore.clearedAt()
                if (captureDue) {
                    lastCaptureDay = today
                    lastCaptureAt = elapsed
                    captureDay(today, now, earliestTimestamp, finalizing = false)
                }
                archiveHistory(today, earliestTimestamp, elapsed, retryPartialDays)
            } catch (_: SQLiteException) {
                // A failed archive write should not interfere with live blocking or usage checks.
            } catch (_: JSONException) {
                // Keep the existing archive if its saved data could not be read.
            }
        }
    }

    /** Loads captured dates even while Android's Usage Access is off. Call on a background dispatcher. */
    internal fun history(dayStart: Long, now: Long = System.currentTimeMillis()): DailyUsage {
        recordHistory(now)
        return try {
            val saved = historyStore.find(historyDateKey(dayStart))
            DailyUsage(dayStart, saved?.apps.orEmpty(), saved?.capturedThroughMs, saved?.complete ?: false)
        } catch (_: SQLiteException) {
            DailyUsage(dayStart, emptyList(), error = "Saved usage is unavailable right now.")
        } catch (_: JSONException) {
            DailyUsage(dayStart, emptyList(), error = "Saved usage for this date could not be read.")
        }
    }

    /** Combines saved daily summaries without querying Android again for each chart date. */
    internal fun weeklyHistory(dayStart: Long, now: Long = System.currentTimeMillis()): WeeklyUsage {
        val weekStart = localWeekStart(dayStart)
        val firstDay = localDayStart(weekStart, -7 * HISTORY_COMPARISON_WEEKS)
        val lastDay = minOf(localDayStart(weekStart, 6), localDayStart(now))
        return try {
            summarizeUsageWeek(weekStart, historyStore.between(historyDateKey(firstDay), historyDateKey(lastDay)))
        } catch (_: SQLiteException) {
            WeeklyUsage(weekStart, emptyList(), error = "The weekly summary is unavailable right now.")
        } catch (_: JSONException) {
            WeeklyUsage(weekStart, emptyList(), error = "Saved usage for this weekly summary could not be read.")
        }
    }

    internal fun earliestHistoryDay(now: Long = System.currentTimeMillis()): Long {
        val recentDay = localDayStart(now, 1 - BACKFILL_DAYS)
        return try {
            val firstSavedDay = historyStore.earliestDate()?.let { historyDateStart(it) }
            val clearedDay = localDayStart(historyStore.clearedAt())
            val recentAvailableDay = maxOf(recentDay, clearedDay)
            minOf(recentAvailableDay, firstSavedDay ?: recentAvailableDay).coerceAtMost(localDayStart(now))
        } catch (_: SQLiteException) {
            recentDay
        }
    }

    internal fun backupHistory(): List<SavedDailyUsage> {
        recordHistory()
        return synchronized(historyLock) { historyStore.all() }
    }

    internal fun restoreHistory(days: List<SavedDailyUsage>) {
        synchronized(historyLock) { historyStore.merge(days) }
    }

    internal fun clearHistory(now: Long = System.currentTimeMillis()) {
        synchronized(historyLock) {
            historyStore.clear(now)
            lastCaptureDay = Long.MIN_VALUE
            lastArchiveDay = Long.MIN_VALUE
        }
    }

    private fun archiveHistory(today: Long, clearedAt: Long, elapsed: Long, retryPartialDays: Boolean) {
        if (today != lastArchiveDay || retryPartialDays) {
            val available = (1 until BACKFILL_DAYS).map { daysAgo ->
                archiveDay(localDayStart(today, -daysAgo), clearedAt)
            }
            if (available.all { it }) {
                lastArchiveDay = today
                lastRepairAt = elapsed
            }
        } else if (elapsed - lastRepairAt >= REPAIR_INTERVAL_MS) {
            lastRepairAt = elapsed
            val first = historyDateKey(localDayStart(today, 1 - BACKFILL_DAYS))
            val last = historyDateKey(localDayStart(today, -1))
            for (date in historyStore.incompleteLocalDates(first, last)) {
                val day = historyDateStart(date)
                // A deliberate mid-day clear permanently limits the history for that date.
                if (day >= clearedAt) archiveDay(day, clearedAt)
            }
        }
    }

    private fun archiveDay(day: Long, clearedAt: Long): Boolean {
        val end = localDayStart(day, 1)
        val date = historyDateKey(day)
        val reading = captureDay(day, end, clearedAt, finalizing = true)
            ?: return repairRestoredDay(date, day, end)
        if (!historyStore.canCapture(date, end, finalizing = true)) return reading.snapshot.available

        if (day >= clearedAt) {
            val totals = readAndroidForegroundTotals(day, end)
            if (totals != null && historyStore.saveAndroidTotals(
                    SavedDailyUsage(date, day, end, complete = true, apps = appUsage(totals), fromAndroidStats = true),
                )
            ) return true
        }
        val checkpoint = historyStore.localCheckpoint(date, end)
        if (checkpoint != null && reading.snapshot.available) {
            saveCheckpointTail(checkpoint, reading, day, end, canComplete = day >= clearedAt)
        }
        return reading.snapshot.available
    }

    private fun repairRestoredDay(date: Int, day: Long, end: Long): Boolean {
        val checkpoint = historyStore.restoredCheckpoint(date, end) ?: return true
        val reading = readUsage(day, end, packages = null, checkpointEventMs = checkpoint.firstEventMs)
        val firstEvent = reading.firstDayEventMs ?: return reading.snapshot.available
        val replayedPackages = reading.snapshot.usageMs.keys
        val prefixUsage by lazy {
            UsageTimeCalculator.calculate(
                reading.events, day, checkpoint.capturedThroughMs, replayedPackages,
                blockedUsage.intervals(day, checkpoint.capturedThroughMs),
            ).usageMs
        }
        val matchesCheckpoint = matchesRestoredHistory(checkpoint, firstEvent, reading.retainsCheckpointEvent) { prefixUsage }
        if (matchesCheckpoint) {
            val saved = historyStore.replaceMatchingRestore(
                checkpoint,
                SavedDailyUsage(date, firstEvent, end, complete = true, apps = appUsage(reading.snapshot.usageMs)),
                replayedPackages,
                matchesCheckpoint = true,
            )
            if (saved) return true
        }
        if (reading.retainsCheckpointEvent || matchesRestoredPrefix(checkpoint, prefixUsage)) {
            saveCheckpointTail(checkpoint, reading, day, end, canComplete = true, matchesRestoredCheckpoint = true)
        }
        return reading.snapshot.available
    }

    private fun saveCheckpointTail(
        checkpoint: SavedDailyUsage,
        reading: UsageReading,
        day: Long,
        end: Long,
        canComplete: Boolean,
        matchesRestoredCheckpoint: Boolean = false,
    ) {
        val tail = recoverUsageTail(
            reading.events, day, checkpoint.capturedThroughMs, end,
            blockedUsage.intervals(checkpoint.capturedThroughMs, end),
        ) ?: return
        historyStore.appendCheckpoint(
            checkpoint, tail.throughMs, appUsage(tail.usageMs),
            complete = canComplete && tail.throughMs == end,
            matchesRestoredCheckpoint = matchesRestoredCheckpoint,
        )
    }

    private fun captureDay(day: Long, through: Long, clearedAt: Long, finalizing: Boolean): UsageReading? {
        val from = maxOf(day, clearedAt)
        if (through <= from) return null
        val date = historyDateKey(day)
        if (!historyStore.canCapture(date, through, finalizing)) return null

        val reading = readUsage(from, through, packages = null)
        val firstEvent = reading.firstDayEventMs
        if (reading.snapshot.available && firstEvent != null) {
            // A day that starts at a history-clear cutoff also remains partial when it ends.
            historyStore.save(
                SavedDailyUsage(date, firstEvent, through, finalizing && from == day, appUsage(reading.snapshot.usageMs)),
                finalizing,
                replayedPackages = reading.snapshot.usageMs.keys,
            )
        }
        return reading
    }

    private fun readAndroidForegroundTotals(day: Long, end: Long): Map<String, Long>? = try {
        val stats = context.getSystemService(UsageStatsManager::class.java)
            ?.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, day, end).orEmpty()
        val buckets = stats.map { stat ->
            AndroidForegroundBucket(stat.packageName, stat.firstTimeStamp, stat.lastTimeStamp, stat.totalTimeInForeground)
        }
        if (hasAccess()) androidForegroundTotalsForDay(buckets, day, end) else null
    } catch (_: RuntimeException) {
        null
    }

    private fun appUsage(durations: Map<String, Long>): List<AppUsage> = durations.entries
        .filter { it.value > 0L }
        .sortedByDescending { it.value }
        .map { (packageName, usedMs) -> AppUsage(packageName, appLabel(packageName), usedMs) }

    private fun readUsage(
        dayStart: Long, end: Long, packages: Set<String>?, checkpointEventMs: Long? = null,
    ): UsageReading {
        fun unavailable(message: String) = UsageReading(UsageSnapshot(dayStart, end, emptyMap(), null, false, message))
        if (!hasAccess()) return unavailable("Usage Access is off. Enable it to measure time.")
        return try {
            val userManager = context.getSystemService(UserManager::class.java)
            if (userManager?.isUserUnlocked == false) return unavailable("Unlock the phone to read usage.")
            val manager = context.getSystemService(UsageStatsManager::class.java)
                ?: return unavailable("Usage information is unavailable on this device.")
            val lookbackStart = localDayStart(dayStart, dayOffset = -1)
            val stream = manager.queryEvents(lookbackStart, end)
                ?: return unavailable("Android has not made usage information available yet.")
            val events = mutableListOf<UsageTimeEvent>()
            val event = UsageEvents.Event()
            var firstDayEventMs: Long? = null
            var retainsCheckpointEvent = false
            while (stream.hasNextEvent()) {
                stream.getNextEvent(event)
                if (firstDayEventMs == null && event.timeStamp >= dayStart) firstDayEventMs = event.timeStamp
                if (event.timeStamp == checkpointEventMs) retainsCheckpointEvent = true
                val kind = eventKind(event.eventType) ?: continue
                events += UsageTimeEvent(event.timeStamp, kind, event.packageName, event.className)
            }
            val tracked = packages ?: events.asSequence()
                .filter { it.kind == UsageEventKind.RESUMED }
                .mapNotNull { it.packageName }
                .toSet()
            val result = UsageTimeCalculator.calculate(
                events, dayStart, end, tracked,
                blockedIntervals = blockedUsage.intervals(dayStart, end),
            )
            // Access can be revoked while the system query is in flight.
            if (!hasAccess()) return unavailable("Usage Access was turned off.")
            UsageReading(
                UsageSnapshot(dayStart, end, result.usageMs, result.foregroundPackage, true),
                firstDayEventMs, events, retainsCheckpointEvent,
            )
        } catch (_: SecurityException) {
            unavailable("Usage Access is off. Enable it to measure time.")
        } catch (_: RuntimeException) {
            unavailable("Android could not read usage. Try again in a moment.")
        }
    }

    private fun appLabel(packageName: String): String {
        val manager = context.packageManager
        return try {
            manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        } catch (_: SecurityException) {
            packageName
        }
    }

    @Suppress("DEPRECATION")
    private fun eventKind(type: Int): UsageEventKind? = when (type) {
        // These are aliases of ACTIVITY_RESUMED / ACTIVITY_PAUSED and support API 24–28 too.
        UsageEvents.Event.MOVE_TO_FOREGROUND -> UsageEventKind.RESUMED
        UsageEvents.Event.MOVE_TO_BACKGROUND -> UsageEventKind.PAUSED
        UsageEvents.Event.ACTIVITY_STOPPED -> UsageEventKind.STOPPED
        UsageEvents.Event.SCREEN_NON_INTERACTIVE -> UsageEventKind.SCREEN_OFF
        UsageEvents.Event.SCREEN_INTERACTIVE -> UsageEventKind.SCREEN_ON
        UsageEvents.Event.KEYGUARD_SHOWN -> UsageEventKind.KEYGUARD_SHOWN
        UsageEvents.Event.KEYGUARD_HIDDEN -> UsageEventKind.KEYGUARD_HIDDEN
        UsageEvents.Event.DEVICE_SHUTDOWN -> UsageEventKind.SHUTDOWN
        UsageEvents.Event.DEVICE_STARTUP -> UsageEventKind.STARTUP
        else -> null
    }

    companion object {
        private const val BACKFILL_DAYS = 7
        private const val CAPTURE_INTERVAL_MS = 60_000L
        private const val REPAIR_INTERVAL_MS = 5 * CAPTURE_INTERVAL_MS

        // The foreground UI and optional blocking service can both trigger captures.
        private val historyLock = Any()
        private var historyDatabase: UsageHistoryStore? = null
        private var lastCaptureDay = Long.MIN_VALUE
        private var lastCaptureAt = 0L
        private var lastArchiveDay = Long.MIN_VALUE
        private var lastRepairAt = 0L
    }
}
