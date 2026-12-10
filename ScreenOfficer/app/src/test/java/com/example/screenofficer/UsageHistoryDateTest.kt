package com.example.screenofficer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

class UsageHistoryDateTest {
    @Test
    fun pickerAndLocalMidnightsKeepTheirDateAcrossTimeZones() {
        val utc = TimeZone.getTimeZone("UTC")
        val california = TimeZone.getTimeZone("America/Los_Angeles")
        val warsaw = TimeZone.getTimeZone("Europe/Warsaw")
        val date = 20260329

        val pickerMidnight = historyDateStart(date, utc)
        val californiaMidnight = historyDateStart(historyDateKey(pickerMidnight, utc), california)
        val warsawMidnight = historyDateStart(historyDateKey(pickerMidnight, utc), warsaw)

        assertEquals(date, historyDateKey(californiaMidnight, california))
        assertEquals(date, historyDateKey(warsawMidnight, warsaw))
        assertEquals(20260328, historyDateKey(pickerMidnight, california))
        assertEquals(23L * 60 * 60 * 1_000, historyDateStart(20260330, warsaw) - warsawMidnight)
    }

    @Test
    fun weeklyComparisonMatchesCompleteWeekdaysAndKeepsPartialUseInTheTotal() {
        fun saved(date: Int, duration: Long, complete: Boolean = true) = SavedDailyUsage(
            date, 1_000L, 3_000L, complete,
            apps = listOf(AppUsage("example.app", "App", duration)),
        )

        val weekStart = localWeekStart(historyDateStart(20261202))
        val weekly = summarizeUsageWeek(weekStart, listOf(
            saved(20261116, 20L),
            saved(20261117, 200L),
            saved(20261123, 80L),
            saved(20261124, 200L),
            saved(20261125, 100L),
            saved(20261126, 30L, complete = false),
            saved(20261130, 60L),
            saved(20261201, 30L, complete = false),
            saved(20261203, 40L),
        ))

        assertEquals(20261130, historyDateKey(weekStart))
        assertEquals(130L, weekly.totalMs)
        assertEquals(3, weekly.recordedDays)
        assertEquals(50L, weekly.days.first().usualMs)
        assertEquals(UsageComparison(-20L, 1), weekly.previousComparison)
        assertEquals(UsageComparison(10L, 1), weekly.usualComparison)
        assertNull(weekly.days[2].selected)
    }
}
