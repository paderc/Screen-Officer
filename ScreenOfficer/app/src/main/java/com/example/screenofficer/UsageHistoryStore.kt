package com.example.screenofficer

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

internal data class SavedDailyUsage(
    val date: Int,
    val firstEventMs: Long,
    val capturedThroughMs: Long,
    val complete: Boolean,
    val apps: List<AppUsage>,
    val fromAndroidStats: Boolean = false,
)

/** Keeps aggregate durations only. Each row belongs to one local calendar date. */
internal class UsageHistoryStore(
    context: Context,
    name: String = "screenofficer_history.db",
) : SQLiteOpenHelper(context.applicationContext, name, null, 3) {
    private data class HistoryRow(val day: SavedDailyUsage, val restored: Boolean) {
        private val isPartial: Boolean get() = !day.complete && !day.fromAndroidStats
        val isLocalPartial: Boolean get() = isPartial && !restored
        val isRestoredPartial: Boolean get() = isPartial && restored

        // Finalizing a restored day requires the device's usage events to corroborate it.
        fun canCapture(through: Long, finalizing: Boolean): Boolean =
            !day.complete && through >= day.capturedThroughMs && !(restored && finalizing)

        fun canVerifyRestore(through: Long, cutoff: Long): Boolean {
            if (!isRestoredPartial) return false
            val dayStart = historyDateStart(day.date)
            return cutoff <= dayStart && day.firstEventMs in dayStart..day.capturedThroughMs &&
                day.capturedThroughMs < through && through == localDayStart(dayStart, 1)
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE daily_usage (
                date INTEGER PRIMARY KEY,
                first_event INTEGER NOT NULL,
                captured_through INTEGER NOT NULL,
                complete INTEGER NOT NULL,
                apps TEXT NOT NULL,
                restored INTEGER NOT NULL DEFAULT 0,
                from_android_stats INTEGER NOT NULL DEFAULT 0
            )""",
        )
        db.execSQL("CREATE TABLE history_state (name TEXT PRIMARY KEY, value INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE daily_usage ADD COLUMN restored INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE daily_usage ADD COLUMN from_android_stats INTEGER NOT NULL DEFAULT 0")
        }
    }

    fun find(date: Int): SavedDailyUsage? = findRow(date)?.day

    private fun findRow(date: Int): HistoryRow? = readableDatabase.rawQuery(
        "$SELECT_DAYS WHERE date = ?",
        arrayOf(date.toString()),
    ).use { cursor ->
        if (cursor.moveToFirst()) HistoryRow(cursor.savedDay(), cursor.getInt(5) != 0) else null
    }

    fun all(): List<SavedDailyUsage> = readDays("$SELECT_DAYS ORDER BY date", null)

    fun between(firstDate: Int, lastDate: Int): List<SavedDailyUsage> = readDays(
        "$SELECT_DAYS WHERE date BETWEEN ? AND ? ORDER BY date",
        arrayOf(firstDate.toString(), lastDate.toString()),
    )

    private fun readDays(sql: String, args: Array<String>?): List<SavedDailyUsage> =
        readableDatabase.rawQuery(sql, args).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.savedDay()) }
        }

    fun merge(days: List<SavedDailyUsage>) {
        if (days.isEmpty()) return
        writableDatabase.transaction {
            days.forEach { day ->
                val current = find(day.date)
                if (current == null || day.coversMoreThan(current)) write(day, restored = true)
            }
        }
    }

    fun earliestDate(): Int? = readableDatabase.rawQuery("SELECT MIN(date) FROM daily_usage", null)
        .use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getInt(0) else null }

    fun canCapture(date: Int, through: Long, finalizing: Boolean): Boolean =
        findRow(date)?.canCapture(through, finalizing) ?: true

    fun incompleteLocalDates(firstDate: Int, lastDate: Int): List<Int> = readableDatabase.rawQuery(
        "SELECT date FROM daily_usage WHERE complete = 0 AND restored = 0 AND date BETWEEN ? AND ? ORDER BY date DESC",
        arrayOf(firstDate.toString(), lastDate.toString()),
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
    }

    fun localCheckpoint(date: Int, through: Long): SavedDailyUsage? =
        findRow(date)?.takeIf { it.isLocalPartial && it.day.canAppendThrough(through, clearedAt()) }?.day

    fun restoredCheckpoint(date: Int, through: Long): SavedDailyUsage? =
        findRow(date)?.takeIf { it.canVerifyRestore(through, clearedAt()) }?.day

    /** Replaces a restored partial after its saved event or app durations corroborate the device's replay. */
    fun replaceMatchingRestore(
        checkpoint: SavedDailyUsage,
        replacement: SavedDailyUsage,
        replayedPackages: Set<String>,
        matchesCheckpoint: Boolean,
    ): Boolean = writableDatabase.transaction {
        val current = findRow(checkpoint.date)
        if (!matchesCheckpoint || current == null || current.day != checkpoint ||
            !current.canVerifyRestore(replacement.capturedThroughMs, clearedAt()) ||
            !replacement.complete || replacement.fromAndroidStats || replacement.date != checkpoint.date ||
            replacement.firstEventMs !in historyDateStart(checkpoint.date)..checkpoint.firstEventMs ||
            checkpoint.apps.any { it.packageName !in replayedPackages }
        ) {
            return@transaction false
        }
        write(replacement, restored = false)
        true
    }

    /** Adds usage measured after a local or verified restored checkpoint. */
    fun appendCheckpoint(
        checkpoint: SavedDailyUsage,
        through: Long,
        apps: List<AppUsage>,
        complete: Boolean,
        matchesRestoredCheckpoint: Boolean = false,
    ): Boolean = writableDatabase.transaction {
        val current = findRow(checkpoint.date)
        val cutoff = clearedAt()
        if (current == null || current.day != checkpoint || !checkpoint.canAppendThrough(through, cutoff)) {
            return@transaction false
        }
        val dayStart = historyDateStart(checkpoint.date)
        val verifiedRestore = matchesRestoredCheckpoint && current.isRestoredPartial && cutoff <= dayStart
        if (!current.isLocalPartial && !verifiedRestore) return@transaction false

        val additions = apps.associateBy { it.packageName }
        val elapsed = through - checkpoint.capturedThroughMs
        if (additions.size != apps.size || apps.any { it.packageName.isBlank() || it.usedMs !in 1L..elapsed }) {
            return@transaction false
        }

        val totals = checkpoint.apps.associateBy { it.packageName }.toMutableMap()
        for ((packageName, app) in additions) {
            val savedMs = totals[packageName]?.usedMs ?: 0L
            if (savedMs > Long.MAX_VALUE - app.usedMs) return@transaction false
            totals[packageName] = app.copy(usedMs = savedMs + app.usedMs)
        }

        val fullDay = complete && cutoff <= dayStart && through == localDayStart(dayStart, 1)
        val sortedTotals = totals.values.sortedWith(compareByDescending(AppUsage::usedMs).thenBy(AppUsage::packageName))
        write(checkpoint.copy(capturedThroughMs = through, complete = fullDay, apps = sortedTotals), restored = false)
        true
    }

    private fun SavedDailyUsage.canAppendThrough(through: Long, cutoff: Long): Boolean {
        val dayStart = historyDateStart(date)
        return firstEventMs in maxOf(dayStart, cutoff)..capturedThroughMs &&
            through > capturedThroughMs && through <= localDayStart(dayStart, 1)
    }

    fun save(
        day: SavedDailyUsage,
        finalizing: Boolean = day.complete,
        replayedPackages: Set<String> = emptySet(),
    ) = writableDatabase.transaction {
        val current = findRow(day.date)
        if (current != null) {
            if (!current.canCapture(day.capturedThroughMs, finalizing) || day.firstEventMs > current.day.firstEventMs) {
                return@transaction
            }
            // A full replay that retains the day's first event and all measured apps can
            // correct an overcount from a late pause, lock or blocking event.
            val fullReplay = finalizing && day.complete && current.day.apps.all { it.packageName in replayedPackages }
            if (!fullReplay) {
                if (day.apps.isEmpty() && current.day.apps.isNotEmpty()) return@transaction
                if (finalizing || current.restored) {
                    val durations = day.apps.associate { it.packageName to it.usedMs }
                    if (current.day.apps.any { (durations[it.packageName] ?: 0L) < it.usedMs }) return@transaction
                }
            }
        }
        write(day, restored = current?.restored == true)
    }

    fun saveAndroidTotals(day: SavedDailyUsage): Boolean {
        require(day.complete && day.fromAndroidStats)
        return writableDatabase.transaction {
            if (day.firstEventMs < clearedAt()) return@transaction false
            val current = findRow(day.date)
            if (current != null && (current.restored || current.day.complete)) return@transaction false
            write(day, restored = false)
            true
        }
    }

    private fun write(day: SavedDailyUsage, restored: Boolean) {
        val apps = JSONArray()
        day.apps.forEach { app ->
            apps.put(JSONObject().put("package", app.packageName).put("label", app.label).put("duration", app.usedMs))
        }
        writableDatabase.replaceOrThrow("daily_usage", null, ContentValues().apply {
            put("date", day.date)
            put("first_event", day.firstEventMs)
            put("captured_through", day.capturedThroughMs)
            put("complete", day.complete)
            put("apps", apps.toString())
            put("restored", restored)
            put("from_android_stats", day.fromAndroidStats)
        })
    }

    fun clearedAt(): Long = readableDatabase.rawQuery(
        "SELECT value FROM history_state WHERE name = 'cleared_at'", null,
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }

    fun clear(now: Long) {
        writableDatabase.transaction {
            delete("daily_usage", null, null)
            replaceOrThrow("history_state", null, ContentValues().apply {
                put("name", "cleared_at")
                put("value", now)
            })
        }
    }

    private fun Cursor.savedDay(): SavedDailyUsage {
        val apps = JSONArray(getString(4))
        val durations = List(apps.length()) { index ->
            val app = apps.getJSONObject(index)
            AppUsage(app.getString("package"), app.getString("label"), app.getLong("duration"))
        }
        return SavedDailyUsage(
            getInt(0), getLong(1), getLong(2), getInt(3) != 0, durations,
            fromAndroidStats = getInt(6) != 0,
        )
    }

    // Keep one whole record per date. Relative span remains comparable across time zones.
    private fun SavedDailyUsage.coversMoreThan(current: SavedDailyUsage): Boolean {
        if (apps.isEmpty() != current.apps.isEmpty()) return apps.isNotEmpty()
        if (complete != current.complete) return complete
        return capturedThroughMs - firstEventMs > current.capturedThroughMs - current.firstEventMs
    }

    private companion object {
        const val SELECT_DAYS =
            "SELECT date, first_event, captured_through, complete, apps, restored, from_android_stats FROM daily_usage"
    }
}

internal fun historyDateKey(timestamp: Long, timeZone: TimeZone = TimeZone.getDefault()): Int =
    GregorianCalendar(timeZone).apply { timeInMillis = timestamp }.run {
        get(Calendar.YEAR) * 10_000 + (get(Calendar.MONTH) + 1) * 100 + get(Calendar.DAY_OF_MONTH)
    }

internal fun historyDateStart(date: Int, timeZone: TimeZone = TimeZone.getDefault()): Long =
    GregorianCalendar(timeZone).apply {
        clear()
        set(date / 10_000, date / 100 % 100 - 1, date % 100)
    }.timeInMillis
