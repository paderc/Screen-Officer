package com.example.screenofficer

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class UsageHistoryStoreInstrumentedTest {
    @Test
    fun dailySummariesPersistAndClearingKeepsTheCutoff() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "history-test-${UUID.randomUUID()}.db"
        val firstDate = 20260801
        val secondDate = 20261031
        val firstDay = SavedDailyUsage(
            firstDate, 1_000, 3_000, complete = true,
            apps = listOf(AppUsage("demo.package", "App with \"quotes\"", 2_000)),
        )
        val secondDay = SavedDailyUsage(secondDate, 4_000, 5_000, complete = false, apps = emptyList())
        try {
            UsageHistoryStore(context, name).use { store ->
                store.save(secondDay)
                store.save(firstDay)
            }
            UsageHistoryStore(context, name).use { store ->
                assertEquals(firstDate, store.earliestDate())
                assertEquals(firstDay, store.find(firstDate))
                assertEquals(secondDay, store.find(secondDate))
                assertNull(store.find(20261030))
                store.clear(6_000)
            }
            UsageHistoryStore(context, name).use { store ->
                assertEquals(6_000L, store.clearedAt())
                assertNull(store.earliestDate())
                assertNull(store.find(firstDate))
                assertNull(store.find(secondDate))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun mergeKeepsOneBestRecordPerDateAndPreservesTheLocalCutoff() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "history-merge-test-${UUID.randomUUID()}.db"
        val localApps = listOf(AppUsage("local.app", "Local App", 2_000))
        val incomingApps = listOf(AppUsage("backup.app", "Backup App", 3_000))
        val current = SavedDailyUsage(20261028, 10_000, 20_000, complete = false, apps = localApps)
        val archived = current.copy(date = 20261029, complete = true)
        val untouched = archived.copy(date = 20261030)
        val old = archived.copy(date = 20260927, apps = incomingApps)
        val betterCurrent = current.copy(firstEventMs = 60_000, capturedThroughMs = 80_000, apps = incomingApps)
        val incompleteArchive = archived.copy(capturedThroughMs = 23_000, complete = false, apps = incomingApps)
        val equivalentArchive = archived.copy(firstEventMs = 13_000, capturedThroughMs = 23_000, apps = incomingApps)

        try {
            UsageHistoryStore(context, name).use { store ->
                store.clear(16_000)
                listOf(current, archived, untouched).forEach(store::save)
                store.merge(listOf(old, betterCurrent, incompleteArchive, equivalentArchive))
                assertEquals(listOf(old, betterCurrent, archived, untouched), store.all())
                assertEquals(old.date, store.earliestDate())
                assertEquals(16_000L, store.clearedAt())
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun backfillPreservesRestoredPastDaysAndDoesNotShrinkLocalCheckpoints() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "history-backfill-test-${UUID.randomUUID()}.db"
        val app = AppUsage("demo.app", "App", 115_000)
        val past = SavedDailyUsage(20261128, 1_000, 120_000, complete = false, apps = listOf(app))
        val local = past.copy(date = 20261129)
        val today = past.copy(date = 20261201)
        val emptyBackfill = past.copy(capturedThroughMs = 180_000, complete = true, apps = emptyList())
        val fullerCapture = past.copy(capturedThroughMs = 180_000, complete = true, apps = listOf(app.copy(usedMs = 150_000)))

        try {
            UsageHistoryStore(context, name).use { store ->
                store.save(emptyBackfill)
                store.save(local)
                store.merge(listOf(past, today))
                assertEquals(past, store.find(past.date))
            }
            UsageHistoryStore(context, name).use { store ->
                assertFalse(store.canCapture(past.date, 180_000, finalizing = true))
                store.save(emptyBackfill)
                store.save(fullerCapture)
                assertEquals(past, store.find(past.date))

                store.save(emptyBackfill.copy(date = local.date))
                store.save(fullerCapture.copy(date = local.date, apps = listOf(app.copy(usedMs = 1_000))))
                assertEquals(local, store.find(local.date))
                val completeLocal = fullerCapture.copy(date = local.date)
                store.save(completeLocal)
                assertEquals(completeLocal, store.find(local.date))

                val ongoing = fullerCapture.copy(date = today.date, complete = false)
                store.save(ongoing.copy(apps = listOf(app.copy(usedMs = 1_000))))
                assertEquals(today, store.find(today.date))
                store.save(ongoing)
                assertEquals(ongoing, store.find(today.date))
                assertFalse(store.canCapture(today.date, 180_000, finalizing = true))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun recentLocalPartialDayCanBeRepairedWithAFullReplayThatCorrectsAnOvercount() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "history-repair-test-${UUID.randomUUID()}.db"
        val app = AppUsage("demo.app", "App", 115_000)
        val local = SavedDailyUsage(20261202, 1_000, 120_000, complete = false, apps = listOf(app))
        val restored = local.copy(date = 20261201)
        val older = local.copy(date = 20261130)
        val alreadyComplete = local.copy(date = 20261203, complete = true)
        val corrected = local.copy(capturedThroughMs = 180_000, complete = true, apps = listOf(app.copy(usedMs = 110_000)))
        val retainedPackages = setOf(app.packageName)

        try {
            UsageHistoryStore(context, name).use { store ->
                listOf(older, local, alreadyComplete).forEach(store::save)
                store.merge(listOf(restored))
                assertEquals(listOf(local.date), store.incompleteLocalDates(restored.date, alreadyComplete.date))

                store.save(corrected.copy(firstEventMs = 2_000), replayedPackages = retainedPackages)
                store.save(corrected, replayedPackages = setOf("different.app"))
                store.save(corrected.copy(date = restored.date), replayedPackages = retainedPackages)
                assertEquals(local, store.find(local.date))
                assertEquals(restored, store.find(restored.date))

                store.save(corrected, replayedPackages = retainedPackages)
                assertEquals(corrected, store.find(local.date))
                assertEquals(emptyList<Int>(), store.incompleteLocalDates(restored.date, alreadyComplete.date))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun checkpointAppendPreservesEarlierDurationsAndDoesNotReplayStaleAdditions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "history-checkpoint-test-${UUID.randomUUID()}.db"
        val date = 20261201
        val start = historyDateStart(date)
        val end = localDayStart(start, 1)
        val cutoff = start + 60_000L
        val app = AppUsage("demo.app", "App", 35_000L)
        val other = AppUsage("other.app", "Other app", 30_000L)
        val checkpoint = SavedDailyUsage(date, cutoff, cutoff + 70_000L, false, listOf(app, other))
        val through = checkpoint.capturedThroughMs + 50_000L
        val additions = listOf(app.copy(usedMs = 10_000L), AppUsage("new.app", "New app", 40_000L))
        val expected = listOf(app.copy(usedMs = 45_000L), additions.last(), other)

        try {
            UsageHistoryStore(context, name).use { store ->
                store.clear(cutoff)
                store.save(checkpoint)
                assertNull(store.localCheckpoint(date, checkpoint.capturedThroughMs))
                assertEquals(checkpoint, store.localCheckpoint(date, through))
                assertTrue(store.appendCheckpoint(checkpoint, through, additions, complete = false))
                assertFalse(store.appendCheckpoint(checkpoint, through, additions, complete = false))

                val latest = store.localCheckpoint(date, end)!!
                assertEquals(expected, latest.apps)
                assertTrue(store.appendCheckpoint(latest, end, emptyList(), complete = true))
                assertEquals(latest.copy(capturedThroughMs = end, complete = false), store.find(date))

                val nextDate = historyDateKey(end)
                val nextEnd = localDayStart(end, 1)
                val next = SavedDailyUsage(nextDate, end + 5_000L, end + 50_000L, false, listOf(app))
                val nextThrough = next.capturedThroughMs + 50_000L
                store.merge(listOf(next))
                assertNull(store.localCheckpoint(nextDate, nextEnd))
                assertFalse(store.appendCheckpoint(next, nextEnd, emptyList(), complete = true))
                assertTrue(
                    store.appendCheckpoint(
                        next, nextThrough, listOf(other), complete = false, matchesRestoredCheckpoint = true,
                    ),
                )
                val appended = next.copy(capturedThroughMs = nextThrough, apps = listOf(app, other))
                assertEquals(appended, store.localCheckpoint(nextDate, nextEnd))
                assertNull(store.restoredCheckpoint(nextDate, nextEnd))

                store.clear(end + 1L)
                store.merge(listOf(next))
                assertFalse(
                    store.appendCheckpoint(
                        next, nextThrough, listOf(other), complete = false, matchesRestoredCheckpoint = true,
                    ),
                )
                store.clear(cutoff)
                store.save(next)
                assertTrue(store.appendCheckpoint(next, nextEnd, emptyList(), complete = true))
                assertEquals(next.copy(capturedThroughMs = nextEnd, complete = true), store.find(nextDate))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun importedPartialDayIsReplacedOnlyByAMatchingFullDayReplay() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "history-imported-repair-test-${UUID.randomUUID()}.db"
        val date = 20261201
        val start = historyDateStart(date)
        val end = localDayStart(start, 1)
        val app = AppUsage("demo.app", "App", 50_000L)
        val checkpoint = SavedDailyUsage(date, start + 5_000L, start + 90_000L, false, listOf(app))
        val replacement = checkpoint.copy(
            firstEventMs = checkpoint.firstEventMs - 569L,
            capturedThroughMs = end, complete = true, apps = listOf(app.copy(usedMs = 45_000L)),
        )
        val replayedPackages = setOf(app.packageName)

        try {
            UsageHistoryStore(context, name).use { store ->
                store.merge(listOf(checkpoint))
                assertEquals(checkpoint, store.restoredCheckpoint(date, end))
                assertNull(store.restoredCheckpoint(date, end - 1L))
                assertFalse(store.replaceMatchingRestore(checkpoint, replacement, emptySet(), matchesCheckpoint = true))
                assertFalse(
                    store.replaceMatchingRestore(checkpoint, replacement, replayedPackages, matchesCheckpoint = false),
                )
                assertFalse(
                    store.replaceMatchingRestore(
                        checkpoint, replacement.copy(firstEventMs = checkpoint.firstEventMs + 1L), replayedPackages,
                        matchesCheckpoint = true,
                    ),
                )
                assertFalse(
                    store.replaceMatchingRestore(
                        checkpoint, replacement.copy(fromAndroidStats = true), replayedPackages,
                        matchesCheckpoint = true,
                    ),
                )
                assertEquals(checkpoint, store.find(date))

                assertTrue(
                    store.replaceMatchingRestore(checkpoint, replacement, replayedPackages, matchesCheckpoint = true),
                )
                assertEquals(replacement, store.find(date))
                assertFalse(
                    store.replaceMatchingRestore(checkpoint, replacement, replayedPackages, matchesCheckpoint = true),
                )

                store.clear(start + 1L)
                store.merge(listOf(checkpoint))
                assertNull(store.restoredCheckpoint(date, end))
                assertFalse(
                    store.replaceMatchingRestore(checkpoint, replacement, replayedPackages, matchesCheckpoint = true),
                )
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun androidTotalsReplaceLocalPartialDaysAndRespectTheClearCutoff() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "history-android-totals-test-${UUID.randomUUID()}.db"
        val app = AppUsage("demo.app", "App", 115_000)
        val other = AppUsage("other.app", "Other app", 30_000)
        fun totals(date: Int): SavedDailyUsage {
            val start = historyDateStart(date)
            return SavedDailyUsage(
                date, start, localDayStart(start, 1), complete = true,
                apps = listOf(app), fromAndroidStats = true,
            )
        }
        fun local(date: Int, complete: Boolean = false): SavedDailyUsage {
            val start = historyDateStart(date)
            return SavedDailyUsage(
                date, start + 1_000L, start + 240_000L, complete,
                apps = listOf(app.copy(usedMs = 180_000), other),
            )
        }
        val repaired = totals(20261202)
        val missing = totals(20261203)
        val complete = local(20261204, complete = true)
        val imported = local(20261205)

        try {
            UsageHistoryStore(context, name).use { store ->
                val clearedDay = totals(20261201)
                store.clear(clearedDay.firstEventMs + 1L)
                store.save(local(repaired.date))
                store.save(complete)
                store.merge(listOf(imported))

                assertFalse(store.saveAndroidTotals(clearedDay))
                assertTrue(store.saveAndroidTotals(repaired))
                assertTrue(store.saveAndroidTotals(missing))
                assertFalse(store.saveAndroidTotals(totals(complete.date)))
                assertFalse(store.saveAndroidTotals(totals(imported.date)))
            }
            UsageHistoryStore(context, name).use { store ->
                assertEquals(listOf(repaired, missing, complete, imported), store.all())
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun databaseUpgradeKeepsPreviousRowsAndDefaultsTheirAndroidSourceFlag() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "history-upgrade-test-${UUID.randomUUID()}.db"
        val date = 20261201
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL(
                    """CREATE TABLE daily_usage (
                        date INTEGER PRIMARY KEY,
                        first_event INTEGER NOT NULL,
                        captured_through INTEGER NOT NULL,
                        complete INTEGER NOT NULL,
                        apps TEXT NOT NULL,
                        restored INTEGER NOT NULL DEFAULT 0
                    )""",
                )
                db.execSQL("CREATE TABLE history_state (name TEXT PRIMARY KEY, value INTEGER NOT NULL)")
                db.execSQL("INSERT INTO daily_usage VALUES (?, 1000, 2000, 0, '[]', 1)", arrayOf(date))
                db.version = 2
            }
            UsageHistoryStore(context, name).use { store ->
                assertEquals(SavedDailyUsage(date, 1_000L, 2_000L, false, emptyList()), store.find(date))
                assertFalse(store.canCapture(date, 2_000L, finalizing = true))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
