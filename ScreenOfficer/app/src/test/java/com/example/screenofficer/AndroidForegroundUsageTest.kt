package com.example.screenofficer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AndroidForegroundUsageTest {
    private val firstApp = AndroidForegroundBucket("first.app", 1_000L, 1_500L, 200L)

    @Test
    fun usesForegroundOnlyAndCountsEachBucketOnce() {
        val laterBucket = firstApp.copy(startMs = 1_500L, endMs = 2_000L, foregroundMs = 100L)
        val secondApp = AndroidForegroundBucket("second.app", 1_000L, 2_000L, 600L)
        val backgroundOnly = AndroidForegroundBucket("background.app", 500L, 2_500L, 0L)
        val outsideDay = AndroidForegroundBucket("yesterday.app", 500L, 1_000L, 400L)

        assertEquals(
            mapOf("first.app" to 300L, "second.app" to 600L),
            androidForegroundTotalsForDay(
                listOf(firstApp, firstApp, laterBucket, secondApp, backgroundOnly, outsideDay),
                dayStart = 1_000L,
                dayEnd = 2_000L,
            ),
        )
    }

    @Test
    fun refusesToAssignMinutesFromBucketsThatCrossMidnight() {
        val beforeMidnight = AndroidForegroundBucket("another.app", 900L, 1_400L, 150L)
        val afterMidnight = AndroidForegroundBucket("another.app", 1_600L, 2_100L, 150L)

        assertNull(androidForegroundTotalsForDay(listOf(firstApp, beforeMidnight), 1_000L, 2_000L))
        assertNull(androidForegroundTotalsForDay(listOf(firstApp, afterMidnight), 1_000L, 2_000L))
    }

    @Test
    fun skipsAmbiguousOverlapsAndMissingData() {
        val duplicatePeriod = firstApp.copy(startMs = 1_200L, endMs = 1_700L)

        assertNull(androidForegroundTotalsForDay(listOf(firstApp, duplicatePeriod), 1_000L, 2_000L))
        assertNull(androidForegroundTotalsForDay(emptyList(), 1_000L, 2_000L))
    }
}
